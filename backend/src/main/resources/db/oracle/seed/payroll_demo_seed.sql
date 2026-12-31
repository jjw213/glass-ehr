-- 개발·시연용 Oracle DB에서 전체 마이그레이션과 employee_demo_seed.sql 적용 후 SQL*Plus/SQLcl에서 실행한다(#415).
-- C001 예시사원에게 가짜 사원 급여 정보(임금·공제대상 가족 수·보험 취득)를 넣고, 은행 공통코드(PAY_BANK)에 가짜 은행 둘을 넣는다.
-- 금액은 명백한 가짜 값(1원 단위 예시)이고 법정 수치가 아니다. 지급 계좌는 애플리케이션이 고객사 키로 암호화해야 해서
-- 여기서 넣지 않는다(화면의 "정보가 빠진 사원만 보기"로 계좌가 빠진 사원을 볼 수 있다). 이미 있는 행은 건드리지 않는다.
-- 운영 DB에는 실행하지 않는다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK

INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn)
SELECT 'C001', 'PAY_BANK', v.code, v.name, '데모용 가짜 은행', v.sort_order, 'Y', 'N'
  FROM (SELECT 'BANK_DEMO_A' AS code, '예시은행A' AS name, 10 AS sort_order FROM dual
        UNION ALL SELECT 'BANK_DEMO_B', '예시은행B', 20 FROM dual) v
 WHERE EXISTS (SELECT 1 FROM common_code_group g WHERE g.enter_cd = 'C001' AND g.group_code = 'PAY_BANK')
   AND NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = 'C001' AND c.group_code = 'PAY_BANK' AND c.code = v.code);

-- 임금: 홀수 번호 예시사원은 연봉, 짝수는 월급. 금액은 사원 번호를 쓴 가짜 값.
INSERT INTO pay_emp_wage (enter_cd, emp_id, wage_type, amount, effective_from, reason, created_by)
SELECT e.enter_cd, e.emp_id,
       CASE WHEN MOD(TO_NUMBER(SUBSTR(e.emp_name, 5, 2)), 2) = 1 THEN 'ANNUAL' ELSE 'MONTHLY' END,
       TO_NUMBER(SUBSTR(e.emp_name, 5, 2)) * 1000,
       e.hire_date, '데모 시드', 'demo-seed'
  FROM employee e
 WHERE e.enter_cd = 'C001'
   AND REGEXP_LIKE(e.emp_name, '^예시사원[0-9][0-9]$')
   AND e.hire_date IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM pay_emp_wage w WHERE w.enter_cd = e.enter_cd AND w.emp_id = e.emp_id);

-- 지급 항목 계산 방식(#417): 기본급은 임금 이력(일할), 연장근로수당은 원장 연장 분 × 통상시급 × 법정 가산율(legal_rate).
-- 항목 코드·이름은 데모용. 이미 같은 코드가 있으면 건드리지 않는다.
INSERT INTO pay_item (enter_cd, item_code, item_name, item_kind, tax_type, nontax_kind, insurance_yn, ordinary_wage_yn,
                      average_wage_yn, use_yn, effective_from, effective_to, calc_method, formula, premium_kind, prorate_yn,
                      created_by)
SELECT 'C001', v.code, v.name, 'PAY', 'TAXABLE', NULL, 'Y', v.ord, 'Y', 'Y', DATE '2000-01-01', NULL, v.method, NULL,
       v.premium, v.prorate, 'demo-seed'
  FROM (SELECT 'DEMO_BASE_PAY' AS code, '기본급(데모)' AS name, 'Y' AS ord, 'WAGE' AS method, NULL AS premium,
               'Y' AS prorate FROM dual
        UNION ALL SELECT 'DEMO_OT_PAY', '연장근로수당(데모)', 'N', 'PREMIUM', 'OVERTIME_MIN', 'N' FROM dual) v
 WHERE NOT EXISTS (SELECT 1 FROM pay_item p WHERE p.enter_cd = 'C001' AND p.item_code = v.code);

-- 공제대상 가족 수: 1명, 자녀 0명, 원천징수 비율은 고르지 않음(기본).
INSERT INTO pay_emp_tax_family (enter_cd, emp_id, family_count, child_count, effective_from, created_by)
SELECT e.enter_cd, e.emp_id, 1, 0, e.hire_date, 'demo-seed'
  FROM employee e
 WHERE e.enter_cd = 'C001'
   AND REGEXP_LIKE(e.emp_name, '^예시사원[0-9][0-9]$')
   AND e.hire_date IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM pay_emp_tax_family t WHERE t.enter_cd = e.enter_cd AND t.emp_id = e.emp_id);

-- 보험: 고용·건강보험 취득(입사일). 신고 기준 금액은 비워 둔다(법정 상하한이 있는 값이라 지어내지 않는다).
INSERT INTO pay_emp_insurance (enter_cd, emp_id, insurance, status, event_date, effective_from, reason, created_by)
SELECT e.enter_cd, e.emp_id, k.insurance, 'ACQUIRED', e.hire_date, e.hire_date, '데모 시드', 'demo-seed'
  FROM employee e
 CROSS JOIN (SELECT 'EMPLOYMENT' AS insurance FROM dual UNION ALL SELECT 'HEALTH' FROM dual) k
 WHERE e.enter_cd = 'C001'
   AND REGEXP_LIKE(e.emp_name, '^예시사원[0-9][0-9]$')
   AND e.hire_date IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM pay_emp_insurance i WHERE i.enter_cd = e.enter_cd AND i.emp_id = e.emp_id
                   AND i.insurance = k.insurance);

-- 외부 급여 결과 항목 매핑(#423): 외부 파일의 열 이름 예시 → 데모 급여항목·급여대장 시스템 공제. '수당합계'는 무시 예시.
INSERT INTO pay_ext_item_map (enter_cd, ext_code, item_code, ignore_yn, updated_by)
SELECT 'C001', v.ext_code, v.item_code, v.ignore_yn, 'demo-seed'
  FROM (SELECT '기본급' AS ext_code, 'DEMO_BASE_PAY' AS item_code, 'N' AS ignore_yn FROM dual
        UNION ALL SELECT '연장수당', 'DEMO_OT_PAY', 'N' FROM dual
        UNION ALL SELECT '소득세', 'SYS.INCOME_TAX', 'N' FROM dual
        UNION ALL SELECT '지방소득세', 'SYS.LOCAL_TAX', 'N' FROM dual
        UNION ALL SELECT '국민연금', 'SYS.NATIONAL_PENSION', 'N' FROM dual
        UNION ALL SELECT '건강보험', 'SYS.HEALTH', 'N' FROM dual
        UNION ALL SELECT '장기요양', 'SYS.LONG_TERM_CARE', 'N' FROM dual
        UNION ALL SELECT '고용보험', 'SYS.EMPLOYMENT', 'N' FROM dual
        UNION ALL SELECT '수당합계', NULL, 'Y' FROM dual) v
 WHERE NOT EXISTS (SELECT 1 FROM pay_ext_item_map m WHERE m.enter_cd = 'C001' AND m.ext_code = v.ext_code);

INSERT INTO pay_emp_severance (enter_cd, emp_id, plan_type)
SELECT e.enter_cd, e.emp_id, CASE MOD(e.emp_id, 3) WHEN 0 THEN 'DC' WHEN 1 THEN 'DB' ELSE 'SEVERANCE' END
  FROM employee e
 WHERE e.enter_cd = 'C001' AND REGEXP_LIKE(e.emp_name, '^예시사원[0-9][0-9]$')
   AND NOT EXISTS (SELECT 1 FROM pay_emp_severance s WHERE s.enter_cd = e.enter_cd AND s.emp_id = e.emp_id);

COMMIT;
