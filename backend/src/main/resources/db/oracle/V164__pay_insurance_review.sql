-- #501 금액은 고지·확정 급여에서 읽고 담당자의 처리 기록만 보관한다.
CREATE TABLE pay_insurance_review (
    enter_cd VARCHAR2(10 CHAR) NOT NULL,
    pay_month CHAR(6 CHAR) NOT NULL,
    emp_id NUMBER(15) NOT NULL,
    insurance VARCHAR2(30 CHAR) NOT NULL,
    status VARCHAR2(12 CHAR) NOT NULL CHECK (status IN ('OPEN','CHECKING','DONE')),
    memo VARCHAR2(200 CHAR),
    updated_by VARCHAR2(50 CHAR) NOT NULL,
    updated_at TIMESTAMP(6) DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_pay_ins_review PRIMARY KEY (enter_cd,pay_month,emp_id,insurance),
    CONSTRAINT ck_pay_ins_review_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ins_review_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_ins_review_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_pay_ins_review_kind CHECK (insurance IN ('NATIONAL_PENSION','HEALTH','LONG_TERM_CARE',
        'EMPLOYMENT','INDUSTRIAL_ACCIDENT'))
);
