-- V133 (#444): 로그인 계정 관리 화면(시스템관리 > 로그인 계정).
--
-- 이 마이그레이션이 하는 일
--   menu_perm_change_log.target_kind 에 APP_USER 추가: 계정 만들기·비활성·다시 활성·잠금 풀기를 누가(주체)·언제·
--     대상(키 = 계정 아이디)·무엇(전후 JSON: 아이디·사원 ID·활성·첫 비밀번호 방식)을 남긴다.
--     비밀번호·임시 비밀번호·재설정 토큰·메일 주소는 남기지 않는다.
--   화면 appUsers: 기존 법인의 시스템관리 대메뉴에서 역할·권한(tenantRoles) 바로 뒤에 배치하고(= nav.ts·ScreenCatalog 순서,
--     역할·권한이 없으면 끝), 화면 권한을 쓰는 법인은 계정·역할 관리 권한
--     (ROLE_MANAGE)을 가진 역할에 조회·저장·삭제를 준다(= ScreenCatalog 규칙, 역할·권한 화면과 같은 권한).
-- 새 테이블 없음. 마지막 로그인은 login_access_log 에서 읽는다. 법령 수치 없음(회사 운영 설정).

ALTER TABLE menu_perm_change_log DROP CONSTRAINT ck_menu_perm_change_kind;

ALTER TABLE menu_perm_change_log ADD CONSTRAINT ck_menu_perm_change_kind CHECK (target_kind IN ('MENU_GROUP', 'MENU_ITEM',
    'MENU_ORDER', 'ROLE_SCREEN', 'ROLE', 'ROLE_MEMBER', 'PASSWORD_RESET', 'APP_USER'));

INSERT INTO menu_item (enter_cd, screen_id, group_id, sort_order)
SELECT g.enter_cd, 'appUsers', g.group_id,
       NVL((SELECT MIN(c.sort_order) + 5 FROM menu_item c
             WHERE c.enter_cd = g.enter_cd AND c.group_id = g.group_id AND c.screen_id = 'tenantRoles'),
           NVL((SELECT MAX(m.sort_order) FROM menu_item m WHERE m.enter_cd = g.enter_cd AND m.group_id = g.group_id), 0) + 10)
FROM menu_group g
WHERE g.icon_key = 'system'
  AND NOT EXISTS (SELECT 1 FROM menu_item i WHERE i.enter_cd = g.enter_cd AND i.screen_id = 'appUsers');

INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)
SELECT e.enter_cd, r.role_code, 'appUsers', 'Y', 'Y', 'Y'
FROM enter_company e
JOIN tenant_role r ON r.tenant_id = e.tenant_id
WHERE EXISTS (SELECT 1 FROM tenant_role_permission p WHERE p.tenant_id = r.tenant_id
              AND p.role_code = r.role_code AND p.perm_code = 'ROLE_MANAGE')
  AND EXISTS (SELECT 1 FROM role_screen_perm x WHERE x.enter_cd = e.enter_cd)
  AND NOT EXISTS (SELECT 1 FROM role_screen_perm y WHERE y.enter_cd = e.enter_cd AND y.role_code = r.role_code
                  AND y.screen_id = 'appUsers');
