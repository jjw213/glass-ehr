-- 사용자 지정 급여 정책. 2026년 12월 귀속분부터 선택 적용하며 법정 시행일을 뜻하지 않는다.
-- 이미 같은 항목이 등록되어 있으면 덮어쓰지 않고 중단한다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_PREMIUM_TRUNC_UNIT', '고용보험료 끝수 버림 단위', 'WON',
            '사용자 지정 계산 기준(2026-12-28). 법정 절사 단위 및 시행일 미확인');
    legal_rate_api.insert_period('EMPLOYMENT_PREMIUM_TRUNC_UNIT', DATE '2026-12-01', NULL, 10, 'WON',
        '사용자 지정 기준. 근로자 실업급여와 사업주 실업급여·고용안정 부담분을 각각 10원 미만 절사',
        'https://github.com/jjw213/glass-ehr/blob/fix/employment-component-truncation/docs/legal-rate-seed-sources.md#employment-trunc',
        'payroll-policy-20261228');
END;
/
COMMIT;
