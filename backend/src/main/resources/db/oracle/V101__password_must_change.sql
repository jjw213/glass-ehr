-- V101 (#256): 관리자 비밀번호 초기화와 첫 로그인 변경 강제. 저장소 주인 결정 2026-12-07.
--
-- 이 마이그레이션이 하는 일
--   app_user.password_must_change_yn: 관리자가 정해 준 비밀번호(법인·체험 고객사 첫 관리자의 초기 비밀번호,
--     관리자 비밀번호 초기화)면 'Y'. 'Y' 계정은 로그인은 되지만 비밀번호를 바꾸기 전까지 다른 API 를 쓰지 못한다.
--     본인이 비밀번호를 바꾸면 'N'. 기존 계정은 'N'.
--   menu_perm_change_log.target_kind 에 PASSWORD_RESET 추가: 누가(주체) 누구(키 = 계정 아이디)의 비밀번호를
--     초기화했는지 남긴다. 임시 비밀번호·해시는 남기지 않는다.
-- 법령 수치 없음(회사 운영 설정).

ALTER TABLE app_user ADD (password_must_change_yn CHAR(1) DEFAULT 'N' NOT NULL);

ALTER TABLE app_user ADD CONSTRAINT ck_app_user_pw_must_change CHECK (password_must_change_yn IN ('Y', 'N'));

ALTER TABLE menu_perm_change_log DROP CONSTRAINT ck_menu_perm_change_kind;

ALTER TABLE menu_perm_change_log ADD CONSTRAINT ck_menu_perm_change_kind CHECK (target_kind IN ('MENU_GROUP', 'MENU_ITEM',
    'MENU_ORDER', 'ROLE_SCREEN', 'ROLE', 'ROLE_MEMBER', 'PASSWORD_RESET'));
