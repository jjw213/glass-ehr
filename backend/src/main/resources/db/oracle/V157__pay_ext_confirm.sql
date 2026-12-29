-- 대조용 기존 묶음에는 합계가 없다. 외부 확정용 묶음만 적용 시 합계를 검사한다.
ALTER TABLE pay_ext_batch_emp ADD (
    gross NUMBER(15), deduction_total NUMBER(15), net NUMBER(15),
    basis_text VARCHAR2(1000 CHAR), work_days NUMBER(5), work_minutes NUMBER(10),
    overtime_min NUMBER(10), night_min NUMBER(10), holiday_min NUMBER(10)
);
ALTER TABLE pay_run ADD (ext_batch_id NUMBER(15), ext_diff_count NUMBER(10));
ALTER TABLE pay_ledger_confirm ADD (ext_batch_id NUMBER(15), ext_diff_count NUMBER(10));
-- 외부 결과의 미기재 계산방법은 확정본까지 그대로 전달해 공개 전에 경고한다.
ALTER TABLE pay_result_item MODIFY (basis_text NULL);
-- 외부 정산의 환급은 부호를 보존한다. 우리 계산의 기존 세액 범위는 유지한다.
ALTER TABLE pay_result ADD (ext_batch_id NUMBER(15));
ALTER TABLE pay_result DROP CONSTRAINT ck_pay_result_income_tax;
ALTER TABLE pay_result DROP CONSTRAINT ck_pay_result_local_tax;
ALTER TABLE pay_result ADD CONSTRAINT ck_pay_result_income_tax CHECK (ext_batch_id IS NOT NULL OR income_tax >= 0);
ALTER TABLE pay_result ADD CONSTRAINT ck_pay_result_local_tax CHECK (ext_batch_id IS NOT NULL OR local_tax >= 0);
