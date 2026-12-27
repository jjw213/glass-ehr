-- #420 급여대장 확정본(docs/payroll-design.md 4.5·8.1·8.3).
--   차수를 확정(CALCULATED → CONFIRMED)하는 순간의 급여대장 값을 사원 이름·부서·사업장·항목 이름까지 그대로 복사해 둔다.
--   이후 사원 마스터·조직·급여항목이 바뀌어도 확정본은 그대로다(행을 고치거나 지우는 코드 경로가 없다, 8.3 물리 삭제 없음).
--   확정을 되돌렸다가 다시 확정하면 confirm_no 가 하나 늘어난 새 확정본을 만들고 앞 확정본도 남긴다.
--   임금대장 기재사항 근거: 근로기준법 제48조 제1항(원문 미확인), 시행령 제27조 제1항 제1호~제10호(2026-12-27 law.go.kr 원문 확인,
--   https://www.law.go.kr/LSW/lsLinkCommonInfo.do?chrClsCd=010202&lspttninfSeq=171511).
--     1 성명(emp_name) 2 생년월일·사원번호(birth_date·emp_no) 3 고용 연월일(hire_date) 4 종사하는 업무(job_desc)
--     5 계산기초(pay_ledger_line.basis_text) 6 근로일수(work_days) 7 근로시간수(work_minutes)
--     8 연장·야간·휴일 시간수(overtime_min·night_min·holiday_min) 9 내역별 금액(pay_ledger_line PAY)
--     10 공제 금액(pay_ledger_line DEDUCT). 사업장별로 묶어 볼 수 있게 site_code·site_name 도 둔다.
--   근로일수·근로시간수는 근태 월 마감 확정본에서 읽고, 근태를 쓰지 않으면 비워 둔다(null).
-- 법정 수치 없음.

CREATE TABLE pay_ledger_confirm (
    enter_cd         VARCHAR2(10 CHAR)  NOT NULL,
    run_id           NUMBER(15)         NOT NULL,
    confirm_no       NUMBER(5)          NOT NULL,
    pay_month        VARCHAR2(6 CHAR)   NOT NULL,
    run_kind         VARCHAR2(20 CHAR)  NOT NULL,
    run_name         VARCHAR2(100 CHAR) NOT NULL,
    pay_date         DATE               NOT NULL,
    calc_version     NUMBER(15)         NOT NULL,
    emp_count        NUMBER(7)          NOT NULL,
    gross_total      NUMBER(15)         NOT NULL,
    deduction_total  NUMBER(15)         NOT NULL,
    net_total        NUMBER(15)         NOT NULL,
    employer_total   NUMBER(15)         NOT NULL,
    confirmed_by     VARCHAR2(50 CHAR)  NOT NULL,
    confirmed_at     TIMESTAMP          DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_pay_ledger_confirm PRIMARY KEY (enter_cd, run_id, confirm_no),
    CONSTRAINT ck_pay_ledger_confirm_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ledger_confirm_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_ledger_confirm_run FOREIGN KEY (enter_cd, run_id) REFERENCES pay_run (enter_cd, run_id),
    CONSTRAINT ck_pay_ledger_confirm_sum CHECK (net_total = gross_total - deduction_total)
);

CREATE TABLE pay_ledger_emp (
    enter_cd           VARCHAR2(10 CHAR)  NOT NULL,
    run_id             NUMBER(15)         NOT NULL,
    confirm_no         NUMBER(5)          NOT NULL,
    emp_id             NUMBER(15)         NOT NULL,
    emp_no             VARCHAR2(20 CHAR)  NOT NULL,
    emp_name           VARCHAR2(100 CHAR) NOT NULL,
    birth_date         DATE,
    hire_date          DATE,
    retire_date        DATE,
    site_code          VARCHAR2(20 CHAR),
    site_name          VARCHAR2(100 CHAR),
    dept_id            NUMBER(15),
    dept_name          VARCHAR2(200 CHAR),
    job_desc           VARCHAR2(500 CHAR),
    work_days          NUMBER(5),
    work_minutes       NUMBER(10),
    overtime_min       NUMBER(10),
    night_min          NUMBER(10),
    holiday_min        NUMBER(10),
    gross              NUMBER(15)         NOT NULL,
    taxable            NUMBER(15)         NOT NULL,
    nontax             NUMBER(15)         NOT NULL,
    deduction_total    NUMBER(15)         NOT NULL,
    net                NUMBER(15)         NOT NULL,
    employer_amount    NUMBER(15)         NOT NULL,

    CONSTRAINT pk_pay_ledger_emp PRIMARY KEY (enter_cd, run_id, confirm_no, emp_id),
    CONSTRAINT ck_pay_ledger_emp_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ledger_emp_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_ledger_emp_confirm FOREIGN KEY (enter_cd, run_id, confirm_no)
        REFERENCES pay_ledger_confirm (enter_cd, run_id, confirm_no),
    CONSTRAINT ck_pay_ledger_emp_sum CHECK (net = gross - deduction_total)
);

-- line_kind: PAY(지급 항목) · DEDUCT(근로자 공제: 4대보험 근로자분·소득세·지방소득세) · EMPLOYER(회사 부담 4대보험, 인건비용)
CREATE TABLE pay_ledger_line (
    enter_cd    VARCHAR2(10 CHAR)   NOT NULL,
    run_id      NUMBER(15)          NOT NULL,
    confirm_no  NUMBER(5)           NOT NULL,
    emp_id      NUMBER(15)          NOT NULL,
    seq         NUMBER(5)           NOT NULL,
    line_kind   VARCHAR2(10 CHAR)   NOT NULL
        CONSTRAINT ck_pay_ledger_line_kind CHECK (line_kind IN ('PAY', 'DEDUCT', 'EMPLOYER')),
    item_code   VARCHAR2(50 CHAR)   NOT NULL,
    item_name   VARCHAR2(100 CHAR)  NOT NULL,
    amount      NUMBER(15)          NOT NULL,
    quantity    NUMBER(15),
    basis_text  VARCHAR2(1000 CHAR),

    CONSTRAINT pk_pay_ledger_line PRIMARY KEY (enter_cd, run_id, confirm_no, emp_id, seq),
    CONSTRAINT ck_pay_ledger_line_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ledger_line_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_ledger_line_emp FOREIGN KEY (enter_cd, run_id, confirm_no, emp_id)
        REFERENCES pay_ledger_emp (enter_cd, run_id, confirm_no, emp_id)
);
