-- 개발·시연용 Oracle DB에서 전체 마이그레이션과 employee_demo_seed.sql 적용 후 SQL*Plus/SQLcl에서 실행한다.
-- 서울 기준 올해 1월 1일부터 어제까지 예시사원에게 가짜 평일 출퇴근을 넣는다.
-- 실행 후 근태 마감 > 근무 집계에서 기간을 골라 다시 계산한다(근태 계산용 legal_rate 시드 필요).
-- 배정된 당일 종료 근무유형을 따르고, 기존 출퇴근 기록·마감 월은 보존한다. 운영 DB에는 실행하지 않는다.
SET DEFINE OFF
SET SERVEROUTPUT ON
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
DECLARE
    v_today       DATE := TRUNC(CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS DATE));
    v_year_start  DATE := TRUNC(v_today, 'YYYY');
    v_year_end    DATE := ADD_MONTHS(v_year_start, 12);
    v_pattern_id  work_pattern.pattern_id%TYPE;
    v_part_time_pattern_id work_pattern.pattern_id%TYPE;
    v_count       PLS_INTEGER;
BEGIN
    SELECT COUNT(*) INTO v_count
      FROM employee e
      JOIN org_dept d ON d.enter_cd = e.enter_cd AND d.dept_id = e.current_dept_id
     WHERE e.enter_cd = 'C001'
       AND REGEXP_LIKE(e.emp_name, '^예시사원[0-9][0-9]$')
       AND e.address LIKE '가상시 %'
       AND SUBSTR(d.dept_code, 1, 5) = 'DEMO_';
    IF v_count = 0 THEN
        RAISE_APPLICATION_ERROR(-20036, 'C001 예시사원이 없어요. 개발 DB에 employee_demo_seed.sql을 먼저 적용하세요.');
    END IF;

    MERGE INTO work_pattern p
    USING (
        SELECT 'DEMO_ATTENDANCE' AS code, '예시 주간 근무' AS name, 1080 AS end_min, 720 AS break_start, 60 AS break_min, 480 AS daily_min FROM dual
        UNION ALL
        SELECT 'DEMO_ATTENDANCE_PT', '예시 단시간 근무', 810, 720, 30, 240 FROM dual
    ) demo
    ON (p.enter_cd = 'C001' AND p.pattern_code = demo.code)
    WHEN NOT MATCHED THEN INSERT (
        enter_cd, pattern_code, pattern_name, work_start_min, work_end_min, break_start_min, break_minutes,
        day_types, daily_contract_minutes, weekly_contract_minutes
    ) VALUES ('C001', demo.code, demo.name, 540, demo.end_min, demo.break_start, demo.break_min,
        'WWWWWOH', demo.daily_min, demo.daily_min * 5);

    SELECT pattern_id INTO v_pattern_id FROM work_pattern WHERE enter_cd = 'C001' AND pattern_code = 'DEMO_ATTENDANCE';
    SELECT pattern_id INTO v_part_time_pattern_id FROM work_pattern WHERE enter_cd = 'C001' AND pattern_code = 'DEMO_ATTENDANCE_PT';

    FOR emp IN (
        SELECT e.emp_id, e.employment_type_code, e.retire_date, GREATEST(e.hire_date, v_year_start) AS first_day,
               LEAST(NVL(e.retire_date, v_today - 1), v_today - 1) AS last_day
          FROM employee e
          JOIN org_dept d ON d.enter_cd = e.enter_cd AND d.dept_id = e.current_dept_id
         WHERE e.enter_cd = 'C001'
           AND REGEXP_LIKE(e.emp_name, '^예시사원[0-9][0-9]$')
           AND e.address LIKE '가상시 %'
           AND SUBSTR(d.dept_code, 1, 5) = 'DEMO_'
           AND e.hire_date < v_today
           AND (e.retire_date IS NULL OR e.retire_date >= v_year_start)
    ) LOOP
        -- 올해와 겹치는 기존 배정이 없는 예시사원에만 유한 기간의 예시 근무유형을 배정한다.
        INSERT INTO emp_work_pattern (enter_cd, emp_id, pattern_id, valid_from, valid_to, assign_reason, created_by)
        SELECT 'C001', emp.emp_id,
               CASE WHEN emp.employment_type_code = 'PART_TIME' THEN v_part_time_pattern_id ELSE v_pattern_id END,
               emp.first_day, LEAST(v_year_end, NVL(emp.retire_date + 1, v_year_end)),
               '근태 마감 시연', 'attendance-demo-seed'
          FROM dual
         WHERE NOT EXISTS (
             SELECT 1 FROM emp_work_pattern a
              WHERE a.enter_cd = 'C001' AND a.emp_id = emp.emp_id AND a.valid_from < v_year_end
                AND (a.valid_to IS NULL OR a.valid_to > emp.first_day)
         )
           AND NOT EXISTS (
             SELECT 1 FROM work_period w
              WHERE w.enter_cd = 'C001' AND w.period_kind = 'ATTENDANCE_MONTH'
                AND SUBSTR(w.period_month, 1, 4) = TO_CHAR(v_year_start, 'YYYY') AND w.stage = 'CLOSED'
         );

        INSERT INTO attendance_punch (enter_cd, emp_id, punch_type, punched_at, work_date, source, created_by)
        WITH days AS (
            SELECT emp.first_day + LEVEL - 1 AS work_date FROM dual
            CONNECT BY LEVEL <= emp.last_day - emp.first_day + 1
        ), shifts AS (
            SELECT d.work_date, p.work_start_min, p.work_end_min,
                   MOD(ORA_HASH(TO_CHAR(d.work_date, 'YYYYMMDD') || ':' || emp.emp_id), 100) AS sample
              FROM days d
              JOIN emp_work_pattern a ON a.enter_cd = 'C001' AND a.emp_id = emp.emp_id
                   AND d.work_date >= a.valid_from AND (a.valid_to IS NULL OR d.work_date < a.valid_to)
              JOIN work_pattern p ON p.enter_cd = a.enter_cd AND p.pattern_id = a.pattern_id
             WHERE p.work_end_min > p.work_start_min
               AND d.work_date <= emp.last_day AND d.work_date - TRUNC(d.work_date, 'IW') < 5
               AND SUBSTR(p.day_types, d.work_date - TRUNC(d.work_date, 'IW') + 1, 1) = 'W'
               AND NOT EXISTS (SELECT 1 FROM holiday h WHERE h.enter_cd = 'C001' AND h.holiday_date = d.work_date)
               AND NOT EXISTS (SELECT 1 FROM attendance_punch punch
                   WHERE punch.enter_cd = 'C001' AND punch.emp_id = emp.emp_id AND punch.work_date = d.work_date)
               AND NOT EXISTS (SELECT 1 FROM work_period w
                   WHERE w.enter_cd = 'C001' AND w.period_kind = 'ATTENDANCE_MONTH'
                     AND w.period_month = TO_CHAR(d.work_date, 'YYYYMM') AND w.stage = 'CLOSED')
        )
        SELECT 'C001', emp.emp_id, punch.kind, CAST(s.work_date AS TIMESTAMP) + NUMTODSINTERVAL(
                   CASE WHEN punch.kind = 'IN' THEN s.work_start_min + CASE WHEN s.work_end_min - s.work_start_min > 60 AND s.sample < 8 THEN 10 ELSE 0 END
                        ELSE s.work_end_min - CASE WHEN s.work_end_min - s.work_start_min > 60 AND s.sample BETWEEN 8 AND 20
                                                  THEN 15 + MOD(s.sample, 4) * 5 ELSE 0 END
                   END, 'MINUTE'),
               s.work_date, 'WEB', 'attendance-demo-seed'
          FROM shifts s
         CROSS JOIN (SELECT 'IN' AS kind FROM dual UNION ALL SELECT 'OUT' FROM dual) punch;
    END LOOP;
END;
/
COMMIT;
