-- #142 발령유형 처리방식(sys_type)과 유형별 발령 사유 규칙. 설계: docs/hr-appointment-design.md '처리방식·사유 규칙'
--
-- 근거 (이슈 #142 본문 기준, law.go.kr 원문은 이 실행에서 확인하지 못함)
--   - 근로기준법 제23조 제1항: 해고·휴직·정직·전직·감봉·그 밖의 징벌에 정당한 이유를 요구한다(사유를 적으라는 조항은 아님).
--   - 근로기준법 제27조: 해고 사유를 서면으로 통지해야 한다. 입사·승진·직책 임명·복직은 제23조 대상이 아니다.
--   → 사유 필수 여부를 발령코드별 규칙(hr_appt_type_rule)으로 정하고, 서비스가 검사한다. DB 는 "NULL 이거나 공백 아님"만 막는다.
--
-- 1. 발령유형 코드에 처리방식을 채운다. 기존 코드값과 같은 이름의 처리방식으로, PROMOTION 은 GRADE_CHANGE.
--    지금까지 화면에서 추가한 발령유형 코드는 발령에 쓸 수 없었으므로(enum 에 없는 코드는 거부) 기록만(RECORD_ONLY)으로 채운다.
-- 2. 휴직 기간 CHECK 는 appt_type_code = 'LEAVE' 로 고정되어 있어 지운다. 휴직 처리방식인지는 서비스가 검사하고,
--    DB 는 "둘 다 없거나, 둘 다 있고 종료 ≥ 시작"만 막는다.
-- 3. 시스템이 자동으로 만드는 발령(가족돌봄 휴직 승인의 휴직·복직 등)은 그 처리방식의 기본 코드(system_yn = 'Y')를 쓴다.
--    기존 7개 코드가 이미 기본 코드다(V037). 기록만(RECORD_ONLY)은 자동 발령이 없어 기본 코드를 두지 않는다.

-- 1) 처리방식
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_process;

UPDATE common_code
   SET process_type = CASE code
           WHEN 'HIRE' THEN 'HIRE'
           WHEN 'TRANSFER' THEN 'TRANSFER'
           WHEN 'PROMOTION' THEN 'GRADE_CHANGE'
           WHEN 'TITLE_CHANGE' THEN 'TITLE_CHANGE'
           WHEN 'LEAVE' THEN 'LEAVE'
           WHEN 'RETURN' THEN 'RETURN'
           WHEN 'RETIREMENT' THEN 'RETIREMENT'
           ELSE 'RECORD_ONLY' END
 WHERE group_code = 'APPOINTMENT_TYPE';

ALTER TABLE common_code ADD CONSTRAINT ck_common_code_process CHECK (
    (group_code = 'LEAVE_TYPE' AND process_type IN ('ANNUAL', 'STATUTORY', 'COMPANY', 'UNPAID'))
    OR (group_code = 'ATTENDANCE_TYPE' AND process_type IN ('BUSINESS_TRIP', 'OUTSIDE_WORK', 'REMOTE', 'EDUCATION'))
    OR (group_code = 'EMPLOYMENT_TYPE' AND process_type IN ('REGULAR', 'FIXED_TERM', 'PART_TIME', 'FIXED_TERM_PART_TIME'))
    OR (group_code = 'RETIREMENT_REASON' AND process_type IN ('VOLUNTARY', 'RECOMMENDED', 'RETIREMENT_AGE',
        'CONTRACT_END', 'DISMISSAL', 'TRANSFER', 'DEATH', 'OTHER'))
    OR (group_code = 'APPOINTMENT_TYPE' AND process_type IN ('HIRE', 'TRANSFER', 'GRADE_CHANGE', 'TITLE_CHANGE',
        'LEAVE', 'RETURN', 'RETIREMENT', 'RECORD_ONLY'))
    OR (group_code NOT IN ('LEAVE_TYPE', 'ATTENDANCE_TYPE', 'EMPLOYMENT_TYPE', 'RETIREMENT_REASON', 'APPOINTMENT_TYPE')
        AND process_type IS NULL));

COMMENT ON COLUMN common_code.process_type IS '처리방식(sys_type). 로직은 코드값이 아니라 이 값을 본다. 근태코드·고용형태·퇴직사유·발령유형 그룹만 값이 있다';

UPDATE common_code_group
   SET description = '인사발령 유형. 처리방식이 바꿀 항목을 정하고, 사유 필수 여부는 발령코드별 사유 규칙을 따른다'
 WHERE group_code = 'APPOINTMENT_TYPE';

-- 2) 발령 사유 NULL 허용, 휴직 기간 CHECK 를 처리방식과 무관한 형태로
ALTER TABLE hr_appointment MODIFY (reason NULL);
ALTER TABLE hr_appointment DROP CONSTRAINT ck_hr_appt_reason;
ALTER TABLE hr_appointment ADD CONSTRAINT ck_hr_appt_reason CHECK (reason IS NULL OR TRIM(reason) IS NOT NULL);
ALTER TABLE hr_appointment DROP CONSTRAINT ck_hr_appt_leave;
ALTER TABLE hr_appointment ADD CONSTRAINT ck_hr_appt_leave CHECK (
    (leave_start_date IS NULL AND leave_end_date IS NULL)
    OR (leave_start_date IS NOT NULL AND leave_end_date IS NOT NULL AND leave_end_date >= leave_start_date));
COMMENT ON COLUMN hr_appointment.reason IS '발령 사유. 필수 여부는 발령코드별 사유 규칙(hr_appt_type_rule)을 서비스가 검사한다';

-- 퇴직 발령의 퇴직사유(RETIREMENT_REASON 공통코드). 조건부 사유 규칙이 해고(DISMISSAL) 여부를 이 값의 처리방식으로 본다.
-- 퇴직 처리방식 발령에만 둔다(서비스 검사). 참조 목록: com.glassehr.code.CodeReferences
ALTER TABLE hr_appointment ADD (retire_reason_code VARCHAR2(30 CHAR));
COMMENT ON COLUMN hr_appointment.retire_reason_code IS '퇴직 발령의 퇴직사유 코드(RETIREMENT_REASON). 다른 처리방식 발령은 NULL';

-- 3) 발령코드별 사유 규칙. 행이 없으면 처리방식 기본값(com.glassehr.code.CodeSysTypes.AppointmentType)을 쓴다.
--    코드를 지울 때 규칙 행도 함께 지운다(CommonCodeService). 그래서 common_code 로의 FK 는 두지 않는다.
--    JPA 엔티티: com.glassehr.code.AppointmentTypeRule (ddl-auto: validate)
CREATE TABLE hr_appt_type_rule (
    enter_cd     VARCHAR2(10 CHAR)   NOT NULL,
    -- 발령유형 공통코드(APPOINTMENT_TYPE) 코드값
    code         VARCHAR2(30 CHAR)   NOT NULL,
    -- REQUIRED(필수)·OPTIONAL(선택)·CONDITIONAL(직급 하향·직책 해제·해고 퇴직일 때만 필수)
    reason_rule  VARCHAR2(20 CHAR)   NOT NULL,
    -- 사유란 옆에 보일 근거 문구(예: 근로기준법 제23조 제1항). NULL 이면 표시하지 않는다
    law_ref      VARCHAR2(200 CHAR),
    updated_at   TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_hr_appt_type_rule PRIMARY KEY (enter_cd, code),
    CONSTRAINT fk_hr_appt_type_rule_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_hr_appt_type_rule_enter
        CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_hr_appt_type_rule_reason CHECK (reason_rule IN ('REQUIRED', 'OPTIONAL', 'CONDITIONAL')),
    CONSTRAINT ck_hr_appt_type_rule_law CHECK (law_ref IS NULL OR TRIM(law_ref) IS NOT NULL)
);

COMMENT ON TABLE hr_appt_type_rule IS '발령코드별 사유 규칙(#142). 행이 없으면 처리방식 기본값';
