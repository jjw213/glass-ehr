package com.glassehr.workperiod;

import com.glassehr.auth.AuthUser;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodStore.HistRow;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 작업 기간 단계 진행·되돌리기(docs/common-parts-design.md 5.1·5.3). 법인은 세션 현재 법인만 쓴다.
 * 같은 기간의 단계 변경은 work_period 행 잠금으로 줄 세우고, 요청의 현재 단계(from)가 다르면 409(먼저 바뀜).
 */
@Service
public class WorkPeriodService {

    static final int REASON_MAX = 500;

    private final WorkPeriodStore store;
    private final List<PeriodAdvanceListener> listeners;

    public WorkPeriodService(WorkPeriodStore store) {
        this(store, List.of());
    }

    @Autowired
    public WorkPeriodService(WorkPeriodStore store, List<PeriodAdvanceListener> listeners) {
        this.store = store;
        this.listeners = List.copyOf(listeners);
    }

    private EnterCompanyGate companies;
    private TenantModuleResolver modules;

    /** 근태 연계 여부를 보려고 쓴다(#287). 주입 전(단위 테스트)에는 늘 근태 연계로 본다. */
    @Autowired(required = false)
    void setModuleLookup(EnterCompanyGate companies, TenantModuleResolver modules) {
        this.companies = companies;
        this.modules = modules;
    }

    /**
     * 그 귀속월 급여가 근태와 연계되는지(#430: 근태만 중간 해지). 연계면 급여 계산 전에 그 월 근태 마감(CLOSED)이 필요하고,
     * 아니면 "근태 연계 없음, 엑셀·수기 입력"(#287 표시).
     * <ul>
     *   <li>근태 종료일(마지막 켜진 날)이 속한 달 뒤 → 연계 없음(종료 예약이 있으면 미리 그렇게 본다)</li>
     *   <li>오늘 근태가 켜져 있음 → 연계</li>
     *   <li>종료일이 속한 달까지 → 읽기 전용 기간(마지막 달 마감 가능)이거나 이미 마감됐으면 연계. 읽기 전용 기간이 0일이라
     *       마감하지 못한 채 꺼졌으면 연계 없음 — 급여가 마감을 기다리며 막히지 않게 한다(해지 예약에서 경고)</li>
     *   <li>그 밖(처음부터 근태를 쓰지 않음, #287) → 연계 없음</li>
     * </ul>
     */
    public boolean attendanceLinked(String enterCd, YearMonth month) {
        if (companies == null || modules == null) {
            return true;
        }
        String tenantId = companies.tenantOf(enterCd);
        if (tenantId == null) {
            return true;
        }
        LocalDate lastOn = modules.lastOnDay(tenantId, TenantModules.ATTENDANCE);
        if (lastOn != null && month.isAfter(YearMonth.from(lastOn))) {
            return false;
        }
        // 재구독 전 빈 기간(#430)이 그 달 전체를 덮으면 근태 마감할 것이 없다 → 연계 없음.
        if (modules.gaps(tenantId, TenantModules.ATTENDANCE).stream()
                .anyMatch(g -> g.contains(month.atDay(1)) && g.contains(month.atEndOfMonth()))) {
            return false;
        }
        if (modules.enabledModules(tenantId).contains(TenantModules.ATTENDANCE)) {
            return true;
        }
        if (lastOn == null) {
            return false;
        }
        return modules.readOnlyModules(tenantId).containsKey(TenantModules.ATTENDANCE)
                || "CLOSED".equals(store.stage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month).orElse(null));
    }

    /**
     * 근태 읽기 전용 기간(#430)의 근태 월 단계 변경은 종료일이 속한 달까지만. 켜져 있거나 모르면 검사하지 않는다(아주 꺼진
     * 모듈은 AuthInterceptor 가 먼저 막는다).
     */
    private void requireFinalCloseMonth(String enterCd, WorkPeriodKind kind, YearMonth month) {
        if (kind != WorkPeriodKind.ATTENDANCE_MONTH || companies == null || modules == null) {
            return;
        }
        String tenantId = companies.tenantOf(enterCd);
        if (tenantId == null || modules.enabledModules(tenantId).contains(TenantModules.ATTENDANCE)) {
            return;
        }
        LocalDate lastOn = modules.lastOnDay(tenantId, TenantModules.ATTENDANCE);
        if (lastOn == null || month.isAfter(YearMonth.from(lastOn))) {
            throw WorkPeriodException.forbidden(ModuleWindow.FINAL_CLOSE_REFUSAL);
        }
    }

    /**
     * attendanceLinked = 급여 월이면 그 월 근태 연계 여부({@link #attendanceLinked(String, YearMonth)}, 급여 입력 화면이
     * "근태 연계 없음"을 보일지), 근태 월이면 null.
     */
    public record PeriodView(WorkPeriodKind kind, String kindLabel, YearMonth month, String stage,
            List<String> stages, boolean locked, List<HistRow> history, Boolean attendanceLinked) {
    }

    public PeriodView view(AuthUser user, WorkPeriodKind kind, YearMonth month) {
        if (!user.hasAny(kind.closePermission(), kind.revertPermission())) {
            throw WorkPeriodException.forbidden(kind.label() + " 단계를 볼 권한이 없어요");
        }
        return view(user.enterCd(), kind, month);
    }

    /** 단계 이력(오래된 순, 모듈 내부용: 정기 급여 차수 화면이 부른다 #416). 권한은 부르는 쪽이 본다. */
    public List<HistRow> history(String enterCd, WorkPeriodKind kind, YearMonth month) {
        return store.history(enterCd, kind, month);
    }

    private PeriodView view(String enterCd, WorkPeriodKind kind, YearMonth month) {
        String stage = store.stage(enterCd, kind, month).orElse(kind.firstStage());
        return new PeriodView(kind, kind.label(), month, stage, kind.stages(), kind.isLocked(stage),
                store.history(enterCd, kind, month),
                kind == WorkPeriodKind.PAYROLL_MONTH ? attendanceLinked(enterCd, month) : null);
    }

    /**
     * 화면에서 다음 단계로 진행. 급여 월 단계는 계산·확정·지급 처리(급여 모듈)만 바꾼다(설계 5.1: 계산 성공 시 버전 기록,
     * 확정 시 버전 재검증) — 이 API 로는 바꾸지 않는다.
     */
    @Transactional
    public PeriodView advance(AuthUser user, WorkPeriodKind kind, YearMonth month, String from) {
        if (!user.has(kind.closePermission())) {
            throw WorkPeriodException.forbidden(kind.label() + " 단계를 진행할 권한이 없어요");
        }
        if (kind == WorkPeriodKind.PAYROLL_MONTH) {
            throw WorkPeriodException.conflict("급여 월 단계는 급여 계산·확정·지급 처리에서만 바뀌어요");
        }
        requireFinalCloseMonth(user.enterCd(), kind, month);
        advance(user.enterCd(), kind, month, from, user.loginId(), user.empId());
        return view(user.enterCd(), kind, month);
    }

    /**
     * 한 단계 진행(모듈 내부용: 급여 계산·확정·지급이 부른다). 이력을 남기고 새 단계를 돌려준다.
     * 급여 월은 그 월 근태 월이 CLOSED 여야 CALCULATED 로 갈 수 있다(설계 5.1).
     */
    @Transactional
    public String advance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String actorLoginId,
            Long actorEmpId) {
        if (kind == WorkPeriodKind.ATTENDANCE_MONTH) {
            // 마감일 제한을 검사하는 근태 정책 저장과 법인 단위로 직렬화한다.
            store.lockAttendancePolicyBoundary(enterCd);
        } else if (kind == WorkPeriodKind.PAYROLL_MONTH && "CALCULATED".equals(from)) {
            // 확정은 적용 기간 자동 종료와 직렬화한다. 신청 승인과 같이 법인 → 급여 월 순서로 잠근다.
            store.lockPeriodBoundary(enterCd);
        }
        String current = store.lockStage(enterCd, kind, month, actorLoginId);
        requireCurrent(kind, current, from);
        int i = kind.indexOf(current);
        if (i == kind.stages().size() - 1) {
            throw WorkPeriodException.conflict(kind.label() + "은 이미 마지막 단계(" + current + ")예요");
        }
        String next = kind.stages().get(i + 1);
        // 근태를 구독하지 않은 고객사(#287)·근태 종료 뒤 달(#430)은 근태 연계 없음: 근태 월 마감 없이 급여를 계산한다.
        if (kind == WorkPeriodKind.PAYROLL_MONTH && "CALCULATED".equals(next) && attendanceLinked(enterCd, month)) {
            String attendance = store.stage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month)
                    .orElse(WorkPeriodKind.ATTENDANCE_MONTH.firstStage());
            if (!"CLOSED".equals(attendance)) {
                throw WorkPeriodException.conflict(month + " 근태 월이 마감(CLOSED)되어야 급여를 계산할 수 있어요");
            }
        }
        for (PeriodAdvanceListener l : listeners) {
            l.beforeAdvance(enterCd, kind, month, current, next, actorLoginId, actorEmpId);
        }
        store.changeStage(enterCd, kind, month, "ADVANCE", current, next, null, actorLoginId, actorEmpId);
        return next;
    }

    /**
     * 한 단계 되돌리기(설계 5.3). 종류별 되돌리기 권한, 사유 필수, 이력(감사 기록)에 누가·언제·사유를 남긴다.
     * PAID 는 되돌리지 않고(다음 월 소급으로만), 근태 CLOSED 는 그 월 급여가 INPUT 단계일 때만 되돌린다.
     */
    @Transactional
    public PeriodView revert(AuthUser user, WorkPeriodKind kind, YearMonth month, String from, String reason) {
        if (!user.has(kind.revertPermission())) {
            throw WorkPeriodException.forbidden(kind.label() + " 단계를 되돌릴 권한이 없어요");
        }
        if (kind == WorkPeriodKind.PAYROLL_MONTH && modules != null
                && !modules.enabledModules(user.tenantId()).contains(TenantModules.PAYROLL)) {
            throw WorkPeriodException.forbidden("급여 구독 중에만 되돌릴 수 있어요");
        }
        requireFinalCloseMonth(user.enterCd(), kind, month);
        revert(user.enterCd(), kind, month, from, reason, user.loginId(), user.empId());
        return view(user.enterCd(), kind, month);
    }

    /**
     * 한 단계 되돌리기(모듈 내부용: 급여 차수 되돌리기가 부른다, #416). 권한은 부르는 쪽이 본다. 사유 필수, 새 단계를 돌려준다.
     */
    @Transactional
    public String revert(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String reason,
            String actorLoginId, Long actorEmpId) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw WorkPeriodException.badRequest("되돌리는 사유를 적어 주세요");
        }
        if (why.length() > REASON_MAX) {
            throw WorkPeriodException.badRequest("사유는 " + REASON_MAX + "자까지 적을 수 있어요");
        }
        String current = store.lockStage(enterCd, kind, month, actorLoginId);
        requireCurrent(kind, current, from);
        int i = kind.indexOf(current);
        if (i == 0) {
            throw WorkPeriodException.conflict(kind.label() + "은 첫 단계(" + current + ")라 되돌릴 수 없어요");
        }
        if (kind == WorkPeriodKind.PAYROLL_MONTH && "PAID".equals(current)) {
            throw WorkPeriodException.conflict("지급(PAID)된 급여 월은 되돌릴 수 없어요. 차이는 다음 월 소급으로 넣어 주세요");
        }
        if (kind == WorkPeriodKind.ATTENDANCE_MONTH && "CLOSED".equals(current)) {
            // 급여 월 행도 잠가 급여 계산 진행과 엇갈리지 않게 한다(급여 진행은 근태 단계를 이 잠금 뒤에 읽는다).
            String payroll = store.lockStage(enterCd, WorkPeriodKind.PAYROLL_MONTH, month, actorLoginId);
            if (!WorkPeriodKind.PAYROLL_MONTH.firstStage().equals(payroll)) {
                throw WorkPeriodException.conflict(month + " 급여 월이 " + payroll
                        + " 단계라 근태 마감을 되돌릴 수 없어요. 급여 월을 먼저 INPUT 으로 되돌려 주세요");
            }
        }
        String prev = kind.stages().get(i - 1);
        for (PeriodAdvanceListener l : listeners) {
            l.beforeRevert(enterCd, kind, month, current, prev, actorLoginId, actorEmpId);
        }
        store.changeStage(enterCd, kind, month, "REVERT", current, prev, why, actorLoginId, actorEmpId);
        return prev;
    }

    private static void requireCurrent(WorkPeriodKind kind, String current, String from) {
        if (from == null || from.isBlank()) {
            throw WorkPeriodException.badRequest("현재 단계(from)를 보내 주세요");
        }
        if (!current.equals(from)) {
            throw WorkPeriodException.conflict(kind.label() + " 단계가 이미 " + current
                    + "(으)로 바뀌었어요. 새로 불러온 뒤 다시 시도해 주세요");
        }
    }
}
