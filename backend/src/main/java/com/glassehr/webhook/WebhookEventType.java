package com.glassehr.webhook;

import com.glassehr.tenant.TenantModules;
import java.util.Arrays;
import java.util.Optional;

/**
 * 웹훅 이벤트 종류(#204). 값(code)은 V069 {@code tenant_webhook.events} 에 쉼표로 이어 저장한다.
 * {@link #module} 이 꺼진 고객사에는 그 이벤트를 보내지 않는다(docs/saas-design.md 2.4).
 * 휴가 이벤트는 지금 있는 휴가 신청인 육아휴직·가족돌봄휴직·육아기 단축근무 신청(familyleave)에서 난다.
 */
public enum WebhookEventType {
    EMPLOYEE_CREATED("employee.created", "사원 등록", TenantModules.HR),
    EMPLOYEE_UPDATED("employee.updated", "사원 기본정보 수정", TenantModules.HR),
    EMPLOYEE_RETIRED("employee.retired", "사원 퇴직 처리", TenantModules.HR),
    APPOINTMENT_CREATED("appointment.created", "발령 등록", TenantModules.HR),
    APPOINTMENT_UPDATED("appointment.updated", "발령 수정", TenantModules.HR),
    APPOINTMENT_CONFIRMED("appointment.confirmed", "발령 확정", TenantModules.HR),
    APPOINTMENT_CANCELLED("appointment.cancelled", "취소 발령 등록", TenantModules.HR),
    LEAVE_REQUESTED("leave.requested", "휴가(휴직·단축) 신청", TenantModules.ATTENDANCE),
    LEAVE_APPROVED("leave.approved", "휴가(휴직·단축) 승인", TenantModules.ATTENDANCE),
    LEAVE_REJECTED("leave.rejected", "휴가(휴직·단축) 반려", TenantModules.ATTENDANCE),
    LEAVE_CANCELLED("leave.cancelled", "휴가(휴직·단축) 취소", TenantModules.ATTENDANCE);

    private final String code;
    private final String label;
    private final String module;

    WebhookEventType(String code, String label, String module) {
        this.code = code;
        this.label = label;
        this.module = module;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public String module() {
        return module;
    }

    static Optional<WebhookEventType> of(String code) {
        return Arrays.stream(values()).filter(t -> t.code.equals(code)).findFirst();
    }
}
