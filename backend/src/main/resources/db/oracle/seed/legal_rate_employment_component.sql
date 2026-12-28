-- 사용자 지정 급여 정책. 2026년 12월 귀속분부터 선택 적용하며 법정 시행일을 뜻하지 않는다.
-- 이미 같은 항목이 등록되어 있으면 덮어쓰지 않고 중단한다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_TRUNC_BY_COMPONENT', '고용보험 사업주 부담 항목별 절사 여부', 'FLAG',
            '사용자 지정 계산 기준(2026-12-28). 법정 절사 순서 및 시행일 미확인');
    legal_rate_api.insert_period('EMPLOYMENT_TRUNC_BY_COMPONENT', DATE '2026-12-01', NULL, 1, 'FLAG',
        '사용자 지정 기준. 사업주 실업급여와 고용안정 부담분을 각각 절사 후 합산. 미등록 또는 0이면 합산 후 절사',
        'https://github.com/jjw213/glass-ehr/blob/fix/employment-component-truncation/docs/legal-rate-seed-sources.md#employment-trunc',
        'payroll-policy-20261228');
END;
/
COMMIT;
