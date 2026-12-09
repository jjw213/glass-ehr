-- 월 근태 마감 확정 데이터 (#39). 근로기준법 제48조 제1항(임금대장), 같은 법 시행령 제27조(임금대장 기재사항:
-- 근로일수·근로시간수·연장·야간·휴일근로 시간수)를 급여 모듈이 쓰도록 근태 월 마감(REVIEW → CLOSED, #219) 때 확정한다.
--
-- 이 마이그레이션이 하는 일
--   1. attendance_month_close: 마감 한 번(close_seq)의 머리 행. 마감 해제(REVERT) 뒤 다시 마감하면 close_seq 가 하나 늘어난
--      새 행을 넣는다(앞 확정본은 지우지 않는다 = 재마감 이력). 해제 이력은 work_period_hist(V077)에 있다.
--   2. attendance_month_close_emp: 그 마감의 사원별 시간 분류 합계(attendance_daily_summary 를 그 월로 더한 값, 분 단위).
--      급여 조회 API 는 근태 월이 CLOSED 일 때 가장 큰 close_seq 만 돌려준다.
-- 추가만 하고 고치거나 지우지 않는다. 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 없음.

CREATE TABLE attendance_month_close (
    enter_cd        VARCHAR2(10 CHAR) NOT NULL,
    period_month    CHAR(6 CHAR)      NOT NULL
        CONSTRAINT ck_att_month_close_month CHECK (REGEXP_LIKE(period_month, '^[0-9]+$')),
    close_seq       NUMBER(5)         NOT NULL
        CONSTRAINT ck_att_month_close_seq CHECK (close_seq >= 1),
    emp_count       NUMBER(7)         NOT NULL
        CONSTRAINT ck_att_month_close_count CHECK (emp_count >= 0),
    closed_by       VARCHAR2(50 CHAR) NOT NULL,
    closed_emp_id   NUMBER(12),
    closed_at       TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_att_month_close PRIMARY KEY (enter_cd, period_month, close_seq),
    CONSTRAINT ck_att_month_close_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_att_month_close_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd)
);

CREATE TABLE attendance_month_close_emp (
    enter_cd                VARCHAR2(10 CHAR) NOT NULL,
    period_month            CHAR(6 CHAR)      NOT NULL,
    close_seq               NUMBER(5)         NOT NULL,
    emp_id                  NUMBER(10)        NOT NULL,
    scheduled_days          NUMBER(3)         NOT NULL,
    worked_days             NUMBER(3)         NOT NULL,
    leave_minutes           NUMBER(7)         NOT NULL,
    recognized_minutes      NUMBER(7)         NOT NULL,
    regular_minutes         NUMBER(7)         NOT NULL,
    extra_minutes           NUMBER(7)         NOT NULL,
    overtime_minutes        NUMBER(7)         NOT NULL,
    night_minutes           NUMBER(7)         NOT NULL,
    holiday_minutes         NUMBER(7)         NOT NULL,
    holiday_excess_minutes  NUMBER(7)         NOT NULL,

    CONSTRAINT pk_att_month_close_emp PRIMARY KEY (enter_cd, period_month, close_seq, emp_id),
    CONSTRAINT ck_att_month_close_emp_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_att_month_close_emp_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_att_month_close_emp_head FOREIGN KEY (enter_cd, period_month, close_seq)
        REFERENCES attendance_month_close (enter_cd, period_month, close_seq),
    CONSTRAINT fk_att_month_close_emp_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_att_month_close_emp_nonneg CHECK (scheduled_days >= 0 AND worked_days >= 0 AND leave_minutes >= 0
        AND recognized_minutes >= 0 AND regular_minutes >= 0 AND extra_minutes >= 0 AND overtime_minutes >= 0
        AND night_minutes >= 0 AND holiday_minutes >= 0 AND holiday_excess_minutes >= 0),
    CONSTRAINT ck_att_month_close_emp_sum CHECK (recognized_minutes = regular_minutes + extra_minutes + overtime_minutes
        + holiday_minutes + holiday_excess_minutes)
);

CREATE INDEX ix_att_month_close_emp_emp ON attendance_month_close_emp (enter_cd, emp_id, period_month);
