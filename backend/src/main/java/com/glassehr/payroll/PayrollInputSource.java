package com.glassehr.payroll;

/** 급여 입력 원장 행의 출처 종류(docs/common-parts-design.md 3.1, V085 ck_payroll_input_source). */
public enum PayrollInputSource {
    /** 근태 월 마감 확정본(source_ref = 근태 귀속월 YYYYMM) */
    ATTENDANCE,
    /** 보상휴가 발생 내역(source_ref = comp_leave_grant.grant_id) */
    COMP_LEAVE,
    /** 승인된 신청서(후속) */
    REQUEST,
    /** 복리후생(후속) */
    WELFARE,
    /** 수기 입력(source_ref = 원래 귀속월 YYYYMM, 그 달 값이면 귀속월과 같고 마감 뒤 소급 조정이면 앞 달). 근거 필수 */
    MANUAL,
    /** 업로드 파일(후속). 근거 필수 */
    FILE,
    /** 임금 인상 소급 재산정 반영(#511, V167, source_ref = 원래 귀속월 YYYYMM). 항목별 내역은 pay_retro_item */
    RETRO;

    public static final String FORM_REF_PREFIX = "FORM:";

    public boolean reasonRequired() {
        return this == MANUAL || this == FILE;
    }
}
