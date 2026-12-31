-- #512 기준정보 변경형 신청서. 지급 계좌(PAY_ACCOUNT)·원천징수 비율(PAY_WITHHOLDING) 전용 버전은 서버가 칸을 고정한다.
-- 계좌 신청의 values_json 에는 가린 값만 남기고 원문은 account_no_enc 에 법인 키로 암호화한다.
ALTER TABLE form_def_version DROP CONSTRAINT ck_form_ver_link_rule;
ALTER TABLE form_def_version DROP CONSTRAINT ck_form_ver_link;
ALTER TABLE form_def_version ADD CONSTRAINT ck_form_ver_link
    CHECK (link_type IN ('NONE','PAYROLL','PAY_ACCOUNT','PAY_WITHHOLDING'));
ALTER TABLE form_def_version ADD CONSTRAINT ck_form_ver_link_rule CHECK (
    (link_type IN ('NONE','PAY_ACCOUNT','PAY_WITHHOLDING') AND link_rule IS NULL)
    OR (link_type = 'PAYROLL' AND link_rule IS NOT NULL));

ALTER TABLE form_request ADD (
    account_no_enc RAW(128),
    account_key_version NUMBER(10),
    applied_account_id NUMBER(19),
    applied_from DATE,
    prior_account_id NUMBER(19),
    prior_account_to DATE,
    -- 원천징수 비율 신청이 만든 pay_emp_tax_family 행. 같은 신청은 한 번만 반영한다.
    applied_tax_family_id NUMBER(19),
    CONSTRAINT ck_form_account_key CHECK (
        (account_no_enc IS NULL AND account_key_version IS NULL)
        OR (account_no_enc IS NOT NULL AND account_key_version IS NOT NULL))
);
