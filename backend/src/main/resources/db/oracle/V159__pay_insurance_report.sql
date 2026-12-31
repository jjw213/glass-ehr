-- #503 원천별 담당자 확인 결과만 저장. 휴직 신고일은 pay_insurance_leave가 원본이다.
CREATE TABLE pay_insurance_report (
    enter_cd VARCHAR2(10 CHAR) NOT NULL,
    emp_id NUMBER(10) NOT NULL,
    source_kind VARCHAR2(20 CHAR) NOT NULL,
    source_id NUMBER(15) NOT NULL,
    insurance VARCHAR2(30 CHAR) NOT NULL,
    report_status VARCHAR2(12 CHAR) NOT NULL,
    report_date DATE,
    receipt VARCHAR2(200 CHAR),
    report_case VARCHAR2(24 CHAR),
    employee_count NUMBER(9),
    CONSTRAINT ck_pay_ins_report_count CHECK (employee_count > 0),
    updated_by VARCHAR2(50 CHAR) NOT NULL,
    updated_at TIMESTAMP(6) DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_pay_insurance_report PRIMARY KEY (enter_cd, emp_id, source_kind, source_id, insurance),
    CONSTRAINT ck_pay_ins_report_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ins_report_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_ins_report_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_pay_ins_report_status CHECK (report_status IN ('PENDING','MISSING','DONE','EXCLUDED')),
    CONSTRAINT ck_pay_ins_report_done CHECK (report_status <> 'DONE' OR report_date IS NOT NULL)
);
