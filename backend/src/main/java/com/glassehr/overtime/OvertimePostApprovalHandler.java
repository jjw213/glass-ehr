package com.glassehr.overtime;

import com.glassehr.approval.ApprovalCompletionHandler;
import org.springframework.stereotype.Component;

/**
 * 사후 신청용 결재선(#372). 법인 설정 OVERTIME_POST_APPROVAL_LINE = 1 이면 사후 신청을 이 유형으로 올려
 * 공통 결재의 결재선 지정에서 '연장·휴일근로(사후)'에 정한 결재선을 쓴다. 결과 반영은 사전 신청과 같은
 * {@link OvertimeApprovalHandler} 가 한다(한도 검사·마감 검사·집계 반영이 같다).
 */
@Component
public class OvertimePostApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "OVERTIME_POST";

    private final OvertimeApprovalHandler base;

    public OvertimePostApprovalHandler(OvertimeApprovalHandler base) {
        this.base = base;
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    @Override
    public String label() {
        return "연장·휴일근로(사후)";
    }

    @Override
    public String module() {
        return base.module();
    }

    @Override
    public Object requestDetail(String enterCd, long requestRef) {
        return base.requestDetail(enterCd, requestRef);
    }

    @Override
    public String approvalWarning(String enterCd, long requestRef) {
        return base.approvalWarning(enterCd, requestRef);
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        base.onApproved(enterCd, requestRef);
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        base.onRejected(enterCd, requestRef);
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        base.onWithdrawn(enterCd, requestRef);
    }
}
