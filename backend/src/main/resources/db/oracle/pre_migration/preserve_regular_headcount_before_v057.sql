-- V057 적용 전에만 실행하는 일회성 보존 절차(#171). 마이그레이션 파일이 아니다.
-- 사용법(SQL*Plus/SQLcl):
--   @backend/src/main/resources/db/oracle/pre_migration/preserve_regular_headcount_before_v057.sql 300
-- 인수는 기존 배포의 WORKPLACE_REGULAR_HEADCOUNT 값과 같아야 한다. V057을 이미 적용했다면 실행하지 않는다.

WHENEVER SQLERROR EXIT SQL.SQLCODE ROLLBACK
DEFINE LEGACY_REGULAR_HEADCOUNT = &1

INSERT INTO enter_setting (enter_cd, setting_key, effective_from, setting_value, updated_by)
SELECT c.enter_cd, 'WORKPLACE_REGULAR_HEADCOUNT', DATE '1900-01-01', &LEGACY_REGULAR_HEADCOUNT,
       'V057-PRESERVE'
  FROM enter_company c
 WHERE NOT EXISTS (SELECT 1 FROM enter_setting s
                    WHERE s.enter_cd = c.enter_cd
                      AND s.setting_key = 'WORKPLACE_REGULAR_HEADCOUNT'
                      AND s.effective_from = DATE '1900-01-01');

INSERT INTO enter_setting_hist (enter_cd, setting_key, effective_from, old_value, new_value, changed_by)
SELECT s.enter_cd, s.setting_key, s.effective_from, NULL, s.setting_value, 'V057-PRESERVE'
  FROM enter_setting s
 WHERE s.setting_key = 'WORKPLACE_REGULAR_HEADCOUNT'
   AND s.effective_from = DATE '1900-01-01'
   AND s.updated_by = 'V057-PRESERVE'
   AND NOT EXISTS (SELECT 1 FROM enter_setting_hist h
                    WHERE h.enter_cd = s.enter_cd
                      AND h.setting_key = s.setting_key
                      AND h.effective_from = s.effective_from
                      AND h.changed_by = 'V057-PRESERVE');

COMMIT;
