-- V127 (#414): 모듈 구독 정책(운영자 콘솔). 이 이슈는 저장·조회·화면만 만들고 실제 동작은 후속 이슈가 이 값을 읽는다.
--
-- 정책 3개(policy_key)
--   EXPORT_WITHOUT_PAYROLL   급여 미구독 고객사의 '급여 연계 자료 내보내기' 허용(Y/N). module_id 는 'payroll' 만.
--   READONLY_DAYS            모듈 해지 후 읽기 전용 기간(일, 0 이상 정수). 선택 모듈마다.
--   SENSITIVE_AFTER_READONLY 읽기 전용 기간이 끝난 뒤 민감정보(지급 계좌 등) 유지(KEEP)/삭제(DELETE). 선택 모듈마다.
-- module_id 는 끌 수 있는 선택 모듈(tenant_module.module_id 중 필수 아닌 것, V054 ck_tenant_module_required 의 나머지)이다.
--
-- module_policy_default = 전체 기본값(서비스 단위, 고객사 정보 없음). tenant_module_policy = 고객사별 덮어쓰기(고객사 단위).
--   고객사 행이 없으면 기본값, 기본값 행도 없으면 초기값(내보내기 N, 읽기 전용 0일, 민감정보 KEEP — 지금 동작과 같음,
--   com.glassehr.tenant.ModulePolicies.INITIAL). 그래서 이 마이그레이션은 행을 넣지 않는다(운영자가 바꾸기 전엔 그대로).
-- 값 검사는 애플리케이션(ModulePolicies)이 먼저 하고 CHECK 로 한 번 더 막는다. 정규식에 중괄호를 쓰지 않는다(V006).
-- 변경은 ops_audit_log(MODULE_POLICY_CHANGE)에 전·후 값을 남긴다. 법정 수치 없음(서비스 운영 정책).

CREATE TABLE module_policy_default (
    module_id       VARCHAR2(20 CHAR)   NOT NULL,
    policy_key      VARCHAR2(30 CHAR)   NOT NULL,
    policy_value    VARCHAR2(10 CHAR)   NOT NULL,
    updated_by      VARCHAR2(50 CHAR)   NOT NULL,
    updated_at      TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_module_policy_default PRIMARY KEY (module_id, policy_key),
    CONSTRAINT ck_module_policy_default_mod CHECK (module_id IN ('attendance', 'payroll', 'approval', 'messages')),
    CONSTRAINT ck_module_policy_default_val CHECK (
        (policy_key = 'EXPORT_WITHOUT_PAYROLL' AND module_id = 'payroll' AND policy_value IN ('Y', 'N'))
        OR (policy_key = 'READONLY_DAYS' AND REGEXP_LIKE(policy_value, '^[0-9]+$'))
        OR (policy_key = 'SENSITIVE_AFTER_READONLY' AND policy_value IN ('KEEP', 'DELETE')))
);
COMMENT ON TABLE module_policy_default IS '모듈 구독 정책 전체 기본값(#414). 운영자만 바꾼다. 고객사 정보 없음';

CREATE TABLE tenant_module_policy (
    tenant_id       VARCHAR2(10 CHAR)   NOT NULL,
    module_id       VARCHAR2(20 CHAR)   NOT NULL,
    policy_key      VARCHAR2(30 CHAR)   NOT NULL,
    policy_value    VARCHAR2(10 CHAR)   NOT NULL,
    updated_by      VARCHAR2(50 CHAR)   NOT NULL,
    updated_at      TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_module_policy PRIMARY KEY (tenant_id, module_id, policy_key),
    CONSTRAINT fk_tenant_module_policy_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_tenant_module_policy_mod CHECK (module_id IN ('attendance', 'payroll', 'approval', 'messages')),
    CONSTRAINT ck_tenant_module_policy_val CHECK (
        (policy_key = 'EXPORT_WITHOUT_PAYROLL' AND module_id = 'payroll' AND policy_value IN ('Y', 'N'))
        OR (policy_key = 'READONLY_DAYS' AND REGEXP_LIKE(policy_value, '^[0-9]+$'))
        OR (policy_key = 'SENSITIVE_AFTER_READONLY' AND policy_value IN ('KEEP', 'DELETE')))
);
COMMENT ON TABLE tenant_module_policy IS '모듈 구독 정책 고객사별 덮어쓰기(#414). 행이 없으면 전체 기본값';

ALTER TABLE ops_audit_log DROP CONSTRAINT ck_ops_audit_action;
ALTER TABLE ops_audit_log ADD CONSTRAINT ck_ops_audit_action CHECK (action_code IN
    ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW',
     'TENANT_DETAIL_VIEW', 'TENANT_STATUS_CHANGE', 'TENANT_MODULE_CHANGE',
     'RRN_KEY_VIEW', 'RRN_KEY_ROTATE', 'RRN_REENCRYPT', 'RRN_KEY_DESTROY',
     'TRIAL_LIST_VIEW', 'TRIAL_APPROVE', 'TRIAL_REJECT', 'TRIAL_EXPIRE', 'TRIAL_DEMO_CLEAR',
     'TENANT_TERMINATE', 'TENANT_TERMINATION_VIEW', 'TENANT_EXPORT_CREATE', 'TENANT_EXPORT_DOWNLOAD',
     'TENANT_DESTROY', 'SERVICE_BACKGROUND_SAVE', 'SERVICE_BACKGROUND_DELETE', 'MODULE_POLICY_CHANGE'));
