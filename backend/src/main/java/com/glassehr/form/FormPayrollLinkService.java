package com.glassehr.form;

import com.glassehr.auth.AuthUser;
import com.glassehr.form.FormPayrollLink.Rule;
import com.glassehr.form.FormSchema.Field;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 신청서가 제공하는 연계 계약. 급여항목 검사와 원장 처리는 급여 모듈이 구현한다. */
public interface FormPayrollLinkService {

    /** 양식 빌더에서 고를 급여항목(오늘 적용 버전). */
    record PayItemOption(String itemCode, String itemName, String itemKind, String taxType) {
    }

    /** 양식 관리 화면의 신청서 한 건(승인 후 취소용). */
    record ManagedRequest(long requestId, long empId, String title, String status, LocalDateTime submittedAt,
            LocalDateTime decidedAt, String cancelledBy, LocalDateTime cancelledAt, String cancelReason) {

        public static ManagedRequest of(FormStore.Request r) {
            return new ManagedRequest(r.requestId(), r.empId(), r.title(), r.status(), r.submittedAt(), r.decidedAt(),
                    r.cancelledBy(), r.cancelledAt(), r.cancelReason());
        }
    }

    record CancelRequest(String reason) {
    }

    void requirePayrollEnabled(String enterCd);

    String maskedAccount(String accountNo);

    void lockAccountChange(String enterCd, long empId);

    void saveAccount(String enterCd, long empId, long requestId, String accountNo);

    /** 원천징수 비율 변경 양식 칸(선택지는 버전 적용 시작일의 legal_rate). */
    List<Field> withholdingFields(String enterCd, LocalDate effectiveFrom);

    /** 원천징수 비율 변경 신청 제출 검사(신청일 = today). */
    void checkWithholding(String enterCd, long empId, java.util.Map<String, Object> values, LocalDate today);

    void check(String enterCd, Rule rule, List<Field> fields, LocalDate effectiveFrom);

    List<PayItemOption> payItems(AuthUser user);

    List<ManagedRequest> requests(AuthUser user, long formId);

    ManagedRequest cancel(AuthUser user, long formId, long requestId, CancelRequest req);
}
