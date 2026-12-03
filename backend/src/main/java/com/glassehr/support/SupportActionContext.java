package com.glassehr.support;

import com.glassehr.auth.AuthUser;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 지원 전환 중 요청 하나의 "변경 전후" 모음(#198, docs/support-login-design.md 4.2). 서비스가 {@link #change}를 부르면
 * 요청 속성에 쌓이고, 요청이 끝날 때 {@link SupportActionRecorder}가 마스킹해 support_login_action 에 남긴다.
 * 전환 중인 요청이 아니면(평소 요청·예약 작업·테스트) 아무것도 하지 않는다 — 서비스는 조건 없이 불러도 된다.
 */
public final class SupportActionContext {

    static final String CHANGES = SupportActionContext.class.getName() + ".changes";
    static final String BODY_KEYS = SupportActionContext.class.getName() + ".bodyKeys";
    private static final String AUTH_USER = AuthUser.class.getName();

    /** 한 대상의 변경. before·after 키는 화면 표시명(예: "부서"), 값은 원문(마스킹은 기록할 때 한다). */
    public record Change(String targetType, String targetId, Map<String, Object> before, Map<String, Object> after) {
    }

    private SupportActionContext() {
    }

    /**
     * 변경 전후를 남긴다. before 가 null 이면 새로 만든 것, after 가 null 이면 지운 것.
     *
     * @param targetType 예: EMPLOYEE, DEPT, APPOINTMENT
     */
    public static void change(String targetType, Object targetId, Map<String, ?> before, Map<String, ?> after) {
        RequestAttributes ra = current();
        if (ra == null) {
            return;
        }
        @SuppressWarnings("unchecked")
        List<Change> list = (List<Change>) ra.getAttribute(CHANGES, RequestAttributes.SCOPE_REQUEST);
        if (list == null) {
            list = new ArrayList<>();
            ra.setAttribute(CHANGES, list, RequestAttributes.SCOPE_REQUEST);
        }
        list.add(new Change(targetType, targetId == null ? null : String.valueOf(targetId),
                before == null ? Map.of() : new LinkedHashMap<>(before), after == null ? Map.of() : new LinkedHashMap<>(after)));
    }

    /** 표시명·값 쌍으로 순서 있는 맵(값 null 허용)을 만든다. 예: {@code fields("부서", 10L, "이름", "홍길동")}. */
    public static Map<String, Object> fields(Object... nameValues) {
        if (nameValues.length % 2 != 0) {
            throw new IllegalArgumentException("이름과 값을 짝으로 넘겨야 해요");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < nameValues.length; i += 2) {
            m.put(String.valueOf(nameValues[i]), nameValues[i + 1]);
        }
        return m;
    }

    /** 요청 본문의 키 이름 목록(값 없음). {@link SupportRequestBodyKeys}가 부른다. */
    static void bodyKeys(Collection<String> keys) {
        RequestAttributes ra = current();
        if (ra != null) {
            ra.setAttribute(BODY_KEYS, List.copyOf(keys), RequestAttributes.SCOPE_REQUEST);
        }
    }

    /** 지원 전환 중인 요청이면 그 요청 속성, 아니면 null. */
    static RequestAttributes current() {
        RequestAttributes ra = RequestContextHolder.getRequestAttributes();
        if (ra == null || !(ra.getAttribute(AUTH_USER, RequestAttributes.SCOPE_REQUEST) instanceof AuthUser u)
                || u.support() == null) {
            return null;
        }
        return ra;
    }
}
