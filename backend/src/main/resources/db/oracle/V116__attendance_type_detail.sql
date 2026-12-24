-- V116 (#373): 근태 구분(ATTENDANCE_TYPE) 처리방식을 '이름 목록'에서 '코드별 동작 속성'으로 바꾼다.
-- 법령 수치 없음(회사 운영 속성). 설계: docs/attendance-code-design.md 의 근태 구분 절.
--
-- 1. 근무 인정 구분의 처리방식 BUSINESS_TRIP·OUTSIDE_WORK·REMOTE·EDUCATION 을 WORK(코드 속성대로) 하나로 합친다.
--    결근·지각·조퇴·외출(근태 예외 신청 #286, V103)은 그대로다. 목록은
--    com.glassehr.code.AttendanceCodeService.PROCESS_TYPES 와 같아야 한다. 다른 그룹 목록은 V103 그대로.
-- 2. attendance_type_detail: 근태 구분(WORK) 코드별 속성. 코드(common_code)와 1:1, 코드를 지울 때 함께 지운다.
--    work_recognition  SCHEDULE(근무일정대로 인정·간주) / RECORD(출퇴근 기록대로) / NONE(근무로 보지 않음)
--    unit_*_yn         사용 단위(종일·반일·시간(시작·끝)). 하나 이상.
--    record_exempt_yn  출퇴근 기록 면제(미출근·퇴근 누락으로 표시하지 않음)
--    approval_required_yn·proof_required_yn·place_required_yn  신청·결재 / 증빙 / 장소(출장지 등) 입력 필요
--    display_name      근태 현황·근태표 칸에 보일 이름(NULL = 코드명)
-- 3. 기존 코드의 기본 속성은 옛 처리방식별로 넣는다(회사가 같은 처리방식으로 더한 코드 포함):
--    출장 = 간주·종일/반일·기록 면제, 외근 = 기록대로·시간, 재택 = 기록대로·종일, 교육 = 간주·종일/시간.
-- 4. 기본 예시 코드(삭제 가능, 사용 안 함): 파견·시차출근·당직·숙직. 당직·숙직은 '근무로 보지 않음'
--    (근로시간 인정 여부는 회사가 코드 속성으로 정한다).
-- 5. 훈련(예비군·민방위)·공민권 행사·건강검진은 휴가 종류(회사 약정휴가=공가)와 근태 구분(근무 인정) 양쪽에
--    같은 코드값·이름으로 '사용 안 함' 예시를 넣는다. 회사가 한쪽을 켠다(양쪽을 켜면 화면이 경고한다).
--    근거 조문은 원문 확인 전이라 설명에 적지 않는다.
-- 이미 같은 코드값을 회사가 만들어 두었으면 건너뛴다. 정규식에 중괄호를 쓰지 않는다(V006).

-- 1) 기존 근무 인정 코드의 속성(옛 처리방식 기준) — 처리방식을 바꾸기 전에 넣는다
CREATE TABLE attendance_type_detail (
    enter_cd              VARCHAR2(10 CHAR)  NOT NULL,
    group_code            VARCHAR2(30 CHAR)  DEFAULT 'ATTENDANCE_TYPE' NOT NULL,
    code                  VARCHAR2(30 CHAR)  NOT NULL,
    work_recognition      VARCHAR2(10 CHAR)  NOT NULL,
    unit_day_yn           VARCHAR2(1 CHAR)   DEFAULT 'Y' NOT NULL,
    unit_half_day_yn      VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    unit_hour_yn          VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    record_exempt_yn      VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    approval_required_yn  VARCHAR2(1 CHAR)   DEFAULT 'Y' NOT NULL,
    proof_required_yn     VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    place_required_yn     VARCHAR2(1 CHAR)   DEFAULT 'N' NOT NULL,
    display_name          VARCHAR2(50 CHAR),
    created_at            TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    updated_at            TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT pk_attendance_type_detail PRIMARY KEY (enter_cd, code),
    CONSTRAINT fk_att_type_detail_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_att_type_detail_code FOREIGN KEY (enter_cd, group_code, code)
        REFERENCES common_code (enter_cd, group_code, code),
    CONSTRAINT ck_att_type_detail_enter
        CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_att_type_detail_group CHECK (group_code = 'ATTENDANCE_TYPE'),
    CONSTRAINT ck_att_type_detail_recog CHECK (work_recognition IN ('SCHEDULE', 'RECORD', 'NONE')),
    CONSTRAINT ck_att_type_detail_yn CHECK (unit_day_yn IN ('Y', 'N') AND unit_half_day_yn IN ('Y', 'N')
        AND unit_hour_yn IN ('Y', 'N') AND record_exempt_yn IN ('Y', 'N') AND approval_required_yn IN ('Y', 'N')
        AND proof_required_yn IN ('Y', 'N') AND place_required_yn IN ('Y', 'N')),
    CONSTRAINT ck_att_type_detail_unit
        CHECK (unit_day_yn = 'Y' OR unit_half_day_yn = 'Y' OR unit_hour_yn = 'Y')
);

INSERT INTO attendance_type_detail (enter_cd, code, work_recognition, unit_day_yn, unit_half_day_yn, unit_hour_yn, record_exempt_yn, approval_required_yn, proof_required_yn, place_required_yn, display_name)
    SELECT enter_cd, code, 'SCHEDULE', 'Y', 'Y', 'N', 'Y', 'Y', 'N', 'Y', '출장'
      FROM common_code WHERE group_code = 'ATTENDANCE_TYPE' AND process_type = 'BUSINESS_TRIP';
INSERT INTO attendance_type_detail (enter_cd, code, work_recognition, unit_day_yn, unit_half_day_yn, unit_hour_yn, record_exempt_yn, approval_required_yn, proof_required_yn, place_required_yn, display_name)
    SELECT enter_cd, code, 'RECORD', 'N', 'N', 'Y', 'N', 'Y', 'N', 'Y', '외근'
      FROM common_code WHERE group_code = 'ATTENDANCE_TYPE' AND process_type = 'OUTSIDE_WORK';
INSERT INTO attendance_type_detail (enter_cd, code, work_recognition, unit_day_yn, unit_half_day_yn, unit_hour_yn, record_exempt_yn, approval_required_yn, proof_required_yn, place_required_yn, display_name)
    SELECT enter_cd, code, 'RECORD', 'Y', 'N', 'N', 'N', 'Y', 'N', 'N', '재택'
      FROM common_code WHERE group_code = 'ATTENDANCE_TYPE' AND process_type = 'REMOTE';
INSERT INTO attendance_type_detail (enter_cd, code, work_recognition, unit_day_yn, unit_half_day_yn, unit_hour_yn, record_exempt_yn, approval_required_yn, proof_required_yn, place_required_yn, display_name)
    SELECT enter_cd, code, 'SCHEDULE', 'Y', 'N', 'Y', 'N', 'Y', 'N', 'N', '교육'
      FROM common_code WHERE group_code = 'ATTENDANCE_TYPE' AND process_type = 'EDUCATION';

-- 2) 처리방식 CHECK(V103 목록에서 ATTENDANCE_TYPE 의 근무 인정 4개 → WORK)
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_process;
UPDATE common_code SET process_type = 'WORK'
 WHERE group_code = 'ATTENDANCE_TYPE' AND process_type IN ('BUSINESS_TRIP', 'OUTSIDE_WORK', 'REMOTE', 'EDUCATION');
ALTER TABLE common_code ADD CONSTRAINT ck_common_code_process CHECK (
    (group_code = 'LEAVE_TYPE' AND process_type IN ('ANNUAL', 'STATUTORY', 'COMPANY', 'UNPAID'))
    OR (group_code = 'ATTENDANCE_TYPE' AND process_type IN ('WORK', 'ABSENT', 'LATE', 'EARLY_LEAVE', 'OUTING'))
    OR (group_code = 'EMPLOYMENT_TYPE' AND process_type IN ('REGULAR', 'FIXED_TERM', 'PART_TIME', 'FIXED_TERM_PART_TIME'))
    OR (group_code = 'RETIREMENT_REASON' AND process_type IN ('VOLUNTARY', 'RECOMMENDED', 'RETIREMENT_AGE',
        'CONTRACT_END', 'DISMISSAL', 'TRANSFER', 'DEATH', 'OTHER'))
    OR (group_code = 'APPOINTMENT_TYPE' AND process_type IN ('HIRE', 'TRANSFER', 'GRADE_CHANGE', 'TITLE_CHANGE',
        'LEAVE', 'RETURN', 'RETIREMENT', 'RECORD_ONLY'))
    OR (group_code = 'LEAVE_OF_ABSENCE_TYPE' AND process_type IN ('WORK_INJURY', 'PARENTAL_LEAVE', 'PERSONAL', 'OTHER'))
    OR (group_code NOT IN ('LEAVE_TYPE', 'ATTENDANCE_TYPE', 'EMPLOYMENT_TYPE', 'RETIREMENT_REASON', 'APPOINTMENT_TYPE',
        'LEAVE_OF_ABSENCE_TYPE') AND process_type IS NULL));

UPDATE common_code_group
   SET description = '출장·외근·재택·교육 등 근무 인정 구분(코드별 속성)과 결근·지각·조퇴·외출 예외 신청 구분. 근태관리 > 근태코드 관리에서 편집'
 WHERE group_code = 'ATTENDANCE_TYPE';

-- 3) 근태 구분 예시 코드(사용 안 함, 삭제 가능)
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'DISPATCH', '파견', '예시 코드(회사가 켜서 써요)', 50, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'DISPATCH');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'FLEX_START', '시차출근', '예시 코드(회사가 켜서 써요)', 60, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'FLEX_START');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'DAY_DUTY', '당직', '예시 코드. 근로시간 인정 여부는 근무 인정 방식으로 회사가 정해요', 70, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'DAY_DUTY');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'NIGHT_DUTY', '숙직', '예시 코드. 근로시간 인정 여부는 근무 인정 방식으로 회사가 정해요', 80, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'NIGHT_DUTY');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'MILITARY_TRAINING', '훈련(예비군·민방위)', '휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요', 90, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'MILITARY_TRAINING');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'CIVIC_DUTY', '공민권 행사', '휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요', 91, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'CIVIC_DUTY');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'HEALTH_CHECKUP', '건강검진', '휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요', 92, 'N', 'N', 'WORK' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'HEALTH_CHECKUP');

-- 예시 코드 속성(이 스크립트가 넣은 코드만: 처리방식 WORK 이고 속성이 아직 없는 행)
INSERT INTO attendance_type_detail (enter_cd, code, work_recognition, unit_day_yn, unit_half_day_yn, unit_hour_yn, record_exempt_yn, approval_required_yn, proof_required_yn, place_required_yn, display_name)
    SELECT c.enter_cd, c.code,
           CASE c.code WHEN 'DISPATCH' THEN 'SCHEDULE' WHEN 'FLEX_START' THEN 'RECORD' WHEN 'DAY_DUTY' THEN 'NONE'
                       WHEN 'NIGHT_DUTY' THEN 'NONE' ELSE 'SCHEDULE' END,
           CASE c.code WHEN 'DAY_DUTY' THEN 'N' ELSE 'Y' END,
           CASE WHEN c.code IN ('MILITARY_TRAINING', 'CIVIC_DUTY', 'HEALTH_CHECKUP') THEN 'Y' ELSE 'N' END,
           CASE WHEN c.code IN ('DAY_DUTY', 'CIVIC_DUTY', 'HEALTH_CHECKUP') THEN 'Y' ELSE 'N' END,
           CASE WHEN c.code IN ('DISPATCH', 'MILITARY_TRAINING', 'CIVIC_DUTY', 'HEALTH_CHECKUP') THEN 'Y' ELSE 'N' END,
           'Y',
           CASE WHEN c.code IN ('MILITARY_TRAINING', 'HEALTH_CHECKUP') THEN 'Y' ELSE 'N' END,
           CASE WHEN c.code = 'DISPATCH' THEN 'Y' ELSE 'N' END,
           CASE c.code WHEN 'DISPATCH' THEN '파견' WHEN 'FLEX_START' THEN '시차' WHEN 'DAY_DUTY' THEN '당직'
                       WHEN 'NIGHT_DUTY' THEN '숙직' WHEN 'MILITARY_TRAINING' THEN '훈련' WHEN 'CIVIC_DUTY' THEN '공민권'
                       ELSE '검진' END
      FROM common_code c
     WHERE c.group_code = 'ATTENDANCE_TYPE' AND c.process_type = 'WORK'
       AND c.code IN ('DISPATCH', 'FLEX_START', 'DAY_DUTY', 'NIGHT_DUTY', 'MILITARY_TRAINING', 'CIVIC_DUTY', 'HEALTH_CHECKUP')
       AND NOT EXISTS (SELECT 1 FROM attendance_type_detail d WHERE d.enter_cd = c.enter_cd AND d.code = c.code);

-- 4) 휴가 종류(공가) 쪽 예시 — 회사 약정휴가, 사용 안 함. 유급 여부는 휴가 종류의 유급 속성으로 회사가 정한다.
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_TYPE', 'MILITARY_TRAINING', '훈련(예비군·민방위)', '공가 예시. 휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요', 140, 'N', 'N', 'COMPANY' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'LEAVE_TYPE' AND c.code = 'MILITARY_TRAINING');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_TYPE', 'CIVIC_DUTY', '공민권 행사', '공가 예시. 휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요', 150, 'N', 'N', 'COMPANY' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'LEAVE_TYPE' AND c.code = 'CIVIC_DUTY');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'LEAVE_TYPE', 'HEALTH_CHECKUP', '건강검진', '공가 예시. 휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요', 160, 'N', 'N', 'COMPANY' FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'LEAVE_TYPE' AND c.code = 'HEALTH_CHECKUP');
INSERT INTO attendance_leave_type (enter_cd, code, unit_day_yn, unit_half_day_yn, unit_hour_yn, paid_yn, proof_required_yn, annual_limit_days, gender_limit, legal_basis)
    SELECT c.enter_cd, c.code, 'Y', CASE WHEN c.code = 'MILITARY_TRAINING' THEN 'N' ELSE 'Y' END,
           CASE WHEN c.code = 'MILITARY_TRAINING' THEN 'N' ELSE 'Y' END, 'Y',
           CASE WHEN c.code = 'CIVIC_DUTY' THEN 'N' ELSE 'Y' END, NULL, NULL, NULL
      FROM common_code c
     WHERE c.group_code = 'LEAVE_TYPE' AND c.process_type = 'COMPANY'
       AND c.code IN ('MILITARY_TRAINING', 'CIVIC_DUTY', 'HEALTH_CHECKUP')
       AND NOT EXISTS (SELECT 1 FROM attendance_leave_type d WHERE d.enter_cd = c.enter_cd AND d.code = c.code);
