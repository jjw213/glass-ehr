-- 고객사별 역할·권한 (#180). 설계: docs/saas-design.md 1장 T5·2장
--
-- 이 마이그레이션이 하는 일
--   1. 권한(app_permission)은 전체 공통·서버 고정(com.glassehr.auth.Permission)으로 둔다. 전체 공통 권한 ROLE_MANAGE(역할·권한 관리)를
--      더하고 기본 역할 원본(app_role_permission)의 GROUP_ADMIN 에만 연결한다.
--   2. 고객사 단위 tenant_role(역할)·tenant_role_permission(역할별 권한)을 만든다(enter_cd 없음 — 고객사 단위 데이터, 2.1).
--   3. 기존 고객사마다 공통 역할(app_role·app_role_permission)을 기본 역할(builtin_yn = 'Y')로 복사한다.
--      기본 역할은 지울 수 없다. 권한 수정은 역할별로 정한다(perm_editable_yn):
--        GROUP_ADMIN  — 수정 불가(마지막 그룹 관리자가 역할·법인 관리 권한을 잃어 스스로 잠그지 않게)
--        DEPT_HEAD·EMPLOYEE — 수정 불가(직접 부여하지 않고 계산되는 역할. 모든 로그인 사용자·부서장에게 붙으므로 그대로 둔다)
--        ADMIN·HR·PAYROLL — 수정 가능
--      고객사가 만드는 역할(builtin_yn = 'N')은 늘 수정 가능하다.
--   4. app_user_role.role_code 의 공통 역할 FK(fk_app_user_role_role)를 없앤다. 사용자 역할은 그 사용자 법인이 속한 고객사의
--      tenant_role 이어야 하고, 법인의 고객사가 바뀔 수 있어 FK 로 걸 수 없다 → 애플리케이션(TenantRoleService)이 검사하고,
--      권한은 고객사 tenant_role_permission 에서만 읽으므로(DbAuthUserResolver) 다른 고객사 역할 코드는 아무 권한도 주지 않는다.
--      자동 역할 직접 부여 금지(ck_app_user_role_assignable)는 그대로 둔다.
-- app_role·app_role_permission 은 새 고객사에 복사할 기본 역할 원본으로 남긴다(TenantRoleService.copyDefaults).
-- 앞으로 권한을 더하는 마이그레이션은 app_role_permission 과 함께 기존 고객사의 tenant_role_permission 에도 넣는다.
-- 정규식에 중괄호를 쓰지 않는다(Oracle JDBC SQL92 escape 문제, V006 참고). 법령 수치 계산 없음.

INSERT INTO app_permission (perm_code, perm_name) VALUES ('ROLE_MANAGE', '역할·권한 관리');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('GROUP_ADMIN', 'ROLE_MANAGE');

CREATE TABLE tenant_role (
    tenant_id         VARCHAR2(10 CHAR)  NOT NULL,
    role_code         VARCHAR2(20 CHAR)  NOT NULL,
    role_name         VARCHAR2(50 CHAR)  NOT NULL,
    sort_order        NUMBER(5)          NOT NULL,
    builtin_yn        CHAR(1 CHAR)       DEFAULT 'N' NOT NULL,
    perm_editable_yn  CHAR(1 CHAR)       DEFAULT 'Y' NOT NULL,
    created_at        TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    updated_at        TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_role PRIMARY KEY (tenant_id, role_code),
    CONSTRAINT uq_tenant_role_name UNIQUE (tenant_id, role_name),
    CONSTRAINT fk_tenant_role_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_tenant_role_code CHECK (REGEXP_LIKE(role_code, '^[A-Z][A-Z0-9_]*$', 'c')),
    CONSTRAINT ck_tenant_role_name CHECK (LENGTH(TRIM(role_name)) > 0),
    CONSTRAINT ck_tenant_role_builtin CHECK (builtin_yn IN ('Y', 'N')),
    CONSTRAINT ck_tenant_role_editable CHECK (perm_editable_yn IN ('Y', 'N')),
    CONSTRAINT ck_tenant_role_custom_editable CHECK (builtin_yn = 'Y' OR perm_editable_yn = 'Y')
);

CREATE TABLE tenant_role_permission (
    tenant_id   VARCHAR2(10 CHAR)  NOT NULL,
    role_code   VARCHAR2(20 CHAR)  NOT NULL,
    perm_code   VARCHAR2(30 CHAR)  NOT NULL,

    CONSTRAINT pk_tenant_role_permission PRIMARY KEY (tenant_id, role_code, perm_code),
    CONSTRAINT fk_tenant_role_perm_role FOREIGN KEY (tenant_id, role_code) REFERENCES tenant_role (tenant_id, role_code),
    CONSTRAINT fk_tenant_role_perm_perm FOREIGN KEY (perm_code) REFERENCES app_permission (perm_code)
);

INSERT INTO tenant_role (tenant_id, role_code, role_name, sort_order, builtin_yn, perm_editable_yn)
SELECT t.tenant_id, r.role_code, r.role_name, r.sort_order, 'Y',
       CASE WHEN r.role_code IN ('GROUP_ADMIN', 'DEPT_HEAD', 'EMPLOYEE') THEN 'N' ELSE 'Y' END
  FROM tenant t CROSS JOIN app_role r;

INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT t.tenant_id, p.role_code, p.perm_code
  FROM tenant t CROSS JOIN app_role_permission p;

ALTER TABLE app_user_role DROP CONSTRAINT fk_app_user_role_role;
