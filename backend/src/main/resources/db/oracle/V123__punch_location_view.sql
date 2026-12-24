-- V123 (#395): 타각 좌표 원문 열람 권한과 조회 기록.
--
-- 이 마이그레이션이 하는 일
--   1. 권한 PUNCH_LOCATION_VIEW(타각 좌표 열람). 기본 역할 원본(app_role_permission)과 기존 고객사 역할(tenant_role_permission)
--      어디에도 주지 않는다 — 고객사 관리자가 역할·권한 화면에서 필요한 역할에만 부여한다.
--   2. 개인정보 조회 기록(privacy_access_log)에 항목 PUNCH_LOCATION(타각 좌표)과 두 칸을 더한다.
--      reason           열람 사유(화면에서 2~200자 필수 입력). 기존 행·다른 항목은 NULL
--      target_punch_id  어느 타각(attendance_punch.punch_id)의 좌표인지. 기존 행·다른 항목은 NULL
--      좌표 값 자체는 기록에 남기지 않는다.
-- 법령 수치 없음.

INSERT INTO app_permission (perm_code, perm_name) VALUES ('PUNCH_LOCATION_VIEW', '타각 좌표 열람');

ALTER TABLE privacy_access_log ADD (
    reason          VARCHAR2(200 CHAR),
    target_punch_id NUMBER(15)
);
ALTER TABLE privacy_access_log DROP CONSTRAINT ck_privacy_log_item;
-- 한 줄로 둔다: AuthSchemaScriptTest 가 이 CHECK 값을 PrivacyAccessLog.Item 과 비교한다.
ALTER TABLE privacy_access_log ADD CONSTRAINT ck_privacy_log_item CHECK (item_code IN ('EMP_PERSONAL', 'EMP_LIST', 'RRN', 'PUNCH_LOCATION'));
