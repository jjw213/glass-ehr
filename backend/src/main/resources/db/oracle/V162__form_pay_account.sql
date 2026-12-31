-- #512 지급 계좌 전용 버전만 고정 칸을 사용한다. values_json에는 가린 값만 남긴다.
ALTER TABLE form_def_version DROP CONSTRAINT ck_form_ver_link_rule;
ALTER TABLE form_def_version DROP CONSTRAINT ck_form_ver_link;
ALTER TABLE form_def_version ADD CONSTRAINT ck_form_ver_link CHECK (link_type IN ('NONE','PAYROLL','PAY_ACCOUNT'));
ALTER TABLE form_def_version ADD CONSTRAINT ck_form_ver_link_rule CHECK (
    (link_type IN ('NONE','PAY_ACCOUNT') AND link_rule IS NULL)
    OR (link_type = 'PAYROLL' AND link_rule IS NOT NULL));

ALTER TABLE form_request ADD (
    account_no_enc RAW(128),
    account_key_version NUMBER(10),
    applied_account_id NUMBER(19),
    applied_from DATE,
    prior_account_id NUMBER(19),
    prior_account_to DATE,
    CONSTRAINT ck_form_account_key CHECK (
        (account_no_enc IS NULL AND account_key_version IS NULL)
        OR (account_no_enc IS NOT NULL AND account_key_version IS NOT NULL))
);
