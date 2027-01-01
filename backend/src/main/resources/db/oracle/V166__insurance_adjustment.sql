-- #504 원본은 계산 결과와 독립적으로 보존한다. 같은 원본 번호의 보험·부담별 일정은 한 번만 등록한다.
CREATE TABLE pay_ins_adjustment (
    enter_cd VARCHAR2(10 CHAR) NOT NULL,
    adjustment_id NUMBER(15) GENERATED ALWAYS AS IDENTITY,
    emp_id NUMBER(15) NOT NULL,
    reference_no VARCHAR2(40 CHAR) NOT NULL,
    source_kind VARCHAR2(30 CHAR) NOT NULL CHECK (source_kind IN ('GENERAL','ANNUAL')),
    insurance VARCHAR2(30 CHAR) NOT NULL,
    payer VARCHAR2(10 CHAR) NOT NULL CHECK (payer IN ('EMPLOYEE','EMPLOYER')),
    origin_month CHAR(6) NOT NULL,
    period_from DATE NOT NULL,
    period_to DATE NOT NULL,
    amount NUMBER(15) NOT NULL,
    payment_plan VARCHAR2(4000 BYTE) NOT NULL,
    created_by VARCHAR2(100 CHAR) NOT NULL,
    created_at TIMESTAMP DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_pay_ins_adjustment PRIMARY KEY (enter_cd, adjustment_id),
    CONSTRAINT uq_pay_ins_adjustment UNIQUE (enter_cd, emp_id, reference_no, insurance, payer),
    CONSTRAINT ck_pay_adjust_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_adjust_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_adjust_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_pay_adjust_period CHECK (period_from<=period_to AND amount<>0)
);
-- 사업주도 환급액이 당월 보험료보다 클 수 있다.
ALTER TABLE pay_result_insurance DROP CONSTRAINT ck_pay_result_ins_amount;
ALTER TABLE pay_result_insurance ADD CONSTRAINT ck_pay_result_ins_amount CHECK (base_applied>=0 AND premium>=0);


-- 휴직은 기존 균등 일정, 일반·연말정산은 원본에 명시된 월과 금액을 사용한다.
CREATE OR REPLACE VIEW pay_ins_installment_plan AS
SELECT b.enter_cd, b.emp_id, b.source_kind, b.source_id, b.insurance, b.payer,
       n.seq installment_no, ADD_MONTHS(TO_DATE(b.pay_month || '01','YYYYMMDD'), n.seq-1) due_month,
       CASE WHEN n.seq=1 THEN b.applied ELSE b.scheduled END scheduled, a.run_id, a.pay_month applied_month, a.applied
FROM pay_ins_settlement_balance b
CROSS APPLY (SELECT LEVEL seq FROM dual CONNECT BY LEVEL <= b.installment_count) n
LEFT JOIN pay_ins_settlement_balance a ON a.enter_cd=b.enter_cd AND a.emp_id=b.emp_id
    AND a.source_kind=b.source_kind AND a.source_id=b.source_id AND a.insurance=b.insurance
    AND a.payer=b.payer AND a.installment_no=n.seq AND a.applied<>0
WHERE b.installment_no=1 AND b.applied<>0 AND b.source_kind='LEAVE'
UNION ALL
SELECT p.enter_cd,p.emp_id,p.source_kind,p.adjustment_id,p.insurance,p.payer,p.seq,
       TO_DATE(SUBSTR(p.part,1,7)||'-01','YYYY-MM-DD'),TO_NUMBER(REPLACE(SUBSTR(p.part,9),'N')),
       b.run_id,b.pay_month,b.applied
FROM (
    SELECT a.*,n.seq,REGEXP_SUBSTR(a.payment_plan,'[^|]+',1,n.seq) part
    FROM pay_ins_adjustment a
    CROSS APPLY (SELECT LEVEL seq FROM dual CONNECT BY LEVEL <= REGEXP_COUNT(a.payment_plan,'[|]')+1) n
) p
LEFT JOIN pay_ins_settlement_balance b ON b.enter_cd=p.enter_cd AND b.source_kind=p.source_kind
    AND b.source_id=p.adjustment_id AND b.emp_id=p.emp_id AND b.insurance=p.insurance
    AND b.payer=p.payer AND b.installment_no=p.seq;
