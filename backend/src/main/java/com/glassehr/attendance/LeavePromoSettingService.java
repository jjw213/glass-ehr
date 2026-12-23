package com.glassehr.attendance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.LeavePromoSettingRepository.Row;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentService;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import com.glassehr.target.TargetRuleException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 사용 촉진 법인별 설정(#303). 법정 기한·일수는 설정하지 않는다(legal_rate, {@link AnnualLeavePromotionRules}).
 * 변경은 적용시작일 행으로 남기고(과거 날짜 설정 재현), 저장할 때마다 이전·새 값을 변경 기록에 추가한다.
 * 행이 없으면 {@link Setting#DEFAULT}(#35·#291 동작 그대로).
 */
@Service
public class LeavePromoSettingService {

    private static final ObjectMapper JSON = JsonMapper.builder().findAndAddModules().build();

    /** 발송 방식. AUTO 면 1차 촉구를 통지 가능 기간 첫날 배치가 전자 통지로 보낸다({@link LeavePromoAutoSendBatch}). */
    public enum SendMode { MANUAL, AUTO }

    /** 2차 지정 통보 날짜 규칙. EVEN_DRAFT 도 초안만 만들고 담당자가 확인해 발송한다(자동 확정 금지). */
    public enum SecondDateRule { MANUAL_ONLY, EVEN_DRAFT }

    /** 담당자 사전 알림 기본 일수(통지 기한 며칠 전). 회사 선택값이며 법정 수치가 아니다. */
    public static final int DEFAULT_REMIND_DAYS = 7;

    /**
     * 한 날짜에 적용되는 설정. effectiveFrom null = 저장된 행 없음(기본값). targetRule null = 전체.
     * first/secondTemplateId = 1차·2차 통지문 문서 양식(null = 그 종류의 사용 중 양식, 없으면 기본 양식).
     */
    public record Setting(LocalDate effectiveFrom, boolean enabled, boolean underOneYear, TargetRule targetRule,
            boolean refusalNotice, SendMode sendMode, SecondDateRule secondDateRule, int remindDays,
            Long firstTemplateId, Long secondTemplateId, String updatedBy, LocalDateTime updatedAt) {
        public static final Setting DEFAULT = new Setting(null, true, true, null, true, SendMode.MANUAL,
                SecondDateRule.MANUAL_ONLY, DEFAULT_REMIND_DAYS, null, null, null, null);
    }

    public record SaveRequest(@NotNull LocalDate effectiveFrom, @NotNull Boolean enabled, @NotNull Boolean underOneYear,
            TargetRule targetRule, @NotNull Boolean refusalNotice, @NotNull SendMode sendMode,
            @NotNull SecondDateRule secondDateRule, @NotNull @Min(0) @Max(60) Integer remindDays,
            Long firstTemplateId, Long secondTemplateId) {
    }

    /** 통지문 양식 선택지 한 개(문서 양식 엔진, #221). */
    public record TemplateOption(long templateId, String name, boolean use) {
    }

    public record ChangeView(long histId, LocalDate effectiveFrom, String oldJson, String newJson, String changedBy,
            OffsetDateTime changedAt) {
    }

    public record AutoLogView(long logId, long empId, String track, LocalDate useEndDate, String action,
            LocalDate runDate, Long noticeId, String detail, OffsetDateTime createdAt) {
    }

    /**
     * 설정 화면: 오늘 적용 중인 설정, 적용시작일 행 전체(늦은 것부터), 변경 기록, 자동 발송 기록,
     * 1차·2차 통지문 양식 선택지(법인 양식이 없으면 빈 목록 — 그때는 발송 시 기본 양식을 만든다).
     */
    public record SettingsView(Setting current, List<Setting> rows, List<ChangeView> changes,
            List<AutoLogView> autoLogs, List<TemplateOption> firstTemplates, List<TemplateOption> secondTemplates) {
    }

    /**
     * 촉진 적용 범위. 제61조 제2항 트랙(1년 미만)은 underOneYear 일 때만, emps null 이면 전체 사원.
     */
    public record Coverage(boolean underOneYear, Set<Long> emps) {
        public boolean covers(long empId, Track track) {
            if (!underOneYear && track != Track.ONE_YEAR_OR_MORE) {
                return false;
            }
            return emps == null || emps.contains(empId);
        }
    }

    private final LeavePromoSettingRepository repo;
    private final TargetEvaluator targets;
    private final DocumentService documents;
    private final Clock clock;

    @Autowired
    public LeavePromoSettingService(LeavePromoSettingRepository repo, TargetEvaluator targets,
            DocumentService documents) {
        this(repo, targets, documents, Clock.system(PunchDtos.SEOUL));
    }

    LeavePromoSettingService(LeavePromoSettingRepository repo, TargetEvaluator targets, DocumentService documents,
            Clock clock) {
        this.repo = repo;
        this.targets = targets;
        this.documents = documents;
        this.clock = clock;
    }

    /** 그 날짜에 적용되는 설정. */
    @Transactional(readOnly = true)
    public Setting current(String enterCd, LocalDate date) {
        return repo.findEffective(enterCd, date).map(this::toSetting).orElse(Setting.DEFAULT);
    }

    /** 설정의 촉진 적용 범위(대상자 조건은 기준일 소속·재직 기준으로 한 번 계산). */
    @Transactional(readOnly = true)
    public Coverage coverage(String enterCd, Setting s, LocalDate date) {
        Set<Long> emps = s.targetRule() == null ? null : Set.copyOf(targets.targets(enterCd, s.targetRule(), date));
        return new Coverage(s.underOneYear(), emps);
    }

    @Transactional(readOnly = true)
    public SettingsView view(AuthUser user) {
        require(user, Permission.EMP_READ_ALL);
        String enterCd = user.enterCd();
        List<Setting> rows = repo.findAllByEnterCd(enterCd).stream().map(this::toSetting).toList();
        List<ChangeView> changes = repo.findChanges(enterCd).stream()
                .map(c -> new ChangeView(c.histId(), c.effectiveFrom(), c.oldJson(), c.newJson(), c.changedBy(),
                        PunchDtos.seoul(c.changedAt())))
                .toList();
        List<AutoLogView> logs = repo.findAutoLogs(enterCd).stream()
                .map(l -> new AutoLogView(l.logId(), l.empId(), l.track(), l.useEndDate(), l.action(), l.runDate(),
                        l.noticeId(), l.detail(), PunchDtos.seoul(l.createdAt())))
                .toList();
        return new SettingsView(current(enterCd, today()), rows, changes, logs,
                options(enterCd, DocKind.LEAVE_PROMO_FIRST), options(enterCd, DocKind.LEAVE_PROMO_SECOND));
    }

    private List<TemplateOption> options(String enterCd, DocKind kind) {
        return documents.templatesOf(enterCd, kind).stream()
                .map(t -> new TemplateOption(t.templateId(), t.name(), t.use())).toList();
    }

    /** 고른 양식이 이 법인의 그 종류·사용 중 양식인지. 다른 법인 양식은 존재를 드러내지 않고 같은 400. */
    private void checkTemplate(String enterCd, Long templateId, DocKind kind) {
        if (templateId == null) {
            return;
        }
        boolean ok = documents.templatesOf(enterCd, kind).stream()
                .anyMatch(t -> t.templateId() == templateId && t.use());
        if (!ok) {
            throw AttendanceException.badRequest(kind.label() + "으로 쓸 수 있는 양식이 아니에요(사용 중인 같은 종류 양식만): "
                    + templateId);
        }
    }

    /**
     * 적용시작일 행 저장(근태 담당). 지난 날짜의 설정은 바꾸지 않는다(이미 적용된 이력 보존) — 적용시작일은 오늘 이후.
     * 같은 적용시작일이 있으면 그 행을 고치고, 값이 바뀐 경우에만 변경 기록을 남긴다.
     */
    @Transactional
    public Setting save(AuthUser user, SaveRequest req) {
        require(user, Permission.EMP_WRITE);
        String enterCd = user.enterCd();
        LocalDate today = today();
        if (req.effectiveFrom().isBefore(today)) {
            throw AttendanceException.badRequest("적용 시작일은 오늘(" + today + ") 이후여야 해요");
        }
        String ruleJson;
        try {
            ruleJson = req.targetRule() == null ? null : targets.toJson(enterCd, req.targetRule());
        } catch (TargetRuleException e) {
            throw AttendanceException.badRequest(e.getMessage());
        }
        checkTemplate(enterCd, req.firstTemplateId(), DocKind.LEAVE_PROMO_FIRST);
        checkTemplate(enterCd, req.secondTemplateId(), DocKind.LEAVE_PROMO_SECOND);
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL));
        Row next = new Row(req.effectiveFrom(), req.enabled(), req.underOneYear(), ruleJson, req.refusalNotice(),
                req.sendMode().name(), req.secondDateRule().name(), req.remindDays(), req.firstTemplateId(),
                req.secondTemplateId(), user.loginId(), now);
        Row old = repo.lock(enterCd, req.effectiveFrom()).orElse(null);
        if (old == null) {
            try {
                repo.insert(enterCd, next);
            } catch (DuplicateKeyException e) {
                throw AttendanceException.conflict("같은 적용 시작일을 다른 사용자가 먼저 저장했어요. 다시 불러와 주세요");
            }
        } else if (sameValues(old, next)) {
            return toSetting(old);
        } else {
            repo.update(enterCd, next);
        }
        repo.insertChange(enterCd, req.effectiveFrom(), old == null ? null : snapshot(old), snapshot(next),
                user.loginId(), now);
        return toSetting(next);
    }

    private static boolean sameValues(Row a, Row b) {
        return a.enabled() == b.enabled() && a.underOneYear() == b.underOneYear() && a.refusal() == b.refusal()
                && Objects.equals(a.targetRule(), b.targetRule()) && a.sendMode().equals(b.sendMode())
                && a.secondDateRule().equals(b.secondDateRule()) && a.remindDays() == b.remindDays()
                && Objects.equals(a.firstTemplateId(), b.firstTemplateId())
                && Objects.equals(a.secondTemplateId(), b.secondTemplateId());
    }

    private static String snapshot(Row r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", r.enabled());
        m.put("underOneYear", r.underOneYear());
        m.put("refusalNotice", r.refusal());
        m.put("targetRule", r.targetRule());
        m.put("sendMode", r.sendMode());
        m.put("secondDateRule", r.secondDateRule());
        m.put("remindDays", r.remindDays());
        m.put("firstTemplateId", r.firstTemplateId());
        m.put("secondTemplateId", r.secondTemplateId());
        try {
            return JSON.writeValueAsString(m);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("설정 변경 기록 JSON 변환 실패", e);
        }
    }

    private Setting toSetting(Row r) {
        TargetRule rule = r.targetRule() == null ? null : targets.fromJson(r.targetRule());
        return new Setting(r.effectiveFrom(), r.enabled(), r.underOneYear(), rule, r.refusal(),
                SendMode.valueOf(r.sendMode()), SecondDateRule.valueOf(r.secondDateRule()), r.remindDays(),
                r.firstTemplateId(), r.secondTemplateId(), r.updatedBy(), r.updatedAt());
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(PunchDtos.SEOUL));
    }

    private static void require(AuthUser user, Permission p) {
        if (!user.has(p)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "연차 사용 촉진 설정을 관리할 권한이 없어요", List.of());
        }
    }
}
