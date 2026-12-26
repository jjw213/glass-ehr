-- V143: 법인별 사번 규칙 (2026-12-26, 저장소 주인 결정)
-- 회사마다 사번 형식이 달라서 '사업장-입사연도-순번'(S01-2026-001) 고정 형식을 풀고, 법인마다 채번 형식을 정한다.
-- 1. employee.emp_no: 영문·숫자로 시작하고 영문·숫자·. _ - 만(2~20자). 로그인 아이디 규칙(사번을 아이디로 쓰는 자동 계정 #445)과
--    같은 문자만 허용한다. 사업장코드와 앞 3자리가 같아야 한다는 제약은 없앤다. 기존 사번은 모두 이 규칙을 만족한다.
-- 2. emp_no_rule: 법인별 형식. 토큰 YYYY(입사연도 4자리)·YY(2자리)·SITE(사업장코드)·SEQ(순번)를 중괄호로 감싸 쓴다(EmpNoRule).
--    행이 없으면 지금 형식(사업장-입사연도-순번, 순번 3자리)을 쓴다.
-- 3. emp_no_seq: 순번 범위. 형식에 사업장이 없으면 site_code '*', 입사연도가 없으면 hire_year 0 행에 센다
--    ('*'만 사업장 FK 검사에서 제외한다). 순번 자릿수는 1~6.
-- 법령 수치 없음. 정규식에 중괄호를 쓰지 않는다(V006 참고).

ALTER TABLE employee MODIFY (emp_no VARCHAR2(20 CHAR));
ALTER TABLE employee DROP CONSTRAINT ck_employee_emp_no;
ALTER TABLE employee DROP CONSTRAINT ck_employee_emp_no_site;
ALTER TABLE employee ADD CONSTRAINT ck_employee_emp_no
    CHECK (REGEXP_LIKE(emp_no, '^[A-Za-z0-9][A-Za-z0-9._-]*$', 'c') AND LENGTH(emp_no) >= 2);

ALTER TABLE emp_no_seq DROP CONSTRAINT fk_emp_no_seq_site;
ALTER TABLE emp_no_seq ADD (
    ref_site_code GENERATED ALWAYS AS (CASE WHEN site_code <> '*' THEN site_code END) VIRTUAL
);
ALTER TABLE emp_no_seq ADD CONSTRAINT fk_emp_no_seq_site FOREIGN KEY (enter_cd, ref_site_code)
    REFERENCES biz_site (enter_cd, site_code);
ALTER TABLE emp_no_seq DROP CONSTRAINT ck_emp_no_seq_range;
ALTER TABLE emp_no_seq MODIFY (last_seq NUMBER(6));
ALTER TABLE emp_no_seq ADD CONSTRAINT ck_emp_no_seq_range CHECK (last_seq BETWEEN 1 AND 999999);

CREATE TABLE emp_no_rule (
    enter_cd    VARCHAR2(10 CHAR)  NOT NULL,
    pattern     VARCHAR2(40 CHAR)  NOT NULL,
    seq_digits  NUMBER(1)          NOT NULL,
    updated_by  VARCHAR2(50 CHAR)  NOT NULL,
    updated_at  TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_emp_no_rule PRIMARY KEY (enter_cd),
    CONSTRAINT fk_emp_no_rule_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_emp_no_rule_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_emp_no_rule_digits CHECK (seq_digits BETWEEN 1 AND 6),
    CONSTRAINT ck_emp_no_rule_seq CHECK (INSTR(pattern, CHR(123) || 'SEQ' || CHR(125)) > 0)
);
COMMENT ON TABLE emp_no_rule IS '법인별 사번 채번 형식(없으면 사업장-입사연도-순번 3자리)';
