package com.glassehr.support;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.SupportActionSink;
import com.glassehr.auth.SupportContext;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 지원 전환 중 데이터 변경 요청을 support_login_action 에 남긴다(#198, docs/support-login-design.md 4.1·4.2).
 * 별도 트랜잭션(REQUIRES_NEW, {@code PrivacyAccessLogger}와 같은 방식)이라 본 작업이 롤백돼도 남는다.
 * 행에는 관리자(actor)와 대상자(subject)를 둘 다 남긴다. 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준(접속기록).
 */
@Component
public class SupportActionRecorder implements SupportActionSink {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 경로 변수 이름 → 대상 종류. 없으면 변수 이름에서 Id 를 뗀 대문자. */
    private static final Map<String, String> TARGET_TYPES = Map.of("empId", "EMPLOYEE", "deptId", "DEPT",
            "apptId", "APPOINTMENT");

    private final SupportLoginActionRepository actions;
    private final Clock clock;

    @Autowired
    public SupportActionRecorder(SupportLoginActionRepository actions) {
        this(actions, Clock.system(SEOUL));
    }

    SupportActionRecorder(SupportLoginActionRepository actions, Clock clock) {
        this.actions = actions;
        this.clock = clock.withZone(SEOUL);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(AuthUser user, HttpServletRequest req, int httpStatus, boolean blocked) {
        SupportContext s = user.support();
        if (s == null) {
            return; // 전환이 아닐 때는 이 기록을 만들지 않는다
        }
        @SuppressWarnings("unchecked")
        List<SupportActionContext.Change> changes = (List<SupportActionContext.Change>) req
                .getAttribute(SupportActionContext.CHANGES);
        @SuppressWarnings("unchecked")
        List<String> bodyKeys = (List<String>) req.getAttribute(SupportActionContext.BODY_KEYS);
        String targetType = null;
        String targetId = null;
        if (changes != null && !changes.isEmpty()) {
            targetType = changes.get(0).targetType();
            targetId = changes.get(0).targetId();
        } else if (req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> vars
                && !vars.isEmpty()) {
            Map.Entry<?, ?> first = vars.entrySet().iterator().next();
            String name = String.valueOf(first.getKey());
            targetType = TARGET_TYPES.getOrDefault(name,
                    name.replaceFirst("Id$", "").toUpperCase(Locale.ROOT));
            targetId = String.valueOf(first.getValue());
        }
        // 경로는 매핑 패턴(예: /api/employees/{empId})만 남긴다. 실제 URI 는 쓰지 않는다.
        String pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String p ? p
                : "(알 수 없음)";
        SupportLoginAction.Result result = blocked ? SupportLoginAction.Result.BLOCKED
                : httpStatus < 400 ? SupportLoginAction.Result.SUCCESS : SupportLoginAction.Result.FAILED;
        actions.save(new SupportLoginAction(user.enterCd(), s.supportId(), user.tenantId(), s.actorLoginId(),
                user.loginId(), req.getMethod(), pattern, targetType, targetId, result, httpStatus,
                SupportSummaryMasker.summarize(changes, bodyKeys), LocalDateTime.now(clock)));
    }
}
