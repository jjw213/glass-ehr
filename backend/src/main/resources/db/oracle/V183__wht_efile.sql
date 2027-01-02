-- 원천세 홈택스 전자신고 파일(#559, docs/withholding-design.md 4장·5장 7번).
--   1. 급여 하위 옵션 payroll.filing_file(신고 파일). 전자신고 파일은 업무 옵션(payroll.withholding_tax)과 이 옵션을 모두 요구한다.
--   2. pay_form_print(_log).purpose 에 EFILE(전자신고 파일)을 더한다. 파일 해시는 input_hash 에 내려받는 바이트 그대로의 SHA-256 을
--      적고, 생성·재생성·실패마다 출력 이력에 한 줄 남긴다. 파일 내용은 저장하지 않는다(요청 때마다 마감본에서 다시 만든다).
-- 주민번호·계좌·홈택스 사용자ID 는 저장하지 않는다. 법정 수치 없음.

ALTER TABLE tenant_module_option DROP CONSTRAINT ck_tenant_module_option_key;
ALTER TABLE tenant_module_option ADD CONSTRAINT ck_tenant_module_option_key CHECK (option_key IN
    ('attendance.demo_option', 'payroll.bank_transfer', 'payroll.withholding_tax', 'payroll.simple_pay_stmt',
     'payroll.year_end_settlement', 'payroll.filing_file'));

ALTER TABLE pay_form_print DROP CONSTRAINT ck_pay_form_print_purpose;
ALTER TABLE pay_form_print ADD CONSTRAINT ck_pay_form_print_purpose CHECK (purpose IN ('REVIEW', 'OFFICIAL', 'EFILE'));

ALTER TABLE pay_form_print_log DROP CONSTRAINT ck_pay_form_print_log_purpose;
ALTER TABLE pay_form_print_log ADD CONSTRAINT ck_pay_form_print_log_purpose CHECK (purpose IN ('REVIEW', 'OFFICIAL', 'EFILE'));
