package com.glassehr.support;

import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * 지원 전환 중 요청 본문의 <b>키 이름</b>만 모은다(#198, docs/support-login-design.md 4.2). 서비스가 변경 전후를 남기지 않은
 * 요청은 이 키 목록만 기록한다 — 값은 읽지 않는다. 전환 중이 아니면 아무것도 하지 않는다.
 */
@ControllerAdvice
public class SupportRequestBodyKeys extends RequestBodyAdviceAdapter {

    @Override
    public boolean supports(MethodParameter p, Type targetType, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage input, MethodParameter p, Type targetType,
            Class<? extends HttpMessageConverter<?>> converter) {
        if (SupportActionContext.current() != null) {
            SupportActionContext.bodyKeys(keysOf(body));
        }
        return body;
    }

    /** 맵이면 키, 레코드면 구성요소 이름, 목록이면 "[n건]", 그 밖에는 형식 이름. */
    static List<String> keysOf(Object body) {
        List<String> out = new ArrayList<>();
        if (body instanceof Map<?, ?> m) {
            m.keySet().forEach(k -> out.add(String.valueOf(k)));
        } else if (body != null && body.getClass().isRecord()) {
            for (RecordComponent c : body.getClass().getRecordComponents()) {
                out.add(c.getName());
            }
        } else if (body instanceof java.util.Collection<?> c) {
            out.add("[" + c.size() + "건]");
        } else if (body != null) {
            out.add(body.getClass().getSimpleName());
        }
        return out;
    }
}
