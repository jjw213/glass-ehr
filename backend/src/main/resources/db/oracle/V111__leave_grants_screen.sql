-- V111 (#343): 근태관리 > 휴가 부여 관리 화면(leaveGrants). 설계 docs/menu-permission-design.md 2장·3.5.
--
-- 이 마이그레이션이 하는 일
--   1. menu_item: 기존 법인마다 근태관리(icon_key 'attendance') 대메뉴의 근태코드 관리 바로 위에 둔다.
--      근태코드 관리가 다른 대메뉴로 옮겨졌거나 없으면 근태관리 대메뉴 끝. 이미 행이 있으면 건너뛴다.
--   2. role_screen_perm: 화면 권한 행이 있는 법인에서 LEAVE_GRANT_MANAGE 를 가진 역할에 조회·저장·삭제
--      (ScreenCatalog leaveGrants 규칙 = nav.ts permission 'LEAVE_GRANT_MANAGE', 저장·삭제 추가 권한 없음).
--      행이 없는 법인은 서버가 초기값 규칙으로 보므로 넣지 않는다(ScreenPermissions.load).
-- 법령 수치 없음(회사 운영 설정).

INSERT INTO menu_item (enter_cd, screen_id, group_id, sort_order)
SELECT g.enter_cd, 'leaveGrants', g.group_id,
       NVL((SELECT MIN(c.sort_order) - 5 FROM menu_item c
             WHERE c.enter_cd = g.enter_cd AND c.group_id = g.group_id AND c.screen_id = 'attendanceCodes'),
           NVL((SELECT MAX(m.sort_order) FROM menu_item m WHERE m.enter_cd = g.enter_cd AND m.group_id = g.group_id), 0) + 10)
FROM menu_group g
WHERE g.icon_key = 'attendance'
  AND NOT EXISTS (SELECT 1 FROM menu_item i WHERE i.enter_cd = g.enter_cd AND i.screen_id = 'leaveGrants');

INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)
SELECT e.enter_cd, r.role_code, 'leaveGrants', 'Y', 'Y', 'Y'
FROM enter_company e
JOIN tenant_role r ON r.tenant_id = e.tenant_id
WHERE EXISTS (SELECT 1 FROM tenant_role_permission p WHERE p.tenant_id = r.tenant_id
              AND p.role_code = r.role_code AND p.perm_code = 'LEAVE_GRANT_MANAGE')
  AND EXISTS (SELECT 1 FROM role_screen_perm x WHERE x.enter_cd = e.enter_cd)
  AND NOT EXISTS (SELECT 1 FROM role_screen_perm y WHERE y.enter_cd = e.enter_cd AND y.role_code = r.role_code
                  AND y.screen_id = 'leaveGrants');
