-- V121 (#392): 화면 테마(강조색·유리 진하기·글자 크기)를 사용자별 화면 설정(V118 user_display_pref)에 더한다.
--
-- 각 열이 NULL 이면 회사 기본값(법인 설정 DESIGN_ACCENT·DESIGN_GLASS·DESIGN_FONT_SIZE)을 쓴다. '기본값으로'는 NULL 로 돌린다.
-- 테마만 저장한 사용자는 배경 장면·야간 모드를 정하지 않았으므로 scene·night_yn 도 NULL 을 허용한다(NULL = 회사 기본값).
-- accent 는 화면에서 고르는 정해 둔 색(#rrggbb 소문자)이다. 정규식에 중괄호를 쓰지 않는다(V006). 법정 수치 없음.

ALTER TABLE user_display_pref MODIFY (scene NULL, night_yn NULL);

ALTER TABLE user_display_pref ADD (
    accent          VARCHAR2(7 CHAR),
    glass           VARCHAR2(10 CHAR),
    font_size       VARCHAR2(10 CHAR),
    CONSTRAINT ck_user_display_pref_accent
        CHECK (REGEXP_LIKE(accent, '^#[0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]$', 'c')),
    CONSTRAINT ck_user_display_pref_glass CHECK (glass IN ('clear', 'normal', 'strong')),
    CONSTRAINT ck_user_display_pref_font CHECK (font_size IN ('normal', 'large'))
);
COMMENT ON TABLE user_display_pref IS '사용자별 화면 설정(배경 장면·야간 모드 #390, 강조색·유리·글자 크기 #392). NULL = 회사 기본값. 본인만 읽고 씀';
