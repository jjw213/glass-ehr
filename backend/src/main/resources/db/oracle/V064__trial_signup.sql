-- 무료체험 신청과 체험 고객사 자동 생성 (#178). 설계: docs/saas-design.md 2장(2.2 고객사 상태 TRIAL)
--
-- 이 마이그레이션이 하는 일
--   1. trial_application: 로그인 전 공개 화면에서 받은 무료체험 신청. 고객사 밖(전체 공통) 데이터라 enter_cd 가 없다.
--      상태 PENDING(승인 대기) → CREATED(체험 고객사 생성, tenant_id 있음) 또는 REJECTED(거절).
--      회사 코드(slug)·고객사 ID·법인 코드는 신청 번호로 정한다(trial-번호, TR번호, TE번호). 그래서 따로 저장하지 않는다.
--      password_hash: 신청자가 정한 체험 관리자 비밀번호(BCrypt). 고객사를 만들면(또는 거절·파기하면) 지운다.
--      개인정보(담당자 이름·이메일·연락처)는 보유 기간이 지나면 지우고 purged_at 을 남긴다(개인정보 보호법 제21조 파기).
--      같은 이메일로 처리 중(PENDING)·체험 생성(CREATED) 신청이 둘 있을 수 없다(중복 체험 거부, 함수 기반 유일 인덱스).
--   2. trial_demo_row: 체험 고객사를 만들 때 넣은 데모 부서·사원. "데모 데이터 지우기"가 이 행만 지운다.
--   3. ops_audit_log.action_code 에 체험 작업을 더한다.
--        TRIAL_LIST_VIEW 신청 목록 조회 / TRIAL_APPROVE 승인·체험 고객사 생성 / TRIAL_REJECT 거절
--        TRIAL_EXPIRE 체험 만료로 정지(시스템) / TRIAL_DEMO_CLEAR 데모 데이터 지우기
-- 법령 수치 계산 없음.

CREATE TABLE trial_application (
    application_id   NUMBER(12) GENERATED ALWAYS AS IDENTITY,
    company_name     VARCHAR2(100 CHAR)  NOT NULL,
    contact_name     VARCHAR2(50 CHAR),
    email            VARCHAR2(254 CHAR),
    phone            VARCHAR2(20 CHAR),
    headcount_band   VARCHAR2(20 CHAR)   NOT NULL,
    password_hash    VARCHAR2(100 CHAR),
    consent_version  VARCHAR2(20 CHAR)   NOT NULL,
    consented_at     TIMESTAMP(6)        NOT NULL,
    client_ip        VARCHAR2(45 CHAR),
    status           VARCHAR2(20 CHAR)   DEFAULT 'PENDING' NOT NULL,
    tenant_id        VARCHAR2(10 CHAR),
    decided_by       VARCHAR2(50 CHAR),
    decided_at       TIMESTAMP(6),
    reject_reason    VARCHAR2(150 CHAR),
    notice_d7_at     TIMESTAMP(6),
    notice_d1_at     TIMESTAMP(6),
    expired_at       TIMESTAMP(6),
    purged_at        TIMESTAMP(6),
    created_at       TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_trial_application PRIMARY KEY (application_id),
    CONSTRAINT fk_trial_application_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_trial_application_status CHECK (status IN ('PENDING', 'CREATED', 'REJECTED')),
    CONSTRAINT ck_trial_application_created CHECK (status <> 'CREATED' OR tenant_id IS NOT NULL),
    CONSTRAINT ck_trial_application_band CHECK (headcount_band IN ('5_29', '30_99', '100_299', '300_999', '1000_PLUS')),
    CONSTRAINT ck_trial_application_pi CHECK (purged_at IS NOT NULL
        OR (contact_name IS NOT NULL AND email IS NOT NULL AND phone IS NOT NULL)),
    CONSTRAINT ck_trial_application_name CHECK (LENGTH(TRIM(company_name)) > 0)
);

CREATE UNIQUE INDEX ux_trial_application_email ON trial_application (
    CASE WHEN status IN ('PENDING', 'CREATED') AND purged_at IS NULL THEN LOWER(email) END);
CREATE INDEX ix_trial_application_ip ON trial_application (client_ip, created_at);
CREATE INDEX ix_trial_application_tenant ON trial_application (tenant_id);

CREATE TABLE trial_demo_row (
    enter_cd   VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_trial_demo_row_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    row_kind   VARCHAR2(10 CHAR)  NOT NULL,
    row_id     NUMBER(12)         NOT NULL,

    CONSTRAINT pk_trial_demo_row PRIMARY KEY (enter_cd, row_kind, row_id),
    CONSTRAINT fk_trial_demo_row_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_trial_demo_row_kind CHECK (row_kind IN ('DEPT', 'EMP'))
);

ALTER TABLE ops_audit_log DROP CONSTRAINT ck_ops_audit_action;
ALTER TABLE ops_audit_log ADD CONSTRAINT ck_ops_audit_action CHECK (action_code IN
    ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW',
     'TENANT_DETAIL_VIEW', 'TENANT_STATUS_CHANGE', 'TENANT_MODULE_CHANGE',
     'RRN_KEY_VIEW', 'RRN_KEY_ROTATE', 'RRN_REENCRYPT', 'RRN_KEY_DESTROY',
     'TRIAL_LIST_VIEW', 'TRIAL_APPROVE', 'TRIAL_REJECT', 'TRIAL_EXPIRE', 'TRIAL_DEMO_CLEAR'));
