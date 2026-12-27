-- 4대보험 예수금 관리(2026-12-27 저장소 주인 요청): 귀속월·보험별 공단 고지 총액(근로자 + 사업주 합계).
--   급여대장(확정 이후 급여 차수의 pay_result_insurance)의 근로자 공제 + 회사 부담 합계에서 이 고지 총액을 빼 차액을 보고,
--   달마다 쌓아 예수금 잔액을 본다. 코스트센터별 공제·부담은 사원의 귀속월 말일 소속 부서의 코스트센터로 나눠 보인다(저장 안 함).
-- 법정 수치 없음.

CREATE TABLE pay_insurance_remit (
    enter_cd        VARCHAR2(10 CHAR)   NOT NULL,
    pay_month       CHAR(6 CHAR)        NOT NULL,
    insurance       VARCHAR2(30 CHAR)   NOT NULL
        CONSTRAINT ck_pay_ins_remit_kind CHECK (insurance IN ('NATIONAL_PENSION', 'HEALTH', 'LONG_TERM_CARE',
            'EMPLOYMENT', 'INDUSTRIAL_ACCIDENT')),
    notice_total    NUMBER(15)          NOT NULL,
    memo            VARCHAR2(200 CHAR),
    created_by      VARCHAR2(50 CHAR)   NOT NULL,
    created_at      TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    updated_by      VARCHAR2(50 CHAR),
    updated_at      TIMESTAMP(6),

    CONSTRAINT pk_pay_insurance_remit PRIMARY KEY (enter_cd, pay_month, insurance),
    CONSTRAINT ck_pay_ins_remit_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_ins_remit_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_pay_ins_remit_month CHECK (REGEXP_LIKE(pay_month, '^[0-9][0-9][0-9][0-9][0-9][0-9]$')
        AND TO_NUMBER(SUBSTR(pay_month, 5, 2)) BETWEEN 1 AND 12),
    CONSTRAINT ck_pay_ins_remit_total CHECK (notice_total >= 0)
);
