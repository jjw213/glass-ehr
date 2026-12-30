-- #494 같은 발생 건(source_kind, source_id)의 월별 증감. 계산 결과 교체 시 해당 차수만 함께 지운다.
CREATE TABLE pay_ins_settlement (
    enter_cd VARCHAR2(10 CHAR) NOT NULL,
    run_id NUMBER(15) NOT NULL,
    emp_id NUMBER(15) NOT NULL,
    source_kind VARCHAR2(30 CHAR) NOT NULL,
    source_id NUMBER(15) NOT NULL,
    insurance VARCHAR2(30 CHAR) NOT NULL,
    payer VARCHAR2(10 CHAR) NOT NULL CHECK (payer IN ('EMPLOYEE','EMPLOYER')),
    period_from DATE NOT NULL,
    period_to DATE,
    opening_balance NUMBER(15) NOT NULL,
    principal NUMBER(15) NOT NULL,
    applied NUMBER(15) NOT NULL,
    included_notice NUMBER(15) DEFAULT 0 NOT NULL,
    included_input NUMBER(15) DEFAULT 0 NOT NULL,
    installment_no NUMBER(5) NOT NULL,
    installment_count NUMBER(5) NOT NULL,
    scheduled NUMBER(15) NOT NULL,
    CONSTRAINT ck_pay_ins_settle_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ins_settle_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT pk_pay_ins_settlement PRIMARY KEY
        (enter_cd,run_id,emp_id,source_kind,source_id,insurance,payer),
    CONSTRAINT fk_pay_ins_settlement_result FOREIGN KEY (enter_cd,run_id,emp_id)
        REFERENCES pay_result (enter_cd,run_id,emp_id) ON DELETE CASCADE,
    CONSTRAINT ck_pay_ins_settle_seq CHECK (installment_no BETWEEN 0 AND installment_count)
);
-- 발생월·반영월은 차수 귀속월. 취소한 차수는 합산하지 않으며 잔액을 별도로 갱신하지 않는다.
CREATE VIEW pay_ins_settlement_balance AS
SELECT s.*, r.pay_month, r.stage,
       SUM(s.principal - s.applied) OVER (
           PARTITION BY s.enter_cd,s.emp_id,s.source_kind,s.source_id,s.insurance,s.payer
           ORDER BY r.pay_month,s.run_id ROWS UNBOUNDED PRECEDING) balance
FROM pay_ins_settlement s JOIN pay_run r ON r.enter_cd=s.enter_cd AND r.run_id=s.run_id
WHERE r.stage IN ('CONFIRMED','PAID');

ALTER TABLE pay_insurance_notice ADD (
    included_settle NUMBER(15) DEFAULT 0 NOT NULL,
    CONSTRAINT ck_notice_included CHECK (included_settle BETWEEN 0 AND employee_amount)
);
ALTER TABLE pay_insurance_leave ADD installment_request_date DATE;

-- 첫 정산 시 정해진 균등 분납 계획과 각 회차의 실제 반영 차수를 연결한다.
CREATE VIEW pay_ins_installment_plan AS
SELECT b.enter_cd, b.emp_id, b.source_kind, b.source_id, b.insurance, b.payer,
       n.seq installment_no, ADD_MONTHS(TO_DATE(b.pay_month || '01','YYYYMMDD'), n.seq-1) due_month,
       CASE WHEN n.seq=1 THEN b.applied ELSE b.scheduled END scheduled, a.run_id, a.pay_month applied_month, a.applied
FROM pay_ins_settlement_balance b
CROSS APPLY (SELECT LEVEL seq FROM dual CONNECT BY LEVEL <= b.installment_count) n
LEFT JOIN pay_ins_settlement_balance a ON a.enter_cd=b.enter_cd AND a.emp_id=b.emp_id
    AND a.source_kind=b.source_kind AND a.source_id=b.source_id AND a.insurance=b.insurance
    AND a.payer=b.payer AND a.installment_no=n.seq AND a.applied<>0
WHERE b.installment_no=1 AND b.applied<>0;
