-- V092 (#285): 일별 근무 실적을 어떤 방식으로 만들었는지 집계 행에 남긴다.
--   record_mode  SCHEDULE 근무일정에서 만든 실적(간주) / PUNCH 출퇴근 기록에서 만든 실적(타각)
--                NULL = #285 이전에 계산한 행(출퇴근 기록 기준, PUNCH 와 같게 판정)
-- 그날 적용된 근태 실적 기준 정책(V089 attendance_record_policy_ver)의 record_mode 를 계산할 때 적는다.
-- 마감된 근태 월의 행은 다시 계산하지 않으므로 NULL 로 남는다(판정 결과는 이전과 같다).
ALTER TABLE attendance_daily_summary ADD (
    record_mode VARCHAR2(10 CHAR)
);

ALTER TABLE attendance_daily_summary ADD CONSTRAINT ck_daily_summary_record_mode
    CHECK (record_mode IS NULL OR record_mode IN ('SCHEDULE', 'PUNCH'));

COMMENT ON COLUMN attendance_daily_summary.record_mode IS '실적 방식(SCHEDULE 간주/PUNCH 타각, NULL=#285 이전 계산 행)';
