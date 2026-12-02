-- 고객사 API 키와 Open API(읽기) (#203). 설계: docs/saas-design.md 2장(2.3 고객사는 세션에서만·2.4 모듈 구독)
--
-- 이 마이그레이션이 하는 일
--   1. 전체 공통 권한 API_KEY_MANAGE(API 키 발급·폐기)를 더하고 기본 역할 원본(app_role_permission)과
--      기존 고객사의 GROUP_ADMIN(tenant_role_permission)에 연결한다(V063 규칙).
--   2. tenant_api_key: 그룹 관리자가 발급한 API 키. 키는 발급한 세션의 고객사·현재 법인에 묶인다(키 = 세션 대신).
--      원문은 발급 응답에서 한 번만 보여 주고 SHA-256 해시(key_hash, 16진수 64자)만 저장한다.
--      key_prefix 는 원문 앞부분(찾기·화면 표시용, 비밀 아님). scopes 는 범위 코드를 쉼표로 이은 값
--      (EMPLOYEE_READ, ORG_READ, ATTENDANCE_READ — ApiKeyScope 와 같아야 한다).
--      rate_limit_per_min: 키별 분당 호출 한도. 폐기는 revoked_at 을 채운다(행은 감사 기록 때문에 남긴다).
--   3. tenant_api_call_log: 키별 호출 감사 기록(성공·거부 모두. 거부 사유 코드는 result_code).
--      없는 키·형식이 틀린 키는 어느 고객사 것인지 몰라 남기지 않는다(서버 로그만).
-- 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 계산 없음.

INSERT INTO app_permission (perm_code, perm_name) VALUES ('API_KEY_MANAGE', 'API 키 관리');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('GROUP_ADMIN', 'API_KEY_MANAGE');
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT tenant_id, role_code, 'API_KEY_MANAGE' FROM tenant_role WHERE role_code = 'GROUP_ADMIN';

CREATE TABLE tenant_api_key (
    key_id             NUMBER(12) GENERATED ALWAYS AS IDENTITY,
    tenant_id          VARCHAR2(10 CHAR)  NOT NULL,
    enter_cd           VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_tenant_api_key_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    key_name          VARCHAR2(50 CHAR)  NOT NULL,
    key_prefix         VARCHAR2(16 CHAR)  NOT NULL,
    key_hash           VARCHAR2(64 CHAR)  NOT NULL,
    scopes             VARCHAR2(200 CHAR) NOT NULL,
    rate_limit_per_min NUMBER(5)          NOT NULL,
    expires_at         TIMESTAMP(6)       NOT NULL,
    created_by         VARCHAR2(50 CHAR)  NOT NULL,
    created_at         TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    revoked_by         VARCHAR2(50 CHAR),
    revoked_at         TIMESTAMP(6),
    last_used_at       TIMESTAMP(6),

    CONSTRAINT pk_tenant_api_key PRIMARY KEY (enter_cd, key_id),
    CONSTRAINT uq_tenant_api_key_id UNIQUE (key_id),
    CONSTRAINT uq_tenant_api_key_prefix UNIQUE (key_prefix),
    CONSTRAINT uq_tenant_api_key_hash UNIQUE (key_hash),
    CONSTRAINT fk_tenant_api_key_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT fk_tenant_api_key_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_tenant_api_key_name CHECK (LENGTH(TRIM(key_name)) > 0),
    CONSTRAINT ck_tenant_api_key_hash CHECK (REGEXP_LIKE(key_hash, '^[0-9a-f]+$', 'c') AND LENGTH(key_hash) = 64),
    CONSTRAINT ck_tenant_api_key_scopes CHECK (REGEXP_LIKE(scopes, '^[A-Z_]+(,[A-Z_]+)*$', 'c')),
    CONSTRAINT ck_tenant_api_key_limit CHECK (rate_limit_per_min BETWEEN 1 AND 600),
    CONSTRAINT ck_tenant_api_key_revoked CHECK ((revoked_at IS NULL AND revoked_by IS NULL)
        OR (revoked_at IS NOT NULL AND revoked_by IS NOT NULL))
);

CREATE INDEX ix_tenant_api_key_tenant ON tenant_api_key (tenant_id);

CREATE TABLE tenant_api_call_log (
    log_id       NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    key_id       NUMBER(12)         NOT NULL,
    tenant_id    VARCHAR2(10 CHAR)  NOT NULL,
    enter_cd     VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_tenant_api_call_log_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    http_method  VARCHAR2(10 CHAR)  NOT NULL,
    request_uri  VARCHAR2(300 CHAR) NOT NULL,
    status_code  NUMBER(3)          NOT NULL,
    result_code  VARCHAR2(20 CHAR)  NOT NULL,
    row_count    NUMBER(10),
    client_ip    VARCHAR2(45 CHAR),
    called_at    TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_api_call_log PRIMARY KEY (enter_cd, log_id),
    CONSTRAINT fk_tenant_api_call_log_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_tenant_api_call_log_key FOREIGN KEY (enter_cd, key_id) REFERENCES tenant_api_key (enter_cd, key_id),
    CONSTRAINT ck_tenant_api_call_log_result CHECK (result_code IN
        ('OK', 'REVOKED', 'EXPIRED', 'TENANT_UNAVAILABLE', 'SCOPE_DENIED', 'MODULE_OFF', 'RATE_LIMITED', 'BAD_REQUEST', 'ERROR'))
);

CREATE INDEX ix_tenant_api_call_log_key ON tenant_api_call_log (enter_cd, key_id, log_id);
CREATE INDEX ix_tenant_api_call_log_tenant ON tenant_api_call_log (tenant_id, called_at);
