-- V098 (#247): 역할별 화면 권한(법인별). 설계 docs/menu-permission-design.md 1장·3.2·3.5·5장.
--
-- 이 마이그레이션이 하는 일
--   1. role_screen_perm: 역할 × 화면의 조회(VIEW)·저장(WRITE)·삭제(DELETE). 행이 없으면 권한 없음, 조회 없는 행은 두지 않는다.
--      role_code 는 그 법인 고객사의 tenant_role(FK 없음 — 법인의 고객사가 바뀔 수 있어 V063 이 app_user_role FK 를 뺀 것과 같은
--      이유, 앱이 검사). screen_id 는 서버 ScreenCatalog id(= frontend/src/nav.ts NAV).
--   2. 첫 배포 초기값: 모든 기존 법인(데모 포함)의 고객사 tenant_role 각각에 nav.ts navFor 규칙을 역할 하나로 적용한다.
--      - 조회: roles·permission 둘 다 없으면 모든 역할, 아니면 roles 에 있는 역할이거나 permission 중 하나를 가진 역할.
--      - 저장·삭제: 조회가 되고, 그 화면 저장·삭제 API 가 지금 요구하는 작업 권한(write_perm)이 없거나 그 권한을 가진 역할.
--      사용자는 역할의 합을 가지므로 지금 화면(navFor)·API(@RequiresPermission) 동작과 같다.
--      아래 SCREEN_RULES 표는 ScreenCatalog.Rule 과 같아야 한다(MenuSchemaScriptTest). '-' = 없음.
--   새 법인은 법인 생성(EnterCompanyAdminService.createInTenant) 때 원본 법인에서 복사하고, 역할 추가·권한 수정·삭제 때
--   TenantRoleService 가 그 역할 행을 다시 만들거나 지운다. 필수 화면(home·settings 조회)과 GROUP_ADMIN 의 menus·tenantRoles 는
--   행과 무관하게 서버가 더한다(5.2).
-- 법령 수치 없음(회사 운영 설정).

CREATE TABLE role_screen_perm (
    enter_cd     VARCHAR2(10 CHAR)  NOT NULL,
    role_code    VARCHAR2(20 CHAR)  NOT NULL,
    screen_id    VARCHAR2(40 CHAR)  NOT NULL,
    view_yn      VARCHAR2(1 CHAR)   DEFAULT 'Y' NOT NULL,
    write_yn     VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    delete_yn    VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    updated_at   TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_role_screen_perm PRIMARY KEY (enter_cd, role_code, screen_id),
    CONSTRAINT fk_role_screen_perm_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_role_screen_perm_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_role_screen_perm_view CHECK (view_yn = 'Y'),
    CONSTRAINT ck_role_screen_perm_write CHECK (write_yn IN ('Y', 'N')),
    CONSTRAINT ck_role_screen_perm_delete CHECK (delete_yn IN ('Y', 'N'))
);
COMMENT ON TABLE role_screen_perm IS '역할별 화면 조회·저장·삭제 권한(법인별, 행 없으면 권한 없음, #247)';

INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)
SELECT e.enter_cd, r.role_code, s.screen_id, 'Y',
       CASE WHEN s.write_perm = '-' OR EXISTS (SELECT 1 FROM tenant_role_permission p WHERE p.tenant_id = r.tenant_id
                 AND p.role_code = r.role_code AND p.perm_code = s.write_perm) THEN 'Y' ELSE 'N' END,
       CASE WHEN s.write_perm = '-' OR EXISTS (SELECT 1 FROM tenant_role_permission p WHERE p.tenant_id = r.tenant_id
                 AND p.role_code = r.role_code AND p.perm_code = s.write_perm) THEN 'Y' ELSE 'N' END
FROM enter_company e
JOIN tenant_role r ON r.tenant_id = e.tenant_id
CROSS JOIN (
    -- SCREEN_RULES BEGIN (screen_id, view_roles, view_perms, write_perm)
    SELECT 'home' AS screen_id, '-' AS view_roles, '-' AS view_perms, '-' AS write_perm FROM dual UNION ALL
    SELECT 'people', '-', '-', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'org', '-', '-', 'ORG_WRITE' FROM dual UNION ALL
    SELECT 'appointments', 'ADMIN,HR', 'EMP_WRITE', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'retirements', 'ADMIN,HR', 'EMP_WRITE', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'hrStats', '-', 'EMP_READ_ALL,EMP_READ_DEPT', '-' FROM dual UNION ALL
    SELECT 'certificates', '-', '-', '-' FROM dual UNION ALL
    SELECT 'attendance', '-', '-', '-' FROM dual UNION ALL
    SELECT 'attendanceStatus', '-', '-', '-' FROM dual UNION ALL
    SELECT 'leaves', '-', '-', '-' FROM dual UNION ALL
    SELECT 'leavePromotion', '-', '-', '-' FROM dual UNION ALL
    SELECT 'overtime', '-', '-', '-' FROM dual UNION ALL
    SELECT 'attendanceExceptions', '-', '-', '-' FROM dual UNION ALL
    SELECT 'flexWork', '-', '-', '-' FROM dual UNION ALL
    SELECT 'holidays', '-', '-', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'familyLeaves', 'ADMIN,HR', 'EMP_WRITE', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'workPatterns', 'ADMIN,HR', 'EMP_WRITE', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'agreements', 'ADMIN,HR', 'EMP_WRITE', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'attendanceClosing', '-', 'ATTENDANCE_CLOSE,ATTENDANCE_CLOSE_REVERT,EMP_READ_ALL', '-' FROM dual UNION ALL
    SELECT 'attendanceCodes', 'ADMIN,HR', 'CODE_WRITE', 'CODE_WRITE' FROM dual UNION ALL
    SELECT 'payroll', '-', '-', '-' FROM dual UNION ALL
    SELECT 'payrollInputs', '-', 'PAYROLL_CLOSE', '-' FROM dual UNION ALL
    SELECT 'approvals', '-', '-', '-' FROM dual UNION ALL
    SELECT 'formRequests', '-', '-', '-' FROM dual UNION ALL
    SELECT 'forms', 'ADMIN,HR', 'CODE_WRITE', 'CODE_WRITE' FROM dual UNION ALL
    SELECT 'messages', '-', '-', '-' FROM dual UNION ALL
    SELECT 'codes', 'ADMIN,HR', 'CODE_WRITE', 'CODE_WRITE' FROM dual UNION ALL
    SELECT 'enterSettings', 'ADMIN,HR', 'EMP_WRITE', 'EMP_WRITE' FROM dual UNION ALL
    SELECT 'enterCompanies', '-', 'ENTER_COMPANY_MANAGE', '-' FROM dual UNION ALL
    SELECT 'tenantRoles', '-', 'ROLE_MANAGE', '-' FROM dual UNION ALL
    SELECT 'attendanceRecordPolicies', '-', 'ATTENDANCE_RECORD_POLICY_ADMIN', '-' FROM dual UNION ALL
    SELECT 'workSiteGeofences', '-', 'ATTENDANCE_RECORD_POLICY_ADMIN', '-' FROM dual UNION ALL
    SELECT 'targetRules', '-', 'EMP_WRITE', '-' FROM dual UNION ALL
    SELECT 'apiKeys', '-', 'API_KEY_MANAGE', '-' FROM dual UNION ALL
    SELECT 'sso', '-', 'ENTER_COMPANY_MANAGE', '-' FROM dual UNION ALL
    SELECT 'privacyLogs', 'ADMIN', 'PRIVACY_LOG_READ', '-' FROM dual UNION ALL
    SELECT 'menus', '-', 'ROLE_MANAGE', '-' FROM dual UNION ALL
    SELECT 'settings', '-', '-', '-' FROM dual
    -- SCREEN_RULES END
) s
WHERE (s.view_roles = '-' AND s.view_perms = '-')
   OR INSTR(',' || s.view_roles || ',', ',' || r.role_code || ',') > 0
   OR EXISTS (SELECT 1 FROM tenant_role_permission p WHERE p.tenant_id = r.tenant_id AND p.role_code = r.role_code
              AND INSTR(',' || s.view_perms || ',', ',' || p.perm_code || ',') > 0);
