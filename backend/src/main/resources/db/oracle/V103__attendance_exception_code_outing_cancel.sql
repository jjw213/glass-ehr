-- V103 (#286): 근태 예외 신청을 근태코드 처리방식으로 옮기고, 외출·관리자 대리 등록·승인 후 취소 결재를 더한다.
-- 저장소 주인 결정 2026-12-22(이슈 #286 답변 2번). 법령 수치 없음(회사 운영 신청).
--
-- 1. 근태 구분(ATTENDANCE_TYPE) 처리방식에 ABSENT(결근)·LATE(지각)·EARLY_LEAVE(조퇴)·OUTING(외출)을 더한다.
--    로직은 코드값이 아니라 처리방식을 본다. 회사는 같은 처리방식의 코드를 더 만들거나 이름을 바꿀 수 있다.
--    기본 코드 4개(코드값 = 처리방식)는 system_yn='Y'(삭제·처리방식 변경 불가). 목록은
--    com.glassehr.code.AttendanceCodeService.PROCESS_TYPES 와 같아야 한다. 다른 그룹 목록은 V078 그대로.
-- 2. attendance_exception_request
--    exception_code      신청한 근태코드(ATTENDANCE_TYPE). 기존 행은 기본 코드값(= exception_kind)으로 채운다.
--    exception_kind      신청 당시 코드의 처리방식(OUTING 추가). 코드 처리방식이 나중에 바뀌어도 신청은 그대로다.
--    outing_start_min    외출 시작·끝(근무일 0시부터 분). 각 시각이 다음 날이면 1440 이상. 외출만 값이 있다.
--    outing_end_min
--    registered_by       관리자 대리 등록이면 등록한 계정 아이디(본인 신청은 NULL).
--    status CANCELED     승인된 신청을 취소 결재로 없앤 상태.
-- 3. attendance_exception_cancel: 승인된 신청의 취소 요청. 공통 결재(request_type = 'ATTENDANCE_EXCEPTION_CANCEL')로
--    승인되면 원 신청을 CANCELED 로 바꾸고 그 주 집계를 다시 계산한다. 반려·회수되면 다시 요청할 수 있다.
-- 정규식에 중괄호를 쓰지 않는다(V006).

-- 1) 처리방식 CHECK(V078 목록 + ATTENDANCE_TYPE 의 예외 처리방식)
ALTER TABLE common_code DROP CONSTRAINT ck_common_code_process;
ALTER TABLE common_code ADD CONSTRAINT ck_common_code_process CHECK (
    (group_code = 'LEAVE_TYPE' AND process_type IN ('ANNUAL', 'STATUTORY', 'COMPANY', 'UNPAID'))
    OR (group_code = 'ATTENDANCE_TYPE' AND process_type IN ('BUSINESS_TRIP', 'OUTSIDE_WORK', 'REMOTE', 'EDUCATION',
        'ABSENT', 'LATE', 'EARLY_LEAVE', 'OUTING'))
    OR (group_code = 'EMPLOYMENT_TYPE' AND process_type IN ('REGULAR', 'FIXED_TERM', 'PART_TIME', 'FIXED_TERM_PART_TIME'))
    OR (group_code = 'RETIREMENT_REASON' AND process_type IN ('VOLUNTARY', 'RECOMMENDED', 'RETIREMENT_AGE',
        'CONTRACT_END', 'DISMISSAL', 'TRANSFER', 'DEATH', 'OTHER'))
    OR (group_code = 'APPOINTMENT_TYPE' AND process_type IN ('HIRE', 'TRANSFER', 'GRADE_CHANGE', 'TITLE_CHANGE',
        'LEAVE', 'RETURN', 'RETIREMENT', 'RECORD_ONLY'))
    OR (group_code = 'LEAVE_OF_ABSENCE_TYPE' AND process_type IN ('WORK_INJURY', 'PARENTAL_LEAVE', 'PERSONAL', 'OTHER'))
    OR (group_code NOT IN ('LEAVE_TYPE', 'ATTENDANCE_TYPE', 'EMPLOYMENT_TYPE', 'RETIREMENT_REASON', 'APPOINTMENT_TYPE',
        'LEAVE_OF_ABSENCE_TYPE') AND process_type IS NULL));

UPDATE common_code_group
   SET description = '출장·외근·재택·교육 등 근무로 인정되는 구분과 결근·지각·조퇴·외출 예외 신청 구분. 근태관리 > 근태코드 관리에서 편집'
 WHERE group_code = 'ATTENDANCE_TYPE';

-- 2) 기본 예외 코드(모든 법인). 이미 같은 코드값을 회사가 만들어 두었으면 건너뛴다.
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'ABSENT', '결근', '간주 실적에서 그날 근무일정 구간을 뺌(예외 신청)', 110, 'Y', 'Y', 'ABSENT'
      FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'ABSENT');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'LATE', '지각', '간주 실적에서 시업을 신청 분만큼 늦춤(예외 신청)', 120, 'Y', 'Y', 'LATE'
      FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'LATE');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'EARLY_LEAVE', '조퇴', '간주 실적에서 종업을 신청 분만큼 당김(예외 신청)', 130, 'Y', 'Y', 'EARLY_LEAVE'
      FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'EARLY_LEAVE');
INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order, use_yn, system_yn, process_type)
    SELECT enter_cd, 'ATTENDANCE_TYPE', 'OUTING', '외출', '간주 실적에서 외출 시각 구간을 뺌(예외 신청)', 140, 'Y', 'Y', 'OUTING'
      FROM enter_company e
     WHERE NOT EXISTS (SELECT 1 FROM common_code c WHERE c.enter_cd = e.enter_cd AND c.group_code = 'ATTENDANCE_TYPE' AND c.code = 'OUTING');

-- 3) 신청 테이블 열
ALTER TABLE attendance_exception_request ADD (
    exception_code    VARCHAR2(30 CHAR),
    outing_start_min  NUMBER(4),
    outing_end_min    NUMBER(4),
    registered_by     VARCHAR2(50 CHAR)
);

UPDATE attendance_exception_request SET exception_code = exception_kind;

ALTER TABLE attendance_exception_request MODIFY (exception_code NOT NULL);

ALTER TABLE attendance_exception_request DROP CONSTRAINT ck_att_exc_req_kind;
ALTER TABLE attendance_exception_request DROP CONSTRAINT ck_att_exc_req_minutes;
ALTER TABLE attendance_exception_request DROP CONSTRAINT ck_att_exc_req_status;
ALTER TABLE attendance_exception_request DROP CONSTRAINT ck_att_exc_req_decided;

ALTER TABLE attendance_exception_request ADD CONSTRAINT ck_att_exc_req_kind
    CHECK (exception_kind IN ('ABSENT', 'LATE', 'EARLY_LEAVE', 'OUTING'));
ALTER TABLE attendance_exception_request ADD CONSTRAINT ck_att_exc_req_minutes CHECK (
    (exception_kind IN ('ABSENT', 'OUTING') AND minutes IS NULL)
    OR (exception_kind IN ('LATE', 'EARLY_LEAVE') AND minutes BETWEEN 1 AND 1440));
ALTER TABLE attendance_exception_request ADD CONSTRAINT ck_att_exc_req_outing CHECK (
    (exception_kind <> 'OUTING' AND outing_start_min IS NULL AND outing_end_min IS NULL)
    OR (exception_kind = 'OUTING' AND outing_start_min IS NOT NULL AND outing_end_min IS NOT NULL
        AND outing_start_min BETWEEN 0 AND 2878 AND outing_end_min BETWEEN 1 AND 2879
        AND outing_end_min > outing_start_min AND outing_end_min - outing_start_min <= 1440));
ALTER TABLE attendance_exception_request ADD CONSTRAINT ck_att_exc_req_status
    CHECK (status IN ('IN_PROGRESS', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'CANCELED'));
ALTER TABLE attendance_exception_request ADD CONSTRAINT ck_att_exc_req_decided CHECK (
    (status = 'IN_PROGRESS' AND decided_at IS NULL) OR (status <> 'IN_PROGRESS' AND decided_at IS NOT NULL));

COMMENT ON COLUMN attendance_exception_request.exception_kind IS '신청 당시 근태코드 처리방식: ABSENT 결근 / LATE 지각 / EARLY_LEAVE 조퇴 / OUTING 외출';
COMMENT ON COLUMN attendance_exception_request.exception_code IS '신청한 근태코드(ATTENDANCE_TYPE, #286)';
COMMENT ON COLUMN attendance_exception_request.outing_start_min IS '외출 시작(근무일 0시부터 분, 다음 날이면 1440 이상, 외출만)';
COMMENT ON COLUMN attendance_exception_request.outing_end_min IS '외출 끝(근무일 0시부터 분, 다음 날이면 1440 이상, 외출만)';
COMMENT ON COLUMN attendance_exception_request.registered_by IS '관리자 대리 등록한 계정 아이디(본인 신청은 NULL)';

-- 4) 승인된 신청의 취소 요청
CREATE TABLE attendance_exception_cancel (
    enter_cd        VARCHAR2(10 CHAR)  NOT NULL,
    cancel_id       NUMBER(15)         GENERATED BY DEFAULT AS IDENTITY,
    request_id      NUMBER(15)         NOT NULL,
    reason          VARCHAR2(500 CHAR) NOT NULL,
    status          VARCHAR2(12 CHAR)  NOT NULL,
    requested_by    VARCHAR2(50 CHAR)  NOT NULL,
    requested_at    TIMESTAMP(6)       NOT NULL,
    decided_at      TIMESTAMP(6),

    CONSTRAINT pk_att_exc_cancel PRIMARY KEY (enter_cd, cancel_id),
    CONSTRAINT uq_att_exc_cancel_id UNIQUE (cancel_id),
    CONSTRAINT fk_att_exc_cancel_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_att_exc_cancel_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_att_exc_cancel_req FOREIGN KEY (enter_cd, request_id)
        REFERENCES attendance_exception_request (enter_cd, request_id),
    CONSTRAINT ck_att_exc_cancel_reason CHECK (TRIM(reason) IS NOT NULL),
    CONSTRAINT ck_att_exc_cancel_status CHECK (status IN ('IN_PROGRESS', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    CONSTRAINT ck_att_exc_cancel_decided CHECK ((status = 'IN_PROGRESS' AND decided_at IS NULL)
        OR (status <> 'IN_PROGRESS' AND decided_at IS NOT NULL))
);

CREATE INDEX ix_att_exc_cancel_req ON attendance_exception_cancel (enter_cd, request_id, status);

COMMENT ON TABLE attendance_exception_cancel IS '승인된 근태 예외 신청의 취소 요청(#286). 결재 승인 시 원 신청을 CANCELED 로 바꾼다';
COMMENT ON COLUMN attendance_exception_cancel.requested_by IS '취소를 요청한 계정 아이디(본인 또는 대리 등록 관리자)';
