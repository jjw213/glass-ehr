-- V112 (#346): 연차 원장 반영 결과(사원별 마지막 결과). 매일 배치 AnnualLeaveDailyBatch 와
-- 담당자의 한 사원 다시 반영(POST /api/attendance/annual-leave-ledger/{empId}/sync)이 덮어쓴다.
--
-- status DONE        반영함(불일치가 있으면 conflict_count > 0, conflicts 에 내용)
--        UNRESOLVED  입력 보류로 원장을 쓰지 않음(unresolved_reason)
--        FAILED      예외로 실패(failure_reason: 예외 종류와 메시지 앞부분)
--        SKIPPED     입사 전
-- 개인정보(이름·주민등록번호 등)는 넣지 않는다. 사원은 emp_id 로만 가리킨다.
-- 법령 수치 없음. MyBatis: resources/mapper/attendance/AnnualLeaveLedgerMapper.xml

CREATE TABLE annual_leave_sync_result (
    enter_cd           VARCHAR2(10 CHAR)   NOT NULL,
    emp_id             NUMBER(10)          NOT NULL,
    run_date           DATE                NOT NULL,
    status             VARCHAR2(12 CHAR)   NOT NULL,
    unresolved_reason  CLOB,
    conflict_count     NUMBER(5)           DEFAULT 0 NOT NULL,
    conflicts          CLOB,
    failure_reason     VARCHAR2(1000 CHAR),
    updated_by         VARCHAR2(50 CHAR)   NOT NULL,
    updated_at         TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_al_sync_result PRIMARY KEY (enter_cd, emp_id),
    CONSTRAINT fk_al_sync_result_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_al_sync_result_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    -- 배치가 입사 전 사원(SKIPPED)에게도 결과를 남기므로, 가져오기 되돌리기·데모 데이터 지우기 같은 사원 삭제를
    -- 막지 않도록 사원과 함께 지운다. 업무 데이터가 아니라 다시 계산되는 실행 결과다.
    CONSTRAINT fk_al_sync_result_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id)
        ON DELETE CASCADE,
    CONSTRAINT ck_al_sync_result_status CHECK (status IN ('DONE', 'UNRESOLVED', 'FAILED', 'SKIPPED')),
    CONSTRAINT ck_al_sync_result_date CHECK (run_date = TRUNC(run_date)),
    CONSTRAINT ck_al_sync_result_conflict CHECK (conflict_count >= 0)
);
COMMENT ON TABLE annual_leave_sync_result IS '연차 원장 반영 결과: 사원별 마지막 실행의 보류·불일치·실패(#346)';

CREATE INDEX ix_al_sync_result_status ON annual_leave_sync_result (enter_cd, status, conflict_count);
