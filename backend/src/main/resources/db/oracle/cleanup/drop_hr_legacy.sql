-- 예전 Node 서버(server/, #82에서 삭제)가 쓰던 HR_ 테이블 13개를 지우는 일회성 정리 스크립트. 마이그레이션 파일이 아니다.
-- 사람이 확인한 뒤 직접 실행한다. 루프·CI·배포 스크립트는 이 파일을 실행하지 않는다.
--
-- ⚠️ 실행 전에 반드시 백업한다. 지운 테이블은 PURGE 로 휴지통에도 남지 않는다.
--   예(Data Pump, DBA 또는 스키마 소유자):
--     expdp glass_ehr/<비밀번호>@localhost:1521/FREEPDB1 DIRECTORY=DATA_PUMP_DIR DUMPFILE=hr_legacy_%U.dmp LOGFILE=hr_legacy_exp.log \
--       TABLES=HR_DEPTS,HR_EMPLOYEES,HR_SESSIONS,HR_ATTENDANCE,HR_APPROVALS,HR_APPROVAL_STEPS,HR_LEAVES,HR_PAYSLIPS,HR_PAYSLIP_ITEMS,HR_THREADS,HR_MESSAGES,HR_NOTICES,HR_EVENTS
--   백업 파일을 보관한 뒤 실행한다. 운영 DB라면 보관 기간·폐기 절차를 개인정보 처리 기준(docs/auth-design.md)에 맞춘다.
--
-- ⚠️ Spring 백엔드에도 소문자 hr_ 로 시작하는 테이블(hr_appointment, hr_appointment_cancel, hr_appt_type_rule,
--    hr_leave_attendance_rule 등)이 있다. 'HR_%' 패턴으로 지우지 말고 아래 목록의 13개만 지운다.
--    (HrLegacyCleanupScriptTest 가 이 목록이 Node 테이블 13개와 같고 마이그레이션이 만든 테이블과 겹치지 않는지 검사한다.)
--
-- 사용법(SQL*Plus/SQLcl, 스키마 소유자로):
--   @backend/src/main/resources/db/oracle/cleanup/drop_hr_legacy.sql
-- 이미 없는 테이블은 건너뛴다(ORA-00942 무시). 다시 실행해도 된다.

-- 1) 지우기 전 확인: 남아 있는 Node 테이블과 행 수를 본다.
SELECT table_name, num_rows
  FROM user_tables
 WHERE table_name IN ('HR_DEPTS', 'HR_EMPLOYEES', 'HR_SESSIONS', 'HR_ATTENDANCE', 'HR_APPROVALS',
                      'HR_APPROVAL_STEPS', 'HR_LEAVES', 'HR_PAYSLIPS', 'HR_PAYSLIP_ITEMS', 'HR_THREADS',
                      'HR_MESSAGES', 'HR_NOTICES', 'HR_EVENTS')
 ORDER BY table_name;

-- 2) 자식 테이블부터 지운다(외래키 순서). CASCADE CONSTRAINTS 는 이 13개 사이의 외래키만 함께 지운다.
BEGIN
  FOR t IN (SELECT column_value AS name FROM TABLE(sys.odcivarchar2list(
              'HR_SESSIONS', 'HR_MESSAGES', 'HR_THREADS', 'HR_PAYSLIP_ITEMS', 'HR_PAYSLIPS',
              'HR_APPROVAL_STEPS', 'HR_LEAVES', 'HR_APPROVALS', 'HR_ATTENDANCE',
              'HR_EVENTS', 'HR_NOTICES', 'HR_EMPLOYEES', 'HR_DEPTS'))) LOOP
    BEGIN
      EXECUTE IMMEDIATE 'DROP TABLE ' || t.name || ' CASCADE CONSTRAINTS PURGE';
      DBMS_OUTPUT.PUT_LINE('dropped ' || t.name);
    EXCEPTION
      WHEN OTHERS THEN
        IF SQLCODE = -942 THEN
          DBMS_OUTPUT.PUT_LINE('skip (없음) ' || t.name);
        ELSE
          RAISE;
        END IF;
    END;
  END LOOP;
END;
/

-- 3) 지운 뒤 확인: 아무 행도 나오지 않아야 한다.
SELECT table_name
  FROM user_tables
 WHERE table_name IN ('HR_DEPTS', 'HR_EMPLOYEES', 'HR_SESSIONS', 'HR_ATTENDANCE', 'HR_APPROVALS',
                      'HR_APPROVAL_STEPS', 'HR_LEAVES', 'HR_PAYSLIPS', 'HR_PAYSLIP_ITEMS', 'HR_THREADS',
                      'HR_MESSAGES', 'HR_NOTICES', 'HR_EVENTS');
