-- V132 (#432): 읽기 전용 기간이 끝난 뒤 민감정보 삭제 배치.
--
-- 모듈 정책 SENSITIVE_AFTER_READONLY(V127)가 DELETE 인 고객사·모듈만, 읽기 전용 마지막 날(readonly_end) 다음 날 이후
-- 안내 7일을 거쳐 com.glassehr.tenant.SensitiveFields 에 적힌 칸(지금은 급여 지급 계좌)을 지운다.
-- 한 행 = (고객사, 모듈, 그 회차 읽기 전용 마지막 날). 재구독 뒤 다시 해지하면 마지막 날이 달라져 새 행이 된다.
--   NOTICED   안내 중(noticed_on ~ purge_on 전날). 고객사 관리자 화면·운영자 알림에 보인다.
--   PURGED    지움(done_at·counts·policy_set_by 기록). 다시 돌아도 이 행은 건너뛴다.
--   CANCELLED 안내 중에 재구독·정책 변경으로 취소. 다시 DELETE 가 되면 같은 행을 NOTICED 로 바꾸고 안내 7일을 새로 센다.
-- counts 는 칸 종류별 건수만(예: PAY_ACCOUNT=3). 값은 남기지 않는다.
-- 안내 7일은 이슈에서 정한 서비스 운영값(법정 수치 아님, SensitivePurges.NOTICE_DAYS).

CREATE TABLE sensitive_purge (
    tenant_id       VARCHAR2(10 CHAR)   NOT NULL,
    module_id       VARCHAR2(20 CHAR)   NOT NULL,
    readonly_end    DATE                NOT NULL,
    status          VARCHAR2(10 CHAR)   NOT NULL,
    noticed_on      DATE                NOT NULL,
    purge_on        DATE                NOT NULL,
    policy_set_by   VARCHAR2(50 CHAR),
    counts          VARCHAR2(200 CHAR),
    done_at         TIMESTAMP(6),
    updated_at      TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_sensitive_purge PRIMARY KEY (tenant_id, module_id, readonly_end),
    CONSTRAINT fk_sensitive_purge_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_sensitive_purge_status CHECK (status IN ('NOTICED', 'PURGED', 'CANCELLED')),
    CONSTRAINT ck_sensitive_purge_dates CHECK (purge_on > readonly_end AND purge_on > noticed_on)
);
COMMENT ON TABLE sensitive_purge IS '읽기 전용 기간 뒤 민감정보 삭제 안내·실행 기록(#432). 값은 남기지 않는다';

ALTER TABLE ops_audit_log DROP CONSTRAINT ck_ops_audit_action;
ALTER TABLE ops_audit_log ADD CONSTRAINT ck_ops_audit_action CHECK (action_code IN
    ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW',
     'TENANT_DETAIL_VIEW', 'TENANT_STATUS_CHANGE', 'TENANT_MODULE_CHANGE',
     'RRN_KEY_VIEW', 'RRN_KEY_ROTATE', 'RRN_REENCRYPT', 'RRN_KEY_DESTROY',
     'TRIAL_LIST_VIEW', 'TRIAL_APPROVE', 'TRIAL_REJECT', 'TRIAL_EXPIRE', 'TRIAL_DEMO_CLEAR',
     'TENANT_TERMINATE', 'TENANT_TERMINATION_VIEW', 'TENANT_EXPORT_CREATE', 'TENANT_EXPORT_DOWNLOAD',
     'TENANT_DESTROY', 'SERVICE_BACKGROUND_SAVE', 'SERVICE_BACKGROUND_DELETE', 'MODULE_POLICY_CHANGE',
     'SENSITIVE_PURGE_NOTICE', 'SENSITIVE_PURGE_CANCEL', 'SENSITIVE_PURGE'));
