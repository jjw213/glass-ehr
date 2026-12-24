-- V118 (#390): 사용자별 화면 설정(배경 장면·야간 모드).
--
-- 사용자 = 주체 법인(로그인한 법인) + 로그인 ID(app_user PK). 법인을 전환해도 내 설정은 따라간다.
-- 회사 기본값과 '개인 변경 허용'은 법인 설정(enter_setting, DESIGN_* 키)에 두고 변경 기록도 거기 남는다.
-- 회사가 고정해도 이 행은 지우지 않는다(적용만 하지 않음). 행이 없으면 회사 기본값 → 제품 기본값(노을).
-- 뒤 이슈에서 배경 사진·강조색 등은 열을 더해(NULL 허용) 늘린다. 정규식에 중괄호를 쓰지 않는다(V006). 법정 수치 없음.

CREATE TABLE user_display_pref (
    enter_cd        VARCHAR2(10 CHAR)   NOT NULL,
    login_id        VARCHAR2(50 CHAR)   NOT NULL,
    scene           VARCHAR2(10 CHAR)   NOT NULL,
    night_yn        CHAR(1)             NOT NULL,
    updated_at      TIMESTAMP(6)        NOT NULL,

    CONSTRAINT pk_user_display_pref PRIMARY KEY (enter_cd, login_id),
    CONSTRAINT fk_user_display_pref_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_user_display_pref_user FOREIGN KEY (enter_cd, login_id)
        REFERENCES app_user (enter_cd, login_id) ON DELETE CASCADE,
    CONSTRAINT ck_user_display_pref_enter
        CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_user_display_pref_scene CHECK (scene IN ('sunset', 'dawn', 'night')),
    CONSTRAINT ck_user_display_pref_night CHECK (night_yn IN ('Y', 'N'))
);
COMMENT ON TABLE user_display_pref IS '사용자별 화면 설정(배경 장면·야간 모드, #390). 본인만 읽고 씀';
