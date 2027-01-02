-- #516 기간·부서·직급별 인건비 통계.
--   급여대장 확정본(V152 pay_ledger_emp)에는 귀속월 당시 부서만 있고 직급이 없어, 귀속월 말일의 발령 이력상 직급 코드와 확정 시점의 코드 이름을
--   함께 복사해 둔다(확정 뒤 인사발령·코드 이름이 바뀌어도 통계의 '귀속월 당시' 직급은 그대로).
--   이 마이그레이션 전에 만든 확정본은 직급이 비어 있고 통계에서 '직급 미기록'으로 묶는다.
--   화면은 급여관리 › 인건비 통계(PAYROLL_CLOSE 역할).
-- 법정 수치 없음.

ALTER TABLE pay_ledger_emp ADD (
    job_grade_code  VARCHAR2(30 CHAR),
    job_grade_name  VARCHAR2(100 CHAR)
);

INSERT INTO menu_item (enter_cd, screen_id, group_id, sort_order)
SELECT g.enter_cd, 'payLaborCost', g.group_id,
       NVL((SELECT MAX(m.sort_order) FROM menu_item m WHERE m.enter_cd = g.enter_cd AND m.group_id = g.group_id), 0) + 10
FROM menu_group g
WHERE g.icon_key = 'payroll'
  AND NOT EXISTS (SELECT 1 FROM menu_item i WHERE i.enter_cd = g.enter_cd AND i.screen_id = 'payLaborCost');

INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)
SELECT e.enter_cd, r.role_code, 'payLaborCost', 'Y', 'Y', 'Y'
FROM enter_company e
JOIN tenant_role r ON r.tenant_id = e.tenant_id
WHERE EXISTS (SELECT 1 FROM tenant_role_permission p WHERE p.tenant_id = r.tenant_id
              AND p.role_code = r.role_code AND p.perm_code = 'PAYROLL_CLOSE')
  AND EXISTS (SELECT 1 FROM role_screen_perm x WHERE x.enter_cd = e.enter_cd)
  AND NOT EXISTS (SELECT 1 FROM role_screen_perm y WHERE y.enter_cd = e.enter_cd AND y.role_code = r.role_code
                  AND y.screen_id = 'payLaborCost');
