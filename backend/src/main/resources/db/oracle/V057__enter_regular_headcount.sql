-- V057 (#171): 상시근로자 수 서버 전역 기본값(application.yml glassehr.workplace.regular-headcount, 기본 30) 제거.
-- 지금까지 기본 환경의 법인 값이 없던 날짜는 전역 기본값 30명으로 판정됐다. 판정이 바뀌지 않도록 모든 기존 법인에
-- 적용시작일 1900-01-01, 30명 행을 넣는다(그 뒤 날짜에 등록된 법인 값은 그대로 우선한다).
-- WORKPLACE_REGULAR_HEADCOUNT를 30이 아닌 값으로 운영한 배포는 이 파일보다 먼저 README의 V057 사전 보존
-- 절차를 실행한다. 그 절차가 넣은 행은 아래 NOT EXISTS 조건으로 보존된다.
-- 법정 수치가 아니라 회사 설정 값이다. 실제 규모가 다르면 회사 설정 화면에서 고친다(변경 이력 남음).
-- 이 뒤로 값이 없는 날짜의 규모별 판정은 409 로 막는다(EnterSettingMissingException). 새 법인은 만들 때 입력해야 한다.

INSERT INTO enter_setting (enter_cd, setting_key, effective_from, setting_value, updated_by)
SELECT c.enter_cd, 'WORKPLACE_REGULAR_HEADCOUNT', DATE '1900-01-01', 30, 'V057'
  FROM enter_company c
 WHERE NOT EXISTS (SELECT 1 FROM enter_setting s
                    WHERE s.enter_cd = c.enter_cd
                      AND s.setting_key = 'WORKPLACE_REGULAR_HEADCOUNT'
                      AND s.effective_from = DATE '1900-01-01');

-- 변경 이력(old_value NULL = 새로 등록).
INSERT INTO enter_setting_hist (enter_cd, setting_key, effective_from, old_value, new_value, changed_by)
SELECT s.enter_cd, s.setting_key, s.effective_from, NULL, s.setting_value, 'V057'
  FROM enter_setting s
 WHERE s.setting_key = 'WORKPLACE_REGULAR_HEADCOUNT'
   AND s.effective_from = DATE '1900-01-01'
   AND s.updated_by = 'V057';
