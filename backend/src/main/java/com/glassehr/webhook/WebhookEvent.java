package com.glassehr.webhook;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 업무 서비스가 발행하는 웹훅 이벤트(#204, Spring 애플리케이션 이벤트). {@link WebhookService#enqueue} 가 같은 트랜잭션에서
 * 전송 기록(PENDING)으로 바꾼다. 업무 변경이 롤백되면 전송 기록도 남지 않는다.
 *
 * <p>개인정보 값은 넣지 않는다: 자원 ID·사원 ID·바뀐 항목 <b>이름</b>만. 값은 Open API(#203)로 조회한다.
 *
 * @param enterCd       자원의 법인(세션 법인이 아니라 자원이 속한 법인)
 * @param type          이벤트 종류
 * @param resourceId    자원 ID(사원 empId, 발령 apptId, 휴가 신청 reqId)
 * @param empId         관련 사원 ID(사원 이벤트는 resourceId 와 같다)
 * @param changedFields 바뀐 항목 이름(수정 이벤트만, 없으면 빈 목록)
 */
public record WebhookEvent(String enterCd, WebhookEventType type, long resourceId, long empId, List<String> changedFields) {

    public WebhookEvent {
        changedFields = changedFields == null ? List.of() : List.copyOf(changedFields);
    }

    public static WebhookEvent of(String enterCd, WebhookEventType type, long resourceId, long empId) {
        return new WebhookEvent(enterCd, type, resourceId, empId, List.of());
    }

    /** 같은 레코드 타입 두 값에서 값이 다른 구성요소 이름(선언 순서). 값 자체는 돌려주지 않는다. */
    public static List<String> changedComponents(Record before, Record after) {
        if (before.getClass() != after.getClass()) {
            throw new IllegalArgumentException("같은 레코드 타입이어야 해요");
        }
        List<String> out = new ArrayList<>();
        for (RecordComponent c : before.getClass().getRecordComponents()) {
            try {
                if (!Objects.equals(c.getAccessor().invoke(before), c.getAccessor().invoke(after))) {
                    out.add(c.getName());
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }
}
