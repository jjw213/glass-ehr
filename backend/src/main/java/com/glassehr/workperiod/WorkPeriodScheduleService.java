package com.glassehr.workperiod;

import com.glassehr.auth.AuthUser;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodStore.ScheduleRow;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 법인별 근태 마감 기간(#220, docs/common-parts-design.md 5.1 "고객사는 단계 기한을 정한다").
 * 주기는 월(귀속월 = 달력 월, {@link WorkPeriodKind} 고정)이고, 귀속월 M 의 기한은 다음 달의 날짜다.
 * <ul>
 *   <li>검토 시작일(reviewDay): M+1월 그 날부터 REVIEW — 사원 근태 정정·휴가 신청 마감(5.2)</li>
 *   <li>마감일(closeDay): M+1월 그 날 CLOSED — 그 월 출퇴근·근태 기록·신청 승인 잠금, 재집계 확정본을 급여 입력 원장에 적재
 *       ({@code AttendanceMonthCloseService})</li>
 * </ul>
 * 자동 진행을 켜면 매일 배치가 기한이 된 단계로 {@link WorkPeriodService#advance}를 부른다. 단계마다 따로 트랜잭션이라
 * 마감 점검 항목이 남아 마감이 거부돼도 검토 진행은 유지되고, 다음 날 다시 시도한다. 마감 뒤 수정은 수정 요청(5.4)으로만 한다.
 */
@Service
public class WorkPeriodScheduleService {

    /** 배치가 단계를 바꿀 때 이력에 남는 수행자. */
    public static final String ACTOR = "work-period-schedule";
    static final int DAY_MAX = 28;

    private static final Logger log = LoggerFactory.getLogger(WorkPeriodScheduleService.class);

    private final WorkPeriodStore store;
    private final WorkPeriodService periods;
    private final EnterCompanyGate companies;
    private final TenantModuleResolver modules;

    public WorkPeriodScheduleService(WorkPeriodStore store, WorkPeriodService periods, EnterCompanyGate companies,
            TenantModuleResolver modules) {
        this.store = store;
        this.periods = periods;
        this.companies = companies;
        this.modules = modules;
    }

    /** 일정과, month 가 있으면 그 귀속월의 기한 날짜. 일정이 없으면 configured=false(담당자가 직접 진행). */
    public record ScheduleView(WorkPeriodKind kind, boolean configured, Integer reviewDay, Integer closeDay,
            boolean autoAdvance, String updatedBy, LocalDateTime updatedAt, YearMonth month, LocalDate reviewFrom,
            LocalDate closeOn) {
    }

    public record ScheduleRequest(Integer reviewDay, Integer closeDay, Boolean autoAdvance) {
    }

    public record RunResult(int advanced, int refused) {
    }

    /** 귀속월의 검토 시작일·마감일(다음 달 날짜). */
    public static LocalDate reviewFrom(ScheduleRow s, YearMonth month) {
        return month.plusMonths(1).atDay(s.reviewDay());
    }

    public static LocalDate closeOn(ScheduleRow s, YearMonth month) {
        return month.plusMonths(1).atDay(s.closeDay());
    }

    public ScheduleView view(AuthUser user, WorkPeriodKind kind, YearMonth month) {
        if (!user.hasAny(kind.closePermission(), kind.revertPermission())) {
            throw WorkPeriodException.forbidden(kind.label() + " 일정을 볼 권한이 없어요");
        }
        return view(user.enterCd(), kind, month);
    }

    private ScheduleView view(String enterCd, WorkPeriodKind kind, YearMonth month) {
        return store.schedule(enterCd, kind)
                .map(s -> new ScheduleView(kind, true, s.reviewDay(), s.closeDay(), s.autoAdvance(), s.updatedBy(),
                        s.updatedAt(), month, month == null ? null : reviewFrom(s, month),
                        month == null ? null : closeOn(s, month)))
                .orElse(new ScheduleView(kind, false, null, null, false, null, null, month, null, null));
    }

    @Transactional
    public ScheduleView save(AuthUser user, WorkPeriodKind kind, ScheduleRequest req) {
        requireEditable(user, kind);
        if (req == null || req.reviewDay() == null || req.closeDay() == null) {
            throw WorkPeriodException.badRequest("검토 시작일(reviewDay)과 마감일(closeDay)을 보내 주세요");
        }
        int review = req.reviewDay();
        int close = req.closeDay();
        // 모든 달에 있는 날만 받는다(2월에도 같은 날 진행).
        if (review < 1 || review > DAY_MAX || close < 1 || close > DAY_MAX) {
            throw WorkPeriodException.badRequest("검토 시작일과 마감일은 다음 달 1~" + DAY_MAX + "일 중에서 골라 주세요");
        }
        if (review > close) {
            throw WorkPeriodException.badRequest("검토 시작일은 마감일보다 늦을 수 없어요");
        }
        boolean auto = req.autoAdvance() == null || req.autoAdvance();
        store.saveSchedule(user.enterCd(), kind, review, close, auto, user.loginId());
        return view(user.enterCd(), kind, null);
    }

    /** 일정을 지우면 담당자가 직접 진행한다. */
    @Transactional
    public ScheduleView delete(AuthUser user, WorkPeriodKind kind) {
        requireEditable(user, kind);
        store.deleteSchedule(user.enterCd(), kind);
        return view(user.enterCd(), kind, null);
    }

    private static void requireEditable(AuthUser user, WorkPeriodKind kind) {
        if (!user.has(kind.closePermission())) {
            throw WorkPeriodException.forbidden(kind.label() + " 일정을 바꿀 권한이 없어요");
        }
        if (kind != WorkPeriodKind.ATTENDANCE_MONTH) {
            // 급여 월 단계는 급여 계산·확정·지급 처리만 바꾼다(설계 5.1).
            throw WorkPeriodException.badRequest("일정은 근태 월(ATTENDANCE_MONTH)만 정할 수 있어요");
        }
    }

    /**
     * 자동 진행(배치): 자동 진행이 켜진 법인마다 지난달(귀속월)의 기한이 된 단계로 한 단계씩 진행한다.
     * 이 메서드는 트랜잭션을 열지 않는다 — 진행 한 번이 {@link WorkPeriodService#advance}의 트랜잭션 하나다.
     */
    public RunResult runDue(LocalDate today) {
        YearMonth month = YearMonth.from(today).minusMonths(1);
        int advanced = 0;
        int refused = 0;
        for (ScheduleRow s : store.autoSchedules(WorkPeriodKind.ATTENDANCE_MONTH)) {
            if (!companies.allows(s.enterCd())) {
                continue;
            }
            String tenantId = companies.tenantOf(s.enterCd());
            if (!companies.tenantUsable(tenantId)
                    || !modules.enabledModules(tenantId).contains(TenantModules.ATTENDANCE)) {
                continue;
            }
            String stage = store.stage(s.enterCd(), s.kind(), month).orElse(s.kind().firstStage());
            try {
                if ("OPEN".equals(stage) && !today.isBefore(reviewFrom(s, month))) {
                    stage = periods.advance(s.enterCd(), s.kind(), month, "OPEN", ACTOR, null);
                    advanced++;
                }
                if ("REVIEW".equals(stage) && !today.isBefore(closeOn(s, month))) {
                    periods.advance(s.enterCd(), s.kind(), month, "REVIEW", ACTOR, null);
                    advanced++;
                }
            } catch (RuntimeException ex) {
                // 마감 점검 항목(결재 중 정정·휴가, 퇴근 누락)이 남았거나 기준값이 없으면 거부된다. 검토 단계에 두고 다음 날 다시 한다.
                // 거부 메시지에는 사원 이름이 들어 있어 로그에는 법인·월·예외 종류만 남긴다.
                refused++;
                log.warn("근태 월 자동 진행 거부 enterCd={} month={} stage={}: {}", s.enterCd(), month, stage,
                        ex.getClass().getSimpleName());
            }
        }
        return new RunResult(advanced, refused);
    }
}
