-- V183 (2027-01-03 저장소 주인 요청): 급·상여 전표에 회사 부담분(4대보험 회사분 등)을 넣을지 법인이 고른다. 회사 회계 정책이며 법정 수치 없음.
--
-- 이 마이그레이션이 하는 일
--   pay_journal_setting.employer_mode: INCLUDE(급여 전표에 회사 부담분 비용·미지급을 함께 잡음, 기존 동작이라 기본값) /
--   EXCLUDE(회사 부담분은 공단 고지·납부 때 따로 처리하므로 급여 전표에서 빼고, 회사 부담 항목 전표 기준도 요구하지 않음).
--   기존 행은 기본값 INCLUDE 로 채워져 지금까지와 같게 동작한다.
-- 정규식에 중괄호를 쓰지 않는다(V006 참고).

ALTER TABLE pay_journal_setting ADD (employer_mode VARCHAR2(10 CHAR) DEFAULT 'INCLUDE' NOT NULL);
ALTER TABLE pay_journal_setting ADD CONSTRAINT ck_pay_journal_setting_employer CHECK (employer_mode IN ('INCLUDE', 'EXCLUDE'));
