-- 고객사 데모 시드 (#151, #154). 개발·시연용이며 마이그레이션이 아니다(운영 DB에 넣지 않는다).
-- 실행 순서: V057 적용 후 이 파일. 고객사 격리 테스트용으로 고객사 2개와 각 고객사의 법인을 둔다.
--   - T001: V051 이 만든 기존 고객사(법인 C001). 모듈은 V054 가 모두 켰다. 여기서는 넣지 않는다.
--   - T002: 두 번째 데모 고객사와 그 법인 D001. 모듈 구독 시연용으로 근태만 끈다(#154, docs/saas-design.md 2.4).
-- 모두 명백한 가짜 값이다(AGENTS.md 개인정보 규칙). 사업자등록번호도 실존하지 않는 형식 값이다.
-- 다시 넣으려면 T002 의 tenant_module 행, D001 의 enter_setting_hist·enter_setting 행, D001 법인 행, T002 고객사 행을 먼저 지운다.

INSERT INTO tenant (tenant_id, tenant_name, slug, status)
VALUES ('T002', '예시고객사 B', 'demo-b', 'ACTIVE');

INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)
VALUES ('D001', '예시고객사 B 법인(예시)', '0000000002', 'Y', 1, 'T002');

-- 상시근로자 수(#171): 서버 기본값이 없으므로 법인마다 넣는다. 4명(예시) — 상시 5명 미만 사업장 시연용.
INSERT INTO enter_setting (enter_cd, setting_key, effective_from, setting_value, updated_by)
VALUES ('D001', 'WORKPLACE_REGULAR_HEADCOUNT', DATE '1900-01-01', 4, 'seed');
INSERT INTO enter_setting_hist (enter_cd, setting_key, effective_from, old_value, new_value, changed_by)
VALUES ('D001', 'WORKPLACE_REGULAR_HEADCOUNT', DATE '1900-01-01', NULL, 4, 'seed');

-- T002 모듈 구독: 근태(attendance)는 끈 상태(행은 남기고 enabled = 'N'), 나머지는 켬. 필수 모듈은 끌 수 없다.
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'home', 'Y', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'hr', 'Y', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'attendance', 'N', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'payroll', 'Y', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'approval', 'Y', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'messages', 'Y', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'system', 'Y', DATE '2026-01-01');
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES ('T002', 'settings', 'Y', DATE '2026-01-01');

-- T002 기본 역할(#180): V063 이후에 이 파일을 넣으면 공통 역할을 복사한다(TenantRoleService.copyDefaults 와 같은 규칙).
-- V063 전에 넣었으면 V063 이 이미 복사했으므로 NOT EXISTS 로 건너뛴다.
INSERT INTO tenant_role (tenant_id, role_code, role_name, sort_order, builtin_yn, perm_editable_yn)
SELECT 'T002', r.role_code, r.role_name, r.sort_order, 'Y',
       CASE WHEN r.role_code IN ('GROUP_ADMIN', 'DEPT_HEAD', 'EMPLOYEE') THEN 'N' ELSE 'Y' END
  FROM app_role r
 WHERE NOT EXISTS (SELECT 1 FROM tenant_role t WHERE t.tenant_id = 'T002' AND t.role_code = r.role_code);
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT 'T002', p.role_code, p.perm_code
  FROM app_role_permission p
 WHERE NOT EXISTS (SELECT 1 FROM tenant_role_permission t
                    WHERE t.tenant_id = 'T002' AND t.role_code = p.role_code AND t.perm_code = p.perm_code);

-- D001 메뉴 구성(#245): V097 이후에 이 파일을 넣으면 C001 의 메뉴(V097 초기값 = nav.ts)를 복사한다
-- (EnterCompanyAdminService.createInTenant 와 같은 규칙). V097 전에 넣었으면 V097 이 이미 넣었으므로 건너뛴다.
INSERT INTO menu_group (enter_cd, group_name, icon_key, sort_order)
SELECT 'D001', g.group_name, g.icon_key, g.sort_order
  FROM menu_group g
 WHERE g.enter_cd = 'C001'
   AND NOT EXISTS (SELECT 1 FROM menu_group d WHERE d.enter_cd = 'D001');
INSERT INTO menu_item (enter_cd, screen_id, group_id, label, short_label, sort_order, hidden_yn)
SELECT 'D001', i.screen_id, ng.group_id, i.label, i.short_label, i.sort_order, i.hidden_yn
  FROM menu_item i
  JOIN menu_group og ON og.enter_cd = i.enter_cd AND og.group_id = i.group_id
  JOIN menu_group ng ON ng.enter_cd = 'D001' AND ng.group_name = og.group_name
 WHERE i.enter_cd = 'C001'
   AND NOT EXISTS (SELECT 1 FROM menu_item d WHERE d.enter_cd = 'D001');

-- D001 역할별 화면 권한(#247): V098 이후에 이 파일을 넣으면 C001 의 화면 권한(V098 초기값)을 T002 에 있는 역할만 복사한다
-- (EnterCompanyAdminService.createInTenant 와 같은 규칙). V098 전에 넣었으면 V098 이 이미 넣었으므로 건너뛴다.
INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)
SELECT 'D001', p.role_code, p.screen_id, p.view_yn, p.write_yn, p.delete_yn
  FROM role_screen_perm p
 WHERE p.enter_cd = 'C001'
   AND EXISTS (SELECT 1 FROM tenant_role r WHERE r.tenant_id = 'T002' AND r.role_code = p.role_code)
   AND NOT EXISTS (SELECT 1 FROM role_screen_perm d WHERE d.enter_cd = 'D001');

-- D001 급여 시작 귀속월(#416): 근태를 구독하지 않은 고객사에서도 급여 차수를 만드는 시연용. V131 이후에만 넣는다.
INSERT INTO pay_setting (enter_cd, start_month, updated_by)
SELECT 'D001', '202601', 'demo-seed' FROM dual
 WHERE NOT EXISTS (SELECT 1 FROM pay_setting s WHERE s.enter_cd = 'D001');
