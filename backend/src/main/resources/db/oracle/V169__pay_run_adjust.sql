-- 급여 차수 사원별 항목 금액 조정(2026-12-30 사용자 요청): 계산 결과를 담당자가 고쳐 그 금액으로 고정한다.
-- 다시 계산해도 유지되고(계산값 대신 이 금액), 확정 뒤에는 바꿀 수 없다(서비스가 단계로 막음).
-- item_code 는 지급·공제 급여항목 코드, 또는 INCOME_TAX(소득세)·LOCAL_TAX(지방소득세).
CREATE TABLE pay_run_adjust (
    enter_cd   VARCHAR2(10 CHAR)  NOT NULL,
    run_id     NUMBER(15)         NOT NULL,
    emp_id     NUMBER(15)         NOT NULL,
    item_code  VARCHAR2(50 CHAR)  NOT NULL,
    amount     NUMBER(15)         NOT NULL,
    reason     VARCHAR2(200 CHAR) NOT NULL,
    created_by VARCHAR2(50 CHAR)  NOT NULL,
    created_at TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_pay_run_adjust PRIMARY KEY (enter_cd, run_id, emp_id, item_code),
    CONSTRAINT ck_pay_run_adjust_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_run_adjust_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_run_adjust_target FOREIGN KEY (enter_cd, run_id, emp_id)
        REFERENCES pay_run_target (enter_cd, run_id, emp_id) ON DELETE CASCADE,
    CONSTRAINT ck_pay_run_adjust_amount CHECK (amount >= 0)
);
