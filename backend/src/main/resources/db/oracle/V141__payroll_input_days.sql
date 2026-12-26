-- V141 (#426): 연차 미사용 수당 — 급여 입력 원장에 분수 일수, 급여항목 계산 방식에 연차 미사용 일수.
--
-- 이 마이그레이션이 하는 일
--   1. payroll_input.quantity_den: 수량 분모(기본 1). 수량 = quantity / quantity_den.
--      연차 원장 일수는 분수(회계연도 비례분·반일 사용, annual_leave_ledger.days_num/days_den)라 정수 수량으로는 정확히
--      넘길 수 없다(2026-12-25 저장소 주인 답변). 기존 행·분·건 수량은 모두 분모 1.
--   2. pay_item.premium_kind 에 ANNUAL_LEAVE_UNUSED_DAY 를 더한다: 원장 일수 × 1일 임금(통상임금 또는 평균임금,
--      법인 설정 PAY_ANNUAL_LEAVE_DAILY_WAGE — enter_setting 코드 키라 이 파일에 행이 없다).
-- 법정 수치 없음. 정규식에 중괄호를 쓰지 않는다(V006 참고).

ALTER TABLE payroll_input ADD (
    quantity_den NUMBER(9) DEFAULT 1 NOT NULL
        CONSTRAINT ck_payroll_input_den CHECK (quantity_den >= 1)
);

ALTER TABLE payroll_input ADD CONSTRAINT ck_payroll_input_den_qty CHECK (quantity IS NOT NULL OR quantity_den = 1);

ALTER TABLE pay_item DROP CONSTRAINT ck_pay_item_premium;

ALTER TABLE pay_item ADD CONSTRAINT ck_pay_item_premium CHECK (premium_kind IN ('OVERTIME_MIN', 'NIGHT_MIN',
    'HOLIDAY_MIN', 'HOLIDAY_EXCESS_MIN', 'COMP_LEAVE_EXPIRED_MIN', 'ANNUAL_LEAVE_UNUSED_DAY'));
