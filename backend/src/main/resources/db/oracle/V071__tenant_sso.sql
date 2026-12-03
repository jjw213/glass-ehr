-- 고객사 SSO(OIDC) 로그인 (#205). 설계: docs/saas-design.md 2장(2.3 고객사 식별·세션에만 둠)
--
-- 이 마이그레이션이 하는 일
--   1. employee.work_email: 회사 이메일(선택). SSO 이메일 매핑과 다른 알림에 쓴다(#205 저장소 주인 결정 2026-12-03).
--      소문자로만 저장한다. 고객사 안에서 유일해야 하지만 employee 에는 고객사 열이 없어(법인이 고객사를 정한다, 2.1)
--      DB 는 법인 안 유일만 지키고(NULL 은 여러 개 허용하는 함수 기반 유일 인덱스) 고객사 안 유일은 앱이 저장 때 검사한다.
--      동시에 다른 법인에 같은 주소가 들어가 둘이 되면 SSO 는 "연결된 사원 없음"으로 거부한다(엉뚱한 사원으로 로그인하지 않게).
--   2. tenant_sso_config: 고객사당 OIDC 설정 하나. client_secret 은 서버 마스터 키(RRN_ENC_KEYS)로 AES-GCM 암호화한
--      값(IV ‖ 암호문 ‖ 태그, AAD = 'sso-client-secret:' ‖ tenant_id)과 그 마스터 키 버전만 둔다. 응답으로 내주지 않는다.
--      match_by: EMAIL(ID 토큰 email = employee.work_email) 또는 EMP_NO(ID 토큰의 emp_no_claim 클레임 = employee.emp_no).
--      allowed_domains: EMAIL 매핑에서 받는 이메일 도메인(소문자, 쉼표로 이음). EMAIL 이면 필수.
--      enforced_yn = Y 면 비밀번호 로그인을 끈다. 단 비상용 계정(break_glass_*, 그 고객사 GROUP_ADMIN) 하나는 비밀번호로 들어온다.
--   3. login_access_log: 로그인 방식(auth_method PASSWORD·SSO)과 실패 사유 SSO_REQUIRED(SSO 강제 중 비밀번호 로그인),
--      SSO_NO_MATCH(ID 토큰은 맞지만 연결된 사원·계정 없음).
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest). 정규식에 중괄호를 쓰지 않는다(V006).

ALTER TABLE employee ADD (work_email VARCHAR2(254 CHAR));
ALTER TABLE employee ADD CONSTRAINT ck_employee_work_email CHECK (work_email IS NULL
    OR (work_email = LOWER(work_email) AND REGEXP_LIKE(work_email, '^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$')));
CREATE UNIQUE INDEX ux_employee_work_email ON employee (
    CASE WHEN work_email IS NOT NULL THEN enter_cd END,
    work_email);

CREATE TABLE tenant_sso_config (
    tenant_id            VARCHAR2(10 CHAR)  NOT NULL,
    issuer               VARCHAR2(300 CHAR) NOT NULL,
    client_id            VARCHAR2(200 CHAR) NOT NULL,
    client_secret_enc    RAW(600)           NOT NULL,
    secret_key_version   NUMBER(3)          NOT NULL,
    match_by             VARCHAR2(10 CHAR)  NOT NULL,
    emp_no_claim         VARCHAR2(50 CHAR),
    allowed_domains      VARCHAR2(500 CHAR),
    enabled_yn           VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    enforced_yn          VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    break_glass_enter_cd VARCHAR2(10 CHAR),
    break_glass_login_id VARCHAR2(50 CHAR),
    updated_by           VARCHAR2(50 CHAR)  NOT NULL,
    updated_at           TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_sso_config PRIMARY KEY (tenant_id),
    CONSTRAINT fk_tenant_sso_config_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    -- 비상용 계정은 FK 를 걸지 않는다: 고객사 단위(전체 공통) 테이블이 법인별 app_user 를 참조하면 법인 경계가 깨진다
    -- (TenantSchemaScriptTest). 저장할 때 SsoService 가 이 고객사의 사용 중인 GROUP_ADMIN 인지 검사한다.
    CONSTRAINT ck_tenant_sso_issuer CHECK (issuer LIKE 'http%://%'),
    CONSTRAINT ck_tenant_sso_match CHECK (match_by IN ('EMAIL', 'EMP_NO')),
    CONSTRAINT ck_tenant_sso_match_cfg CHECK ((match_by = 'EMAIL' AND allowed_domains IS NOT NULL)
        OR (match_by = 'EMP_NO' AND emp_no_claim IS NOT NULL)),
    CONSTRAINT ck_tenant_sso_domains CHECK (allowed_domains IS NULL OR (allowed_domains = LOWER(allowed_domains)
        AND REGEXP_LIKE(allowed_domains, '^[a-z0-9.-]+(,[a-z0-9.-]+)*$', 'c'))),
    CONSTRAINT ck_tenant_sso_enabled CHECK (enabled_yn IN ('Y', 'N')),
    CONSTRAINT ck_tenant_sso_enforced CHECK (enforced_yn IN ('Y', 'N') AND (enforced_yn = 'N'
        OR (enabled_yn = 'Y' AND break_glass_enter_cd IS NOT NULL AND break_glass_login_id IS NOT NULL))),
    CONSTRAINT ck_tenant_sso_bg CHECK ((break_glass_enter_cd IS NULL AND break_glass_login_id IS NULL)
        OR (break_glass_enter_cd IS NOT NULL AND break_glass_login_id IS NOT NULL))
);

ALTER TABLE login_access_log ADD (auth_method VARCHAR2(10 CHAR) DEFAULT 'PASSWORD' NOT NULL);
ALTER TABLE login_access_log ADD CONSTRAINT ck_login_log_method CHECK (auth_method IN ('PASSWORD', 'SSO'));
ALTER TABLE login_access_log DROP CONSTRAINT ck_login_log_reason;
ALTER TABLE login_access_log ADD CONSTRAINT ck_login_log_reason CHECK (
    (event_code = 'LOGIN_FAILURE'
        AND fail_reason IN ('UNKNOWN_USER', 'BAD_PASSWORD', 'LOCKED', 'INACTIVE', 'NO_PASSWORD', 'TENANT_UNAVAILABLE',
            'SSO_REQUIRED', 'SSO_NO_MATCH'))
    OR (event_code <> 'LOGIN_FAILURE' AND fail_reason IS NULL));
