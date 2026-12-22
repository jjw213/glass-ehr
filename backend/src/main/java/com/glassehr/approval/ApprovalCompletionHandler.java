package com.glassehr.approval;

/**
 * 결재 결과를 받는 모듈 쪽 구현(docs/approval-line-design.md §5). 신청 유형마다 하나의 빈을 둔다.
 * 결재 기능은 모듈 데이터를 직접 바꾸지 않고, 이 콜백으로 알린다. 콜백은 결재 처리와 같은 트랜잭션에서 돈다.
 * 콜백이 예외를 던지면 결재 처리도 되돌려진다(예: 승인 시점 법정 한도 검사에 걸리면 승인되지 않음).
 * enterCd 는 결재 문서의 법인이다(#127). 원본 신청도 이 법인 안에서만 찾는다.
 */
public interface ApprovalCompletionHandler {

    /** 신청 유형 코드(대문자·밑줄). 템플릿·결재 문서의 request_type. */
    String requestType();

    /** 화면 표시 이름. */
    String label();

    /**
     * 원본 신청이 속한 모듈(TenantModules, #287). {@code null}이면 결재 모듈 자체(사용자 신청서). 이 모듈이 꺼진
     * 고객사에서는 결재선 유형 목록에서 빠지고, 이미 진행 중인 문서는 조회만 된다(승인·반려·회수 403).
     */
    default String module() {
        return null;
    }

    /**
     * {@link #requestType()}를 접두사로 여러 유형을 맡으면 true. 사용자 신청서는 "CUSTOM:" + 양식 키 유형을
     * 핸들러 하나가 맡는다(docs/common-parts-design.md 4.3·4.4).
     */
    default boolean prefixType() {
        return false;
    }

    /** 접두사 핸들러가 이 법인에서 받는 유형과 이름(결재선 설정 목록). */
    default java.util.List<ApprovalDtos.RequestTypeView> requestTypes(String enterCd) {
        return java.util.List.of();
    }

    /** 결재자가 검토할 원본 신청 내용. 원본이 없으면 {@code null}. */
    default Object requestDetail(String enterCd, long requestRef) {
        return null;
    }

    /**
     * 승인 전에 결재자에게 알릴 경고(#291: 연차 사용 시기 지정일의 근로 신청 등). {@code null}이 아니면
     * 결재자는 의견란에 승인 사유를 적어야 승인할 수 있다(사유는 처리 이력에 남는다).
     */
    default String approvalWarning(String enterCd, long requestRef) {
        return null;
    }

    /** 마지막 단계까지 승인됐다. */
    void onApproved(String enterCd, long requestRef);

    /** 반려됐다. */
    void onRejected(String enterCd, long requestRef);

    /** 신청자가 회수했다. */
    void onWithdrawn(String enterCd, long requestRef);
}
