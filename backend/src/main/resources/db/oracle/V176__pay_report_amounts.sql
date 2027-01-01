-- #570 단일세율 적용 시 신고 금액만 별도 보존한다. 일반·외부·기존 확정본은 원래 지급 금액을 쓴다.
ALTER TABLE pay_result ADD (
    report_taxable NUMBER(15),
    report_nontax  NUMBER(15),
    CONSTRAINT ck_pay_result_report CHECK (
        (report_taxable IS NULL AND report_nontax IS NULL) OR
        (report_taxable IS NOT NULL AND report_nontax IS NOT NULL))
);
ALTER TABLE pay_ledger_emp ADD (
    report_taxable NUMBER(15),
    report_nontax  NUMBER(15),
    CONSTRAINT ck_pay_ledger_emp_report CHECK (
        (report_taxable IS NULL AND report_nontax IS NULL) OR
        (report_taxable IS NOT NULL AND report_nontax IS NOT NULL))
);
