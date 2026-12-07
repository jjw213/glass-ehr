-- 운영자 콘솔: 고객사 상태 변경·모듈 켜기/끄기·고객사 상세 감사 기록 (#177). 설계: docs/saas-design.md 2장
--
-- 이 마이그레이션이 하는 일
--   ops_audit_log.action_code 에 운영자 작업 종류를 더한다.
--     TENANT_DETAIL_VIEW   고객사 상세 조회(법인·사원 수·최근 로그인·모듈)
--     TENANT_STATUS_CHANGE 고객사 상태 변경(detail 에 "이전→새 상태: 사유")
--     TENANT_MODULE_CHANGE 모듈 켜기/끄기·기간 변경(detail 에 모듈·켜짐·기간)
--   상태 변경 사유는 detail(200자)에 남긴다. 사유는 서비스가 필수로 받는다.
-- 법령 수치 계산 없음.

ALTER TABLE ops_audit_log DROP CONSTRAINT ck_ops_audit_action;
ALTER TABLE ops_audit_log ADD CONSTRAINT ck_ops_audit_action CHECK (action_code IN
    ('ACCOUNT_CREATE', 'LOGIN_SUCCESS', 'LOGIN_FAIL', 'LOGOUT', 'TENANT_LIST_VIEW', 'AUDIT_LOG_VIEW',
     'TENANT_DETAIL_VIEW', 'TENANT_STATUS_CHANGE', 'TENANT_MODULE_CHANGE'));
