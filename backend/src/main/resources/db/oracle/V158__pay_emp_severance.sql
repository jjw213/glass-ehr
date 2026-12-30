-- #425 퇴직급여 유형과 담당자가 입력한 퇴직소득세. 미등록 사원의 유형을 추정하지 않는다.
CREATE TABLE pay_emp_severance (
    enter_cd VARCHAR2(10 CHAR) NOT NULL,
    emp_id NUMBER(10) NOT NULL,
    plan_type VARCHAR2(12 CHAR) NOT NULL,
    income_tax NUMBER(15),
    CONSTRAINT pk_pay_emp_severance PRIMARY KEY (enter_cd, emp_id),
    CONSTRAINT ck_pay_sev_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_sev_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_sev_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_pay_sev_plan CHECK (plan_type IN ('SEVERANCE','DB','DC')),
    CONSTRAINT ck_pay_sev_tax CHECK (income_tax >= 0)
);
