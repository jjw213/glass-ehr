package com.glassehr.form;

import java.util.Map;

/**
 * 사용자 신청서 승인 후 연계 지점(docs/common-parts-design.md 4.4). 결재 최종 승인과 같은 트랜잭션에서
 * 동기로 발행한다. 연계 처리(@EventListener)가 예외를 던지면 승인도 되돌려진다.
 * linkType 과 values 는 신청서가 가리키는 불변 버전의 연계 설정·제출 값이다(현재 양식 설정을 다시 읽지 않음, 4.5).
 * 연계 종류 PAYROLL 은 {@link FormPayrollLinkService#onApproved}가 받아 급여 입력 원장에 줄을 쌓는다(#298).
 */
public record FormRequestApprovedEvent(String enterCd, long requestId, long formId, String formKey,
        long versionId, String linkType, long empId, Map<String, Object> values) {
}
