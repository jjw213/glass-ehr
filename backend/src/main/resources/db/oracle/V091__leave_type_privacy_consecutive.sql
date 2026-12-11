-- #162 휴가 종류별 표시 이름·사유 공개 범위·연속 사용 일수·반반차 단위. 설계: docs/saas-design.md 5장, docs/leave-request-design.md
--   display_name          팀원(본인·결재선·인사담당자 밖)에게 보일 이름. NULL = 실제 종류 이름을 그대로 보인다.
--                         팀 휴가 현황·근태 현황(팀)·CSV·슬랙 알림이 이 이름을 쓴다.
--   hide_reason_yn        신청 사유를 결재선 밖 사람에게 숨길지. 기본 Y(숨김).
--   unit_quarter_day_yn   반반차(2시간) 신청 허용. 기본 N.
--   min_consecutive_days  한 번(이어진 신청 포함)에 써야 하는 최소 휴가일 수. NULL = 제한 없음.
--   max_consecutive_days  한 번(이어진 신청 포함)에 쓸 수 있는 최대 휴가일 수. NULL = 제한 없음.
--   연속 일수는 회사 운영 설정이고 법정 수치가 아니다. 법정휴가의 법정 일수는 legal_rate 에서 따로 검사한다.
ALTER TABLE attendance_leave_type ADD (
    display_name          VARCHAR2(50 CHAR),
    hide_reason_yn        VARCHAR2(1 CHAR) DEFAULT 'Y',
    unit_quarter_day_yn   VARCHAR2(1 CHAR) DEFAULT 'N',
    min_consecutive_days  NUMBER(4, 1),
    max_consecutive_days  NUMBER(4, 1)
);

-- 운영 테이블에 DEFAULT와 NOT NULL 열을 한 번에 추가하면 기존 행 검증 단계에서 Oracle이
-- 마이그레이션을 거부할 수 있다. 기존 행을 먼저 채운 뒤 NOT NULL을 적용한다.
UPDATE attendance_leave_type
   SET hide_reason_yn = COALESCE(hide_reason_yn, 'Y'),
       unit_quarter_day_yn = COALESCE(unit_quarter_day_yn, 'N');
ALTER TABLE attendance_leave_type MODIFY (
    hide_reason_yn NOT NULL,
    unit_quarter_day_yn NOT NULL
);

ALTER TABLE attendance_leave_type ADD CONSTRAINT ck_att_leave_type_yn2
    CHECK (hide_reason_yn IN ('Y', 'N') AND unit_quarter_day_yn IN ('Y', 'N'));
ALTER TABLE attendance_leave_type ADD CONSTRAINT ck_att_leave_type_consec
    CHECK ((min_consecutive_days IS NULL OR min_consecutive_days > 0)
        AND (max_consecutive_days IS NULL OR max_consecutive_days > 0)
        AND (min_consecutive_days IS NULL OR max_consecutive_days IS NULL
            OR min_consecutive_days <= max_consecutive_days));
ALTER TABLE attendance_leave_type DROP CONSTRAINT ck_att_leave_type_unit;
ALTER TABLE attendance_leave_type ADD CONSTRAINT ck_att_leave_type_unit
    CHECK (unit_day_yn = 'Y' OR unit_half_day_yn = 'Y' OR unit_quarter_day_yn = 'Y' OR unit_hour_yn = 'Y');

-- 기본값: 법정휴가(임신·출산·건강·가족 돌봄, 민감정보)와 병가는 팀원에게 '휴가'로 보인다.
-- 지금까지 팀 현황이 법정휴가 종류를 '휴가'로 가리던 동작(#36·#40)을 설정으로 옮긴다.
UPDATE attendance_leave_type t SET display_name = '휴가'
 WHERE t.code = 'SICK'
    OR EXISTS (SELECT 1 FROM common_code c
                WHERE c.enter_cd = t.enter_cd AND c.group_code = t.group_code AND c.code = t.code
                  AND c.process_type = 'STATUTORY');
