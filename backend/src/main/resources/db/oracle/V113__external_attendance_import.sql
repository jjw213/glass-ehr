-- V113 (#356): 외부 근태 가져오기 1 — 일별 근태 양식·사원/코드 매핑·출퇴근 기록.
-- 기존 근태시스템에서 내려받은 일별 근무 데이터(사원 × 날짜 한 행)를 데이터 가져오기 공통(#206)으로 올린다.
-- 집계 계산은 Glass HR 규칙 하나로 한다(가져온 출퇴근 → 기존 다시 계산). 외부 시스템이 계산한 분은 대조용으로만 남긴다.
-- 법정 수치 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest). 정규식에 중괄호를 쓰지 않는다(V006).

-- 1) 출퇴근 원시 기록에 가져온 기록(IMPORT)을 더한다.
--    import_date     가져온 행의 날짜(외부 시스템의 근무일). 자정을 넘긴 퇴근도 같은 값(punched_at 날짜 = work_date 는 그대로).
--    import_batch_id 가져오기 묶음(import_batch). 확정 트랜잭션 안에서 묶음을 만든 뒤 채운다.
--    IMPORT 기록만 지울 수 있다: 같은 사원·날짜를 다시 가져올 때와 묶음 되돌리기 때(웹·휴대폰 기록은 계속 추가만).
ALTER TABLE attendance_punch ADD (
    import_date      DATE,
    import_batch_id  NUMBER(12)
);
ALTER TABLE attendance_punch DROP CONSTRAINT ck_punch_source;
ALTER TABLE attendance_punch ADD CONSTRAINT ck_punch_source
    CHECK (source IN ('WEB', 'MOBILE_WEB', 'IOS', 'ANDROID', 'IMPORT'));
ALTER TABLE attendance_punch ADD CONSTRAINT ck_punch_import CHECK (
    (source = 'IMPORT' AND import_date IS NOT NULL AND import_date = TRUNC(import_date)
        AND work_date BETWEEN import_date AND import_date + 1)
    OR (source <> 'IMPORT' AND import_date IS NULL AND import_batch_id IS NULL));
ALTER TABLE attendance_punch ADD CONSTRAINT fk_punch_import_batch FOREIGN KEY (enter_cd, import_batch_id)
    REFERENCES import_batch (enter_cd, batch_id);
CREATE INDEX ix_punch_import ON attendance_punch (enter_cd, emp_id, import_date);
CREATE INDEX ix_punch_import_batch ON attendance_punch (enter_cd, import_batch_id);

-- 2) 외부 사번 → 사원 매핑(법인별). 매핑이 없으면 Glass HR 사번과 같은 값으로 찾는다.
CREATE TABLE att_import_emp_map (
    enter_cd     VARCHAR2(10 CHAR)  NOT NULL,
    ext_emp_no   VARCHAR2(50 CHAR)  NOT NULL,
    emp_id       NUMBER(10)         NOT NULL,
    updated_by   VARCHAR2(50 CHAR)  NOT NULL,
    updated_at   TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_att_import_emp_map PRIMARY KEY (enter_cd, ext_emp_no),
    CONSTRAINT fk_att_import_emp_map_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_att_import_emp_map_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_att_import_emp_map_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2)
);
COMMENT ON TABLE att_import_emp_map IS '외부 근태 가져오기: 외부 사번 → 사원 매핑(법인별, #356)';

-- 3) 외부 코드 → Glass HR 코드 매핑(법인별).
--    map_kind WORK_TYPE  근무구분 → WORK(출근)·HOLIDAY_WORK(휴일근무)·LEAVE(휴가)·ABSENT(결근)·OFF(휴무)
--             LEAVE_TYPE 휴가종류 → 공통코드 LEAVE_TYPE 의 code
--             ATTENDANCE_TYPE 근태구분 → 공통코드 ATTENDANCE_TYPE 의 code
--    target_value 의 존재 여부는 서비스가 저장할 때 확인한다(공통코드는 법인이 편집하므로 FK 를 걸지 않는다).
CREATE TABLE att_import_code_map (
    enter_cd      VARCHAR2(10 CHAR)  NOT NULL,
    map_kind      VARCHAR2(20 CHAR)  NOT NULL,
    ext_value     VARCHAR2(50 CHAR)  NOT NULL,
    target_value  VARCHAR2(30 CHAR)  NOT NULL,
    updated_by    VARCHAR2(50 CHAR)  NOT NULL,
    updated_at    TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_att_import_code_map PRIMARY KEY (enter_cd, map_kind, ext_value),
    CONSTRAINT fk_att_import_code_map_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_att_import_code_map_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_att_import_code_map_kind CHECK (map_kind IN ('WORK_TYPE', 'LEAVE_TYPE', 'ATTENDANCE_TYPE')),
    CONSTRAINT ck_att_import_code_map_work CHECK (map_kind <> 'WORK_TYPE'
        OR target_value IN ('WORK', 'HOLIDAY_WORK', 'LEAVE', 'ABSENT', 'OFF'))
);
COMMENT ON TABLE att_import_code_map IS '외부 근태 가져오기: 외부 근무구분·휴가종류·근태구분 → Glass HR 코드 매핑(법인별, #356)';

-- 4) 가져온 행의 대조용 값(외부 시스템이 계산한 분). 가져오기 3(대조)에서 쓴다. 묶음과 함께 남고 되돌리면 지운다.
CREATE TABLE att_import_row (
    enter_cd         VARCHAR2(10 CHAR)  NOT NULL,
    batch_id         NUMBER(12)         NOT NULL,
    row_no           NUMBER(6)          NOT NULL,
    emp_id           NUMBER(10)         NOT NULL,
    work_date        DATE               NOT NULL,
    work_type        VARCHAR2(20 CHAR)  NOT NULL,
    contract_minutes NUMBER(5),
    basic_minutes    NUMBER(5),
    overtime_minutes NUMBER(5),
    night_minutes    NUMBER(5),
    holiday_minutes  NUMBER(5),

    CONSTRAINT pk_att_import_row PRIMARY KEY (enter_cd, batch_id, row_no),
    CONSTRAINT fk_att_import_row_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_att_import_row_batch FOREIGN KEY (enter_cd, batch_id) REFERENCES import_batch (enter_cd, batch_id),
    CONSTRAINT fk_att_import_row_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_att_import_row_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT ck_att_import_row_date CHECK (work_date = TRUNC(work_date)),
    CONSTRAINT ck_att_import_row_minutes CHECK (
        (contract_minutes IS NULL OR contract_minutes BETWEEN 0 AND 1440)
        AND (basic_minutes IS NULL OR basic_minutes BETWEEN 0 AND 1440)
        AND (overtime_minutes IS NULL OR overtime_minutes BETWEEN 0 AND 1440)
        AND (night_minutes IS NULL OR night_minutes BETWEEN 0 AND 1440)
        AND (holiday_minutes IS NULL OR holiday_minutes BETWEEN 0 AND 1440))
);
CREATE INDEX ix_att_import_row_emp ON att_import_row (enter_cd, emp_id, work_date);
