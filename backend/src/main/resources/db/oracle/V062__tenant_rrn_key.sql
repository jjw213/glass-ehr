-- V062: 고객사별 주민등록번호 암호화 키(봉투 암호화) (#179, docs/saas-design.md 1장 T4, docs/rrn-design.md 7장)
--
-- 개인정보 보호법 제29조(안전조치의무)·제24조의2 제2항: 주민등록번호는 암호화해 저장한다.
-- 키 하나가 모든 고객사 데이터를 열지 않도록 고객사마다 데이터 키(DEK)와 검색용 HMAC 키를 따로 둔다.
--   1. tenant_key: 고객사 키 버전마다 한 행. DEK·HMAC 키는 서버 마스터 키(RRN_ENC_KEYS)로 감싼(AES-256-GCM) 값만 둔다.
--      평문 키 컬럼은 없다. master_version = 감쌀 때 쓴 마스터 키 버전(마스터 키 교체 시 다시 감싸기만 한다).
--      status: ACTIVE(새로 암호화할 때 쓰는 키, 고객사당 하나) / RETIRED(교체 뒤 재암호화가 끝날 때까지 읽기용) /
--      DESTROYED(감싼 키를 지움 = 그 키로 암호화한 주민등록번호는 다시 풀 수 없음, 암호학적 파기).
--   2. emp_rrn.key_scope: SERVER = 이 이슈 전 방식(서버 마스터 키로 직접 암호화, key_version = 마스터 키 버전),
--      TENANT = 고객사 DEK 로 암호화(key_version = tenant_key.key_version). 기존 행은 SERVER 로 두고,
--      서비스 기동 시 배치가 애플리케이션에서 복호화·재암호화해 TENANT 로 옮긴다(SQL 로 복호화하지 않는다).
--      옮기지 못한 행은 SERVER 로 남아 이전 키로 계속 읽힌다.
--   3. ops_audit_log 작업 종류에 키 조회·교체·재암호화·파기를 더한다(V061 종류는 그대로 둔다).
-- tenant_key 는 고객사 단위 테이블이라 enter_cd 가 없다(docs/saas-design.md 2.1, tenant_module 과 같음).

CREATE TABLE tenant_key (
    tenant_id       VARCHAR2(10 CHAR)  NOT NULL,
    key_version     NUMBER(6)          NOT NULL,
    wrapped_dek     RAW(100),
    wrapped_hmac    RAW(100),
    master_version  NUMBER(6),
    status          VARCHAR2(10 CHAR)  DEFAULT 'ACTIVE' NOT NULL,
    created_at      TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    retired_at      TIMESTAMP(6),
    destroyed_at    TIMESTAMP(6),

    CONSTRAINT pk_tenant_key PRIMARY KEY (tenant_id, key_version),
    CONSTRAINT fk_tenant_key_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_tenant_key_version CHECK (key_version >= 1),
    CONSTRAINT ck_tenant_key_status CHECK (status IN ('ACTIVE', 'RETIRED', 'DESTROYED')),
    -- 파기한 키는 감싼 값도 없다. 파기 전 키는 감싼 값과 마스터 키 버전이 모두 있다.
    CONSTRAINT ck_tenant_key_material CHECK (
        (status = 'DESTROYED' AND wrapped_dek IS NULL AND wrapped_hmac IS NULL AND destroyed_at IS NOT NULL)
        OR (status <> 'DESTROYED' AND wrapped_dek IS NOT NULL AND wrapped_hmac IS NOT NULL
            AND master_version >= 1 AND destroyed_at IS NULL))
);

-- 고객사당 ACTIVE 키는 하나
CREATE UNIQUE INDEX ux_tenant_key_active ON tenant_key (CASE WHEN status = 'ACTIVE' THEN tenant_id END);

ALTER TABLE emp_rrn ADD (key_scope VARCHAR2(10 CHAR) DEFAULT 'SERVER' NOT NULL
    CONSTRAINT ck_emp_rrn_key_scope CHECK (key_scope IN ('SERVER', 'TENANT')));

ALTER TABLE ops_audit_log DROP CONSTRAINT ck_ops_audit_action;
ALTER TABLE ops_audit_log ADD CONSTRAINT ck_ops_audit_action CHECK (action_code IN
    ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW',
     'TENANT_DETAIL_VIEW', 'TENANT_STATUS_CHANGE', 'TENANT_MODULE_CHANGE',
     'RRN_KEY_VIEW', 'RRN_KEY_ROTATE', 'RRN_REENCRYPT', 'RRN_KEY_DESTROY'));
