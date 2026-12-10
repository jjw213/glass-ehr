-- 근태 마감 기간 (#220). 설계: docs/common-parts-design.md 5장(5.1 고객사가 정하는 단계 기한)
--
-- 이 마이그레이션이 하는 일
--   work_period_schedule: 법인별 작업 기간 일정. 주기는 월(귀속월 = 달력 월, WorkPeriodKind 고정)이고,
--   귀속월 M 의 단계 기한은 다음 달(M+1)의 날짜로 정한다.
--     review_day: M+1월 이 날부터 검토(REVIEW, 사원 확인 기간 — 사원 정정·휴가 신청 마감)
--     close_day : M+1월 이 날 마감(CLOSED — 그 월 출퇴근·근태 기록·휴가 승인 잠금, 급여 입력 원장 적재)
--     auto_advance = 'Y' 면 매일 배치(WorkPeriodScheduleBatch)가 기한이 된 단계로 진행한다.
--       마감 점검 항목이 남아 거부되면 REVIEW 에 머물고 담당자가 처리 후 직접 마감한다.
--   날짜는 모든 달에 있는 1~28 만 받는다(2월 말 문제 없음). 검토 시작일은 마감일보다 늦을 수 없다.
--   일정이 없는 법인은 지금처럼 담당자가 화면(API)에서 직접 진행한다.
--   급여 월 단계는 급여 계산·확정·지급 처리만 바꾸므로(설계 5.1) 일정은 근태 월만 받는다.
-- 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 계산 없음.

CREATE TABLE work_period_schedule (
    enter_cd      VARCHAR2(10 CHAR) NOT NULL,
    period_kind   VARCHAR2(30 CHAR) NOT NULL
        CONSTRAINT ck_work_period_sched_kind CHECK (period_kind IN ('ATTENDANCE_MONTH')),
    review_day    NUMBER(2)         NOT NULL
        CONSTRAINT ck_work_period_sched_review CHECK (review_day BETWEEN 1 AND 28),
    close_day     NUMBER(2)         NOT NULL
        CONSTRAINT ck_work_period_sched_close CHECK (close_day BETWEEN 1 AND 28),
    auto_advance  CHAR(1 CHAR)      DEFAULT 'Y' NOT NULL
        CONSTRAINT ck_work_period_sched_auto CHECK (auto_advance IN ('Y', 'N')),
    updated_by    VARCHAR2(50 CHAR) NOT NULL,
    updated_at    TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_work_period_schedule PRIMARY KEY (enter_cd, period_kind),
    CONSTRAINT ck_work_period_sched_order CHECK (review_day <= close_day),
    CONSTRAINT ck_work_period_sched_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_work_period_sched_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd)
);
