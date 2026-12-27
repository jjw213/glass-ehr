-- #418 급여 계산 2: 4대보험 근로자 공제·사업주 부담 결과(docs/payroll-design.md 4.1의 6단계, 4.5).
--   pay_result_insurance: 사원·보험별 적용 기준 금액, 근로자 부담(보험료 + 원장 정산 금액), 사업주 부담.
--   보험료 계산은 PayCalcService·SocialInsuranceCalculator 가 legal_rate(seed/legal_rate_social_insurance.sql)를
--   귀속월 기준으로 읽어 한다. 그 달 기준값이 없거나 기준 금액이 없으면 행을 만들지 않고 경고(pay_result_warning)만 남긴다
--   (0 원으로 저장하지 않는다). 정산 금액(건강보험 연말·퇴직 정산 등)은 원장 시스템 항목 *_SETTLE 에서 더한다.
--   산재보험은 사업장 업종 요율이 필요해 아직 계산하지 않는다(CHECK 에는 둔다).
-- 법정 수치 없음.

CREATE TABLE pay_result_insurance (
    enter_cd        VARCHAR2(10 CHAR)   NOT NULL,
    run_id          NUMBER(15)          NOT NULL,
    emp_id          NUMBER(15)          NOT NULL,
    insurance       VARCHAR2(30 CHAR)   NOT NULL
        CONSTRAINT ck_pay_result_ins_kind CHECK (insurance IN ('NATIONAL_PENSION', 'HEALTH', 'LONG_TERM_CARE',
            'EMPLOYMENT', 'INDUSTRIAL_ACCIDENT')),
    base_applied    NUMBER(15)          NOT NULL,
    premium         NUMBER(15)          NOT NULL,
    settle_amount   NUMBER(15)          DEFAULT 0 NOT NULL,
    employee_amount NUMBER(15)          NOT NULL,
    employer_amount NUMBER(15)          NOT NULL,
    exempt_yn       CHAR(1 CHAR)        DEFAULT 'N' NOT NULL
        CONSTRAINT ck_pay_result_ins_exempt CHECK (exempt_yn IN ('Y', 'N')),
    basis_text      VARCHAR2(1000 CHAR) NOT NULL,

    CONSTRAINT pk_pay_result_insurance PRIMARY KEY (enter_cd, run_id, emp_id, insurance),
    CONSTRAINT ck_pay_result_ins_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_result_ins_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_result_ins_result FOREIGN KEY (enter_cd, run_id, emp_id)
        REFERENCES pay_result (enter_cd, run_id, emp_id) ON DELETE CASCADE,
    CONSTRAINT ck_pay_result_ins_amount CHECK (base_applied >= 0 AND premium >= 0 AND employer_amount >= 0),
    CONSTRAINT ck_pay_result_ins_sum CHECK (employee_amount = premium + settle_amount)
);
