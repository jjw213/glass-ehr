-- V078 (#115): 휴직 유형 공통코드(LEAVE_OF_ABSENCE_TYPE)와 휴직 발령의 휴직 유형.
--
-- 근거: 근로기준법 제60조 제6항 — 연차 출근율을 셀 때 출근한 것으로 보는 기간(제1호 업무상 부상·질병 휴업,
--       제2호 임신 중 여성의 휴가(출산전후휴가), 제3호 육아휴직). 각 호 구분은 tests/legal-fixtures/annual-leave.csv
--       (2026-11-19 검증, law.go.kr 링크 포함)를 따른다. 남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조 육아휴직.
--
-- 1. 휴직 유형 그룹: 처리방식(process_type)은 서버 고정 4종(com.glassehr.code.CodeSysTypes.LeaveOfAbsenceType).
--    WORK_INJURY(업무상 재해 휴업)·PARENTAL_LEAVE(육아휴직)·PERSONAL(개인 사유 휴직)·OTHER(그 밖의 휴직).
--    관리자는 같은 처리방식의 코드를 더 만들 수 있다. 기본 코드 4개는 system_yn='Y'(가족돌봄·육아휴직 승인의 자동 발령이 쓴다).
--    출근 간주·소정근로일 제외 여부는 프로그램 코드에 두지 않고 법인별 규칙 테이블 hr_leave_attendance_rule 이
--    처리방식마다 정한다(아래 5). 관리자가 만든 코드는 같은 처리방식의 규칙을 따른다.
-- 2. hr_appointment.leave_type_code: 휴직 기간이 있는 발령(휴직 처리방식, 그 취소 발령 포함)에만 값이 있다.
-- 3. 기존 휴직 발령: 육아휴직 신청(family_leave_request.leave_kind = 'PARENTAL_LEAVE')이 만든 휴직 발령과 그 취소 발령은
--    PARENTAL_LEAVE, 나머지(가족돌봄휴직·직접 등록한 휴직)는 사유를 알 수 없어 OTHER 로 채운다. 담당자가 확인해 새 발령으로 고친다.
-- 정규식에 중괄호를 쓰지 않는다(V006).

-- 1) 처리방식 CHECK 에 새 그룹 추가(V053 의 목록 + LEAVE_OF_ABSENCE_TYPE)
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_process;
ALTER TABLE common_code ADD CONSTRAINT ck_common_code_process CHECK (
    (group_code = 'LEAVE_TYPE' AND process_type IN ('ANNUAL', 'STATUTORY', 'COMPANY', 'UNPAID'))
    OR (group_code = 'ATTENDANCE_TYPE' AND process_type IN ('BUSINESS_TRIP', 'OUTSIDE_WORK', 'REMOTE', 'EDUCATION'))
    OR (group_code = 'EMPLOYMENT_TYPE' AND process_type IN ('REGULAR', 'FIXED_TERM', 'PART_TIME', 'FIXED_TERM_PART_TIME'))
    OR (group_code = 'RETIREMENT_REASON' AND process_type IN ('VOLUNTARY', 'RECOMMENDED', 'RETIREMENT_AGE',
        'CONTRACT_END', 'DISMISSAL', 'TRANSFER', 'DEATH', 'OTHER'))
    OR (group_code = 'APPOINTMENT_TYPE' AND process_type IN ('HIRE', 'TRANSFER', 'GRADE_CHANGE', 'TITLE_CHANGE',
        'LEAVE', 'RETURN', 'RETIREMENT', 'RECORD_ONLY'))
    OR (group_code = 'LEAVE_OF_ABSENCE_TYPE' AND process_type IN ('WORK_INJURY', 'PARENTAL_LEAVE', 'PERSONAL', 'OTHER'))
    OR (group_code NOT IN ('LEAVE_TYPE', 'ATTENDANCE_TYPE', 'EMPLOYMENT_TYPE', 'RETIREMENT_REASON', 'APPOINTMENT_TYPE',
        'LEAVE_OF_ABSENCE_TYPE') AND process_type IS NULL));

-- 2) 휴직 발령의 휴직 유형 컬럼
ALTER TABLE hr_appointment ADD (leave_type_code VARCHAR2(30 CHAR));
COMMENT ON COLUMN hr_appointment.leave_type_code IS '휴직 유형 코드(LEAVE_OF_ABSENCE_TYPE). 휴직 기간이 있는 발령에만 있다(#115)';

-- 3) 그룹·기본 코드(모든 법인)
INSERT INTO common_code_group (enter_cd, group_code, group_name, description, sort_order, system_yn)
    SELECT enter_cd, 'LEAVE_OF_ABSENCE_TYPE', '휴직 유형', '휴직 발령의 유형. 연차 출근율에서 출근 간주·소정근로일 제외 처리는 휴직 유형 규칙을 따른다', 90, 'Y' FROM enter_company;

INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_OF_ABSENCE_TYPE', 'WORK_INJURY', '업무상 재해 휴업', '업무상 부상·질병으로 휴업한 기간(근로기준법 제60조 제6항 제1호)', 10, 'Y', 'WORK_INJURY' FROM enter_company;
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_OF_ABSENCE_TYPE', 'PARENTAL_LEAVE', '육아휴직', '남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조(근로기준법 제60조 제6항 제3호)', 20, 'Y', 'PARENTAL_LEAVE' FROM enter_company;
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_OF_ABSENCE_TYPE', 'PERSONAL', '개인 사유 휴직', '근로자 개인 사정으로 회사 승인을 받은 휴직', 30, 'Y', 'PERSONAL' FROM enter_company;
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_OF_ABSENCE_TYPE', 'OTHER', '그 밖의 휴직', '가족돌봄휴직 등 위에 없는 휴직', 40, 'Y', 'OTHER' FROM enter_company;

-- 4) 기존 휴직 발령 채우기
UPDATE hr_appointment a
   SET leave_type_code = CASE
           WHEN EXISTS (SELECT 1 FROM family_leave_request f
                         WHERE f.enter_cd = a.enter_cd AND f.leave_kind = 'PARENTAL_LEAVE'
                           AND (f.leave_appt_id = a.appt_id
                                OR f.leave_appt_id IN (SELECT c.original_appt_id FROM hr_appointment_cancel c
                                                        WHERE c.enter_cd = a.enter_cd AND c.cancel_appt_id = a.appt_id)))
           THEN 'PARENTAL_LEAVE' ELSE 'OTHER' END
 WHERE leave_start_date IS NOT NULL;

ALTER TABLE hr_appointment ADD CONSTRAINT ck_hr_appt_leave_type CHECK (
    (leave_start_date IS NULL AND leave_type_code IS NULL)
    OR (leave_start_date IS NOT NULL AND leave_type_code IS NOT NULL));

-- 5) 휴직 유형 처리방식별 연차 출근율 처리 규칙(법인별)
--   attendance_treatment  DEEMED_ATTENDANCE  출근한 것으로 본다(근로기준법 제60조 제6항 각 호)
--                         EXCLUDED           소정근로일에서 뺀다(근로제공 의무가 정지된 기간, 고용노동부 연차 출근율 행정해석)
--   legal_basis           근거 문구
-- 출산전후휴가(제60조 제6항 제2호)는 휴직이 아니라 휴가라서 #36 이 같은 조회 인터페이스(LeavePeriodSource)로 공급한다.
CREATE TABLE hr_leave_attendance_rule (
    enter_cd              VARCHAR2(10 CHAR)   NOT NULL,
    process_type          VARCHAR2(30 CHAR)   NOT NULL,
    attendance_treatment  VARCHAR2(30 CHAR)   NOT NULL,
    legal_basis           VARCHAR2(300 CHAR),
    CONSTRAINT pk_hr_leave_attendance_rule PRIMARY KEY (enter_cd, process_type),
    CONSTRAINT fk_hr_leave_attendance_rule_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_hr_leave_attendance_rule_enter
        CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_hr_leave_attendance_rule_type CHECK (process_type IN ('WORK_INJURY', 'PARENTAL_LEAVE', 'PERSONAL', 'OTHER')),
    CONSTRAINT ck_hr_leave_attendance_rule_treat CHECK (attendance_treatment IN ('DEEMED_ATTENDANCE', 'EXCLUDED'))
);
COMMENT ON TABLE hr_leave_attendance_rule IS '휴직 유형 처리방식별 연차 출근율 처리(출근 간주/소정근로일 제외, #115)';

INSERT INTO hr_leave_attendance_rule (enter_cd, process_type, attendance_treatment, legal_basis)
    SELECT enter_cd, 'WORK_INJURY', 'DEEMED_ATTENDANCE', '근로기준법 제60조 제6항 제1호' FROM enter_company;
INSERT INTO hr_leave_attendance_rule (enter_cd, process_type, attendance_treatment, legal_basis)
    SELECT enter_cd, 'PARENTAL_LEAVE', 'DEEMED_ATTENDANCE', '근로기준법 제60조 제6항 제3호' FROM enter_company;
INSERT INTO hr_leave_attendance_rule (enter_cd, process_type, attendance_treatment, legal_basis)
    SELECT enter_cd, 'PERSONAL', 'EXCLUDED', '근로제공 의무가 정지된 기간(고용노동부 행정해석)' FROM enter_company;
INSERT INTO hr_leave_attendance_rule (enter_cd, process_type, attendance_treatment, legal_basis)
    SELECT enter_cd, 'OTHER', 'EXCLUDED', '근로제공 의무가 정지된 기간(고용노동부 행정해석)' FROM enter_company;
