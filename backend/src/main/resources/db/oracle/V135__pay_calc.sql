-- V135 (#417): 급여 계산 1 — 지급 항목(docs/payroll-design.md 4.1의 1~5, 4.3, 4.5).
--
-- 이 마이그레이션이 하는 일
--   1. pay_item 에 계산 방식 칸을 더한다(항목 버전마다).
--      calc_method: WAGE(임금 이력 월 금액)·FIXED(사원 고정 수당)·INPUT(그 달 원장 금액, 기존 항목 기본값)·
--                   FORMULA(계산식, 공통 2장)·PREMIUM(원장 분 × 통상시급 × 가산, 근로기준법 제56조)
--      formula: FORMULA 일 때 식. premium_kind: PREMIUM 일 때 원장 분 항목(PayrollInputItem).
--      prorate_yn: 중도 입·퇴사·무급 휴직 일할 대상(설계 4.3). 공제 항목은 계산 방식을 쓰지 않는다(다음 이슈).
--   2. pay_result: 차수·사원별 지급 합계·과세·비과세·경고 수·계산 버전. 다시 계산하면 지우고 다시 넣는다(이슈 #417).
--   3. pay_result_item: 항목별 금액·수량·과세/비과세 금액·계산 근거 문구(식과 쓴 값)·쓴 원장 행 ID.
--   4. pay_result_warning: "이 항목 값의 출처가 없어요" 같은 계산 경고(0 으로 조용히 계산하지 않은 항목).
--   결과 행은 대상자 행(pay_run_target)에 매달아, 명단을 다시 불러오면(INPUT 단계) 이전 결과도 함께 지워진다.
-- 법인 설정 키(월 기준시간·일할 방식)는 enter_setting 의 코드 키(EnterSettingKey)라 이 파일에 행이 없다.
-- 법정 수치 없음(가산율·비과세 한도는 legal_rate).

ALTER TABLE pay_item ADD (
    calc_method  VARCHAR2(10 CHAR)   DEFAULT 'INPUT' NOT NULL
        CONSTRAINT ck_pay_item_calc CHECK (calc_method IN ('WAGE', 'FIXED', 'INPUT', 'FORMULA', 'PREMIUM')),
    formula      VARCHAR2(1000 CHAR),
    premium_kind VARCHAR2(30 CHAR)
        CONSTRAINT ck_pay_item_premium CHECK (premium_kind IN ('OVERTIME_MIN', 'NIGHT_MIN', 'HOLIDAY_MIN',
            'HOLIDAY_EXCESS_MIN', 'COMP_LEAVE_EXPIRED_MIN')),
    prorate_yn   CHAR(1 CHAR)        DEFAULT 'N' NOT NULL
        CONSTRAINT ck_pay_item_prorate CHECK (prorate_yn IN ('Y', 'N'))
);

ALTER TABLE pay_item ADD CONSTRAINT ck_pay_item_calc_args CHECK (
    (calc_method = 'FORMULA' AND formula IS NOT NULL AND premium_kind IS NULL)
    OR (calc_method = 'PREMIUM' AND premium_kind IS NOT NULL AND formula IS NULL)
    OR (calc_method NOT IN ('FORMULA', 'PREMIUM') AND formula IS NULL AND premium_kind IS NULL));

CREATE TABLE pay_result (
    enter_cd      VARCHAR2(10 CHAR) NOT NULL,
    run_id        NUMBER(15)        NOT NULL,
    emp_id        NUMBER(15)        NOT NULL,
    gross         NUMBER(15)        NOT NULL,
    taxable       NUMBER(15)        NOT NULL,
    nontax        NUMBER(15)        NOT NULL,
    warning_count NUMBER(5)         DEFAULT 0 NOT NULL,
    calc_version  NUMBER(15)        NOT NULL,
    calculated_by VARCHAR2(50 CHAR) NOT NULL,
    calculated_at TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_pay_result PRIMARY KEY (enter_cd, run_id, emp_id),
    CONSTRAINT ck_pay_result_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_result_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_result_target FOREIGN KEY (enter_cd, run_id, emp_id)
        REFERENCES pay_run_target (enter_cd, run_id, emp_id) ON DELETE CASCADE,
    CONSTRAINT ck_pay_result_sum CHECK (gross = taxable + nontax)
);

CREATE TABLE pay_result_item (
    enter_cd    VARCHAR2(10 CHAR)   NOT NULL,
    run_id      NUMBER(15)          NOT NULL,
    emp_id      NUMBER(15)          NOT NULL,
    item_code   VARCHAR2(50 CHAR)   NOT NULL,
    item_name   VARCHAR2(100 CHAR)  NOT NULL,
    sort_seq    NUMBER(5)           NOT NULL,
    amount      NUMBER(15)          NOT NULL,
    quantity    NUMBER(15),
    taxable     NUMBER(15)          NOT NULL,
    nontax      NUMBER(15)          NOT NULL,
    nontax_kind VARCHAR2(40 CHAR),
    basis_text  VARCHAR2(1000 CHAR) NOT NULL,
    input_ids   VARCHAR2(4000 CHAR),

    CONSTRAINT pk_pay_result_item PRIMARY KEY (enter_cd, run_id, emp_id, item_code),
    CONSTRAINT ck_pay_result_item_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_result_item_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_result_item_result FOREIGN KEY (enter_cd, run_id, emp_id)
        REFERENCES pay_result (enter_cd, run_id, emp_id) ON DELETE CASCADE,
    CONSTRAINT ck_pay_result_item_sum CHECK (amount = taxable + nontax)
);

-- 같은 한도 기간(월·연)에 이미 쓴 비과세 금액을 사원·종류로 합산한다(설계 4.1 5단계).
CREATE INDEX ix_pay_result_item_nontax ON pay_result_item (enter_cd, emp_id, nontax_kind);

CREATE TABLE pay_result_warning (
    enter_cd  VARCHAR2(10 CHAR)  NOT NULL,
    run_id    NUMBER(15)         NOT NULL,
    emp_id    NUMBER(15)         NOT NULL,
    seq       NUMBER(5)          NOT NULL,
    item_code VARCHAR2(50 CHAR),
    warn_code VARCHAR2(40 CHAR)  NOT NULL,
    message   VARCHAR2(500 CHAR) NOT NULL,

    CONSTRAINT pk_pay_result_warning PRIMARY KEY (enter_cd, run_id, emp_id, seq),
    CONSTRAINT ck_pay_result_warning_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_result_warning_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_result_warning_result FOREIGN KEY (enter_cd, run_id, emp_id)
        REFERENCES pay_result (enter_cd, run_id, emp_id) ON DELETE CASCADE
);
