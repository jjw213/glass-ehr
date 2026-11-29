package com.glassehr.code;

import com.glassehr.code.CodeSysTypes.AppointmentType;
import com.glassehr.code.CodeSysTypes.ReasonRule;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 발령코드별 사유 규칙 조회·수정(#142). 규칙 행이 없으면 그 코드 처리방식의 기본값을 쓴다.
 * 근거: 근로기준법 제23조 제1항(해고·휴직·정직·전직·감봉·그 밖의 징벌의 정당한 이유), 제27조(해고사유 서면통지).
 * 조건부(CONDITIONAL)는 조건이 정해진 처리방식(직급 변경·직책·퇴직)에만 둘 수 있다.
 */
@Service
@Transactional(readOnly = true)
public class AppointmentTypeRules {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /** 코드 하나에 적용되는 규칙. lawRef 가 null 이면 근거 문구를 보이지 않는다. */
    public record Effective(ReasonRule reasonRule, String lawRef) {

        /** 사유가 필수인데 비었을 때의 오류 문구. 근거 문구가 있으면 괄호로 붙인다. */
        public String missingMessage() {
            return "발령 사유를 입력해 주세요" + (lawRef == null ? "" : "(" + lawRef + ")");
        }
    }

    /** 발령에 쓸 발령코드 하나: 공통코드, 처리방식, 사유 규칙. */
    public record ApptCode(CommonCode code, AppointmentType type, Effective rule) {
    }

    /** 규칙 수정 요청. lawRef 를 비우면 근거 문구를 표시하지 않는다. */
    public record UpdateRequest(
            @NotNull(message = "사유 규칙을 선택해 주세요")
            ReasonRule reasonRule,
            @Size(max = 200, message = "근거 문구는 200자 이내로 써 주세요")
            String lawRef) {
    }

    /** 규칙 수정 응답. */
    public record RuleView(String code, String sysType, ReasonRule reasonRule, String lawRef) {
    }

    private final AppointmentTypeRuleRepository rules;
    private final CommonCodeRepository codes;
    private final Clock clock;

    @Autowired
    public AppointmentTypeRules(AppointmentTypeRuleRepository rules, CommonCodeRepository codes) {
        this(rules, codes, Clock.system(SEOUL));
    }

    AppointmentTypeRules(AppointmentTypeRuleRepository rules, CommonCodeRepository codes, Clock clock) {
        this.rules = rules;
        this.codes = codes;
        this.clock = clock.withZone(SEOUL);
    }

    /** 발령유형 코드 하나의 규칙(행이 없으면 처리방식 기본값). */
    public Effective of(CommonCode c) {
        return rules.findByEnterCdAndCode(c.getEnterCd(), c.getCode())
                .map(r -> new Effective(r.getReasonRule(), r.getLawRef()))
                .orElseGet(() -> defaults(c));
    }

    /** 세션 법인의 발령코드(처리방식·규칙 포함). 없으면 빈 값. 사용 여부는 호출하는 쪽이 본다. */
    public Optional<ApptCode> find(String enterCd, String code) {
        return codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.APPOINTMENT_TYPE, code)
                .map(c -> new ApptCode(c, AppointmentType.of(c), of(c)));
    }

    /** 법인의 발령코드 → 처리방식. 발령 이력(휴직 기간·복직·퇴직)이 코드값 대신 처리방식으로 판단할 때 쓴다. */
    public Map<String, AppointmentType> typesOf(String enterCd) {
        Map<String, AppointmentType> m = new HashMap<>();
        codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd, CodeGroups.APPOINTMENT_TYPE)
                .forEach(c -> m.put(c.getCode(), AppointmentType.of(c)));
        return m;
    }

    /**
     * 시스템이 자동으로 만드는 발령(가족돌봄 휴직 승인의 휴직·복직 등)에 쓸 그 처리방식의 기본 코드(system_yn = 'Y').
     * 없으면 IllegalStateException(시드·마이그레이션 누락).
     */
    public String systemCode(String enterCd, AppointmentType type) {
        return codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd, CodeGroups.APPOINTMENT_TYPE).stream()
                .filter(CommonCode::isSystem)
                .filter(c -> type.name().equals(c.getProcessType()))
                .map(CommonCode::getCode).findFirst()
                .orElseThrow(() -> new IllegalStateException("발령유형 기본 코드가 없어요: " + enterCd + "/" + type));
    }

    /** 법인의 규칙 행(코드 → 규칙). 행이 없는 코드는 {@link #effective}로 기본값을 채운다. */
    Map<String, Effective> stored(String enterCd) {
        Map<String, Effective> m = new HashMap<>();
        rules.findByEnterCd(enterCd).forEach(r -> m.put(r.getCode(), new Effective(r.getReasonRule(), r.getLawRef())));
        return m;
    }

    static Effective effective(Map<String, Effective> stored, CommonCode c) {
        Effective e = stored.get(c.getCode());
        return e != null ? e : defaults(c);
    }

    private static Effective defaults(CommonCode c) {
        AppointmentType t = AppointmentType.of(c);
        return new Effective(t.defaultRule(), t.defaultLawRef());
    }

    /** PUT /api/appointment-type-rules/{code}. 세션 법인의 발령유형 코드만. 없으면 404. */
    @Transactional
    public RuleView update(String enterCd, String code, UpdateRequest req) {
        CommonCode c = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.APPOINTMENT_TYPE, code)
                .orElseThrow(() -> CodeException.codeNotFound(CodeGroups.APPOINTMENT_TYPE, code));
        return update(enterCd, code, req, AppointmentType.of(c));
    }

    /** 코드 속성과 함께 바꿀 때 요청한 새 처리방식을 기준으로 규칙을 검증한다. */
    @Transactional
    RuleView update(String enterCd, String code, UpdateRequest req, AppointmentType t) {
        if (req.reasonRule() == ReasonRule.CONDITIONAL && !t.allowsConditional()) {
            throw CodeException.badRequest("조건부 사유 규칙은 직급 변경·직책·퇴직 처리방식에만 쓸 수 있어요");
        }
        String lawRef = req.lawRef() == null || req.lawRef().isBlank() ? null : req.lawRef().strip();
        LocalDateTime now = LocalDateTime.now(clock);
        AppointmentTypeRule r = rules.findByEnterCdAndCode(enterCd, code).orElse(null);
        if (r == null) {
            r = new AppointmentTypeRule(enterCd, code, req.reasonRule(), lawRef, now);
        } else {
            r.change(req.reasonRule(), lawRef, now);
        }
        rules.saveAndFlush(r);
        return new RuleView(code, t.name(), req.reasonRule(), lawRef);
    }

    /** 코드를 지울 때 규칙 행도 지운다(FK 없음, V053). */
    @Transactional
    void deleteFor(String enterCd, String code) {
        rules.findByEnterCdAndCode(enterCd, code).ifPresent(r -> {
            rules.delete(r);
            rules.flush();
        });
    }
}
