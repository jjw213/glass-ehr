-- V126 (#412): 서비스 기본 로그인 배경(회사 코드 입력 전 첫 로그인 화면, 고객사 배경이 없을 때).
--
-- 서비스 운영자(ops_account)만 운영자 콘솔에서 정한다. 고객사·법인 키가 없는 서비스 단위 한 장(bg_kind = 'LOGIN').
-- 사진 처리는 회사 배경(V120 enter_background)과 같다: 서버가 검사·다시 인코딩한 JPEG 두 장(큰 것=PC, 작은 것=휴대폰),
-- EXIF 회전은 픽셀에 적용하고 메타데이터(위치 정보 포함)는 지웠다. sha256 은 큰 것의 내용 해시(조회 주소, 1년 캐시).
-- focus_pos·dim_pct 도 V120 과 같고, 어둡게 하기 최소값은 같은 운영 설정 glassehr.background-photo.min-dim-pct 로 검사한다.
-- uploaded_by 는 운영자 아이디. 변경은 ops_audit_log 에 남긴다(사진 본문은 남기지 않고 해시만).
-- 정규식에 중괄호를 쓰지 않는다(V006). 법정 수치 없음.

CREATE TABLE service_background (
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

    CONSTRAINT pk_service_background PRIMARY KEY (bg_kind),
    CONSTRAINT ck_service_background_kind CHECK (bg_kind IN ('LOGIN')),
    CONSTRAINT ck_service_background_focus CHECK (focus_pos IN ('top', 'center', 'bottom')),
    CONSTRAINT ck_service_background_dim CHECK (dim_pct BETWEEN 0 AND 90)
);
COMMENT ON TABLE service_background IS '서비스 기본 로그인 배경(#412). 운영자만 바꾸고 로그인 전 누구나 조회. 고객사 정보 없음';

ALTER TABLE ops_audit_log DROP CONSTRAINT ck_ops_audit_action;
ALTER TABLE ops_audit_log ADD CONSTRAINT ck_ops_audit_action CHECK (action_code IN
    ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW',
     'TENANT_DETAIL_VIEW', 'TENANT_STATUS_CHANGE', 'TENANT_MODULE_CHANGE',
     'RRN_KEY_VIEW', 'RRN_KEY_ROTATE', 'RRN_REENCRYPT', 'RRN_KEY_DESTROY',
     'TRIAL_LIST_VIEW', 'TRIAL_APPROVE', 'TRIAL_REJECT', 'TRIAL_EXPIRE', 'TRIAL_DEMO_CLEAR',
     'TENANT_TERMINATE', 'TENANT_TERMINATION_VIEW', 'TENANT_EXPORT_CREATE', 'TENANT_EXPORT_DOWNLOAD',
     'TENANT_DESTROY', 'SERVICE_BACKGROUND_SAVE', 'SERVICE_BACKGROUND_DELETE'));
