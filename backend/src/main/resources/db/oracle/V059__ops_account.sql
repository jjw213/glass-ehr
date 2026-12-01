-- 운영자(서비스 제공자) 계정과 운영자 작업 감사 기록 (#176). 설계: docs/saas-design.md 2장
--
-- 이 마이그레이션이 하는 일
--   1. ops_account: 고객사·법인 사용자(app_user)와 별도인 운영자 계정. 고객사·법인 어디에도 속하지 않는다(enter_cd 없음).
--      로그인은 비밀번호(BCrypt) + TOTP(RFC 6238, 30초·6자리) 2단계가 모두 맞아야 한다.
--      계정은 서버 명령(OpsAdminCommand, 운영 키트 `./glass ops-admin 아이디`)으로만 만든다. 화면·API 로 만들지 않는다.
--   2. ops_audit_log: 운영자 작업 감사 기록(누가·언제·어느 고객사·무엇을). 로그인 실패도 남긴다(없는 아이디 포함이라 FK 없음).
--
-- totp_secret 은 Base32 문자열(160비트 = 32자). 화면·로그에 내보내지 않고, 계정을 만들 때 서버 명령 출력으로 한 번만 보여 준다.
-- last_totp_step: 마지막으로 받은 TOTP 시간 단계. 같은 코드를 다시 쓰지 못하게 한다(재사용 방지).
-- 법령 수치 계산 없음.

CREATE TABLE ops_account (
    login_id            VARCHAR2(50 CHAR)   NOT NULL,
    password_hash       VARCHAR2(100 CHAR)  NOT NULL,
    totp_secret         VARCHAR2(64 CHAR)   NOT NULL,
    last_totp_step      NUMBER(19),
    active_yn           CHAR(1 CHAR)        DEFAULT 'Y' NOT NULL,
    failed_login_count  NUMBER(3)           DEFAULT 0 NOT NULL,
    locked_until        TIMESTAMP(6),
    last_login_at       TIMESTAMP(6),
    created_at          TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_ops_account PRIMARY KEY (login_id),
    CONSTRAINT ck_ops_account_login_id CHECK (REGEXP_LIKE(login_id, '^[a-z0-9][a-z0-9._-]{2,49}$')),
    CONSTRAINT ck_ops_account_hash CHECK (REGEXP_LIKE(password_hash, '^\$2[aby]\$')),
    CONSTRAINT ck_ops_account_secret CHECK (REGEXP_LIKE(totp_secret, '^[A-Z2-7]{32,64}$')),
    CONSTRAINT ck_ops_account_active CHECK (active_yn IN ('Y', 'N')),
    CONSTRAINT ck_ops_account_failed CHECK (failed_login_count >= 0)
);

CREATE TABLE ops_audit_log (
    log_id        NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    ops_login_id  VARCHAR2(50 CHAR)   NOT NULL,
    tenant_id     VARCHAR2(10 CHAR),
    action_code   VARCHAR2(30 CHAR)   NOT NULL,
    detail        VARCHAR2(200 CHAR),
    client_ip     VARCHAR2(45 CHAR),
    occurred_at   TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_ops_audit_log PRIMARY KEY (log_id),
    CONSTRAINT ck_ops_audit_action CHECK (action_code IN
        ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW'))
);

CREATE INDEX ix_ops_audit_log_time ON ops_audit_log (occurred_at);
