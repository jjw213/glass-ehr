-- V142: 연차 자동 계산 시작일(도입일)과 도입 시점 잔여 연차 (2026-12-26)
-- 문제: 연차 원장 반영(#33)이 입사일부터 일별 근태 집계로 출근율을 보는데, Glass HR 도입 전 기간은 집계가 없어
--       도입 전에 입사한 사원 전원이 '일별 근로시간 집계가 없는 날이 있어요'로 실패했다.
-- 1. annual_leave_cutover: 법인별 연차 자동 계산 시작일. 없으면 고객사 근태 모듈 사용 시작일을 쓴다(코드).
--    시작일 전 발생분은 자동으로 만들지 않고, 시작일을 걸친 출근율 판단 기간은 시작일 전 평일을 출근으로 본다.
-- 2. 원장 발생 종류 OPENING: 시작일 전 몫(도입 시점 잔여 연차)을 담당자가 넣는다. 발생일 = 시작일 전날.
-- 법령 수치 없음. 서비스: AnnualLeaveCutoverService / AnnualLeaveLedgerService

CREATE TABLE annual_leave_cutover (
    enter_cd      VARCHAR2(10 CHAR)  NOT NULL,
    cutover_date  DATE               NOT NULL,
    updated_by    VARCHAR2(50 CHAR)  NOT NULL,
    updated_at    TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_al_cutover PRIMARY KEY (enter_cd),
    CONSTRAINT fk_al_cutover_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_al_cutover_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_al_cutover_date CHECK (cutover_date = TRUNC(cutover_date))
);
COMMENT ON TABLE annual_leave_cutover IS '연차 자동 계산 시작일(도입일): 그 전 몫은 도입 시점 잔여 연차(OPENING)로 넣는다';

ALTER TABLE annual_leave_ledger DROP CONSTRAINT ck_al_ledger_kind;
ALTER TABLE annual_leave_ledger ADD CONSTRAINT ck_al_ledger_kind CHECK (
    (entry_type = 'SETTLEMENT' AND accrual_kind IS NULL)
    OR (entry_type <> 'SETTLEMENT'
        AND accrual_kind IN ('MONTHLY_FIRST_YEAR', 'ANNUAL', 'MONTHLY_LOW_ATTENDANCE', 'PRORATED', 'OPENING')));
