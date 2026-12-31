-- #507 법인별 급여항목 버전. 0은 이월 불가, 양수는 작은 순서부터 공제한다.
ALTER TABLE pay_item ADD (
    carry_priority NUMBER(5) DEFAULT 1 NOT NULL CHECK (carry_priority >= 0),
    carry_count NUMBER(5) DEFAULT 1 NOT NULL CHECK (carry_count >= 1)
);
-- DEDUCT의 source_id는 발생 차수, insurance는 그 차수의 사원별 공제 순번이다.
-- 휴직 보험 분납 계획에는 공제 회수 행을 포함하지 않는다.
CREATE OR REPLACE VIEW pay_ins_installment_plan AS
SELECT b.enter_cd, b.emp_id, b.source_kind, b.source_id, b.insurance, b.payer,
       n.seq installment_no, ADD_MONTHS(TO_DATE(b.pay_month || '01','YYYYMMDD'), n.seq-1) due_month,
       CASE WHEN n.seq=1 THEN b.applied ELSE b.scheduled END scheduled, a.run_id, a.pay_month applied_month, a.applied
FROM pay_ins_settlement_balance b
CROSS APPLY (SELECT LEVEL seq FROM dual CONNECT BY LEVEL <= b.installment_count) n
LEFT JOIN pay_ins_settlement_balance a ON a.enter_cd=b.enter_cd AND a.emp_id=b.emp_id
    AND a.source_kind=b.source_kind AND a.source_id=b.source_id AND a.insurance=b.insurance
    AND a.payer=b.payer AND a.installment_no=n.seq AND a.applied<>0
WHERE b.source_kind='LEAVE' AND b.installment_no=1 AND b.applied<>0;
