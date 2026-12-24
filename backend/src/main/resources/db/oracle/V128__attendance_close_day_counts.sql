-- V128 (#427): 근태 월 마감 확정본에 사원별 일수(결근·반일 결근·지각·조퇴·종일 휴가·반차/시간 휴가)를 더한다.
-- 급여 연계 자료 내보내기(급여 미구독 고객사가 외부 급여 프로그램에 넣는 파일)가 마감 확정본만 읽게 하려는 것이다.
-- 판정은 일별 출근·결근 판정(#114 DailyAttendanceService.classify)과 일별 집계 표시(LATE·EARLY_LEAVE)를 그대로 센다.
-- 이 마이그레이션 전에 확정된 행은 일수를 알 수 없어 NULL 로 둔다(지어내지 않는다. 다시 마감하면 채워진다).
-- 법정 수치 없음. 정규식에 중괄호를 쓰지 않는다(V006).

ALTER TABLE attendance_month_close_emp ADD (
    absent_days             NUMBER(3),
    half_absent_days        NUMBER(3),
    late_days               NUMBER(3),
    early_leave_days        NUMBER(3),
    leave_days              NUMBER(3),
    partial_leave_days      NUMBER(3)
);

ALTER TABLE attendance_month_close_emp ADD CONSTRAINT ck_att_month_close_emp_days CHECK (
    (absent_days IS NULL AND half_absent_days IS NULL AND late_days IS NULL AND early_leave_days IS NULL
        AND leave_days IS NULL AND partial_leave_days IS NULL)
    OR (absent_days >= 0 AND half_absent_days >= 0 AND late_days >= 0 AND early_leave_days >= 0
        AND leave_days >= 0 AND partial_leave_days >= 0));

COMMENT ON COLUMN attendance_month_close_emp.absent_days IS '종일 결근 날 수(#114 판정 ABSENT). NULL = V128 전 마감';
COMMENT ON COLUMN attendance_month_close_emp.half_absent_days IS '반일 결근 날 수(#114 판정 HALF_DAY_ABSENT)';
COMMENT ON COLUMN attendance_month_close_emp.late_days IS '지각 표시(LATE)가 있는 날 수';
COMMENT ON COLUMN attendance_month_close_emp.early_leave_days IS '조퇴 표시(EARLY_LEAVE)가 있는 날 수';
COMMENT ON COLUMN attendance_month_close_emp.leave_days IS '종일 휴가 날 수(유급·무급 모두)';
COMMENT ON COLUMN attendance_month_close_emp.partial_leave_days IS '반차·시간 단위 휴가가 있는 날 수';
