-- V120 (#391): 배경 사진(회사 앱·로그인 배경, 개인 사진).
--
-- 사진은 서버가 검사·다시 인코딩한 JPEG 두 장(큰 것=PC, 작은 것=휴대폰)만 둔다. EXIF 회전은 픽셀에 적용했고
-- 메타데이터(위치 정보 포함)는 지웠다. sha256 은 큰 것의 내용 해시로 조회 주소에 넣어 캐시한다(바꾸면 새 주소).
-- focus_pos 는 초점 위치(top·center·bottom), dim_pct 는 사진 위 어두운 막(%). 막 최소값은 운영 설정
-- glassehr.background-photo.min-dim-pct 로 서버가 검사한다(흰 글자 대비 4.5:1, WCAG 2.1 1.4.3).
-- 개인 사진은 주체 법인 + 로그인 ID 이고 계정 삭제 시 함께 지운다(ON DELETE CASCADE). 비활성화·퇴직은 앱이 지운다.
-- user_display_pref.photo_yn = 'Y' 이면 내 사진을 쓰고, 사진이 없거나 못 불러오면 scene(고른 장면)으로 돌아간다.
-- 정규식에 중괄호를 쓰지 않는다(V006). 법정 수치 없음.

CREATE TABLE enter_background (
    enter_cd        VARCHAR2(10 CHAR)   NOT NULL,
    bg_kind         VARCHAR2(10 CHAR)   NOT NULL,
    large_jpeg      BLOB                NOT NULL,
    small_jpeg      BLOB                NOT NULL,
    sha256          CHAR(64)            NOT NULL,
    width_px        NUMBER(5)           NOT NULL,
    height_px       NUMBER(5)           NOT NULL,
    focus_pos       VARCHAR2(6 CHAR)    NOT NULL,
    dim_pct         NUMBER(3)           NOT NULL,
    uploaded_by     VARCHAR2(50 CHAR)   NOT NULL,
    uploaded_at     TIMESTAMP(6)        NOT NULL,

    CONSTRAINT pk_enter_background PRIMARY KEY (enter_cd, bg_kind),
    CONSTRAINT fk_enter_background_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_enter_background_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_enter_background_kind CHECK (bg_kind IN ('APP', 'LOGIN')),
    CONSTRAINT ck_enter_background_focus CHECK (focus_pos IN ('top', 'center', 'bottom')),
    CONSTRAINT ck_enter_background_dim CHECK (dim_pct BETWEEN 0 AND 90)
);
COMMENT ON TABLE enter_background IS '회사 배경 사진(앱·로그인, #391). 그 법인 사용자만 조회, 로그인 배경만 로그인 전 조회';

CREATE TABLE user_background (
    enter_cd        VARCHAR2(10 CHAR)   NOT NULL,
    login_id        VARCHAR2(50 CHAR)   NOT NULL,
    large_jpeg      BLOB                NOT NULL,
    small_jpeg      BLOB                NOT NULL,
    sha256          CHAR(64)            NOT NULL,
    width_px        NUMBER(5)           NOT NULL,
    height_px       NUMBER(5)           NOT NULL,
    focus_pos       VARCHAR2(6 CHAR)    NOT NULL,
    dim_pct         NUMBER(3)           NOT NULL,
    updated_at      TIMESTAMP(6)        NOT NULL,

    CONSTRAINT pk_user_background PRIMARY KEY (enter_cd, login_id),
    CONSTRAINT fk_user_background_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_user_background_user FOREIGN KEY (enter_cd, login_id)
        REFERENCES app_user (enter_cd, login_id) ON DELETE CASCADE,
    CONSTRAINT ck_user_background_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_user_background_focus CHECK (focus_pos IN ('top', 'center', 'bottom')),
    CONSTRAINT ck_user_background_dim CHECK (dim_pct BETWEEN 0 AND 90)
);
COMMENT ON TABLE user_background IS '개인 배경 사진(#391). 본인만 조회. 계정 삭제·비활성화·퇴직 시 지움';

ALTER TABLE user_display_pref ADD (photo_yn CHAR(1) DEFAULT 'N' NOT NULL);
ALTER TABLE user_display_pref ADD CONSTRAINT ck_user_display_pref_photo CHECK (photo_yn IN ('Y', 'N'));
