-- 작업 흐름·마감 엔진 (#219). 설계: docs/common-parts-design.md 5장
--
-- 이 마이그레이션이 하는 일
--   1. 권한 4개(V063·V065·V067 규칙: 기본 역할 원본 app_role_permission 과 기존 고객사 tenant_role_permission 에 함께 넣는다)
--      ATTENDANCE_CLOSE(근태 월 단계 진행)        — ADMIN·HR
--      ATTENDANCE_CLOSE_REVERT(근태 월 되돌리기) — ADMIN
--      PAYROLL_CLOSE(급여 월 단계 진행)          — ADMIN·PAYROLL
--      PAYROLL_CLOSE_REVERT(급여 월 되돌리기)    — ADMIN
--      되돌리기는 관리자만 기본으로 준다(설계 5장 참고 사례). 고객사는 역할 화면에서 다른 역할에 줄 수 있다.
--   2. work_period: 법인·작업 종류·귀속월의 현재 단계(설계 5.1). 행이 없으면 첫 단계(근태 OPEN, 급여 INPUT)다.
--      단계 목록·순서는 코드(WorkPeriodKind)가 정하므로 여기서는 형식만 검사한다.
--   3. work_period_hist: 단계 변경 이력이자 되돌리기 감사 기록(설계 5.3). 추가만 하고 고치거나 지우지 않는다.
--      되돌리기(REVERT)는 사유가 꼭 있어야 한다(CHECK).
--   4. work_period_correction: 마감 후 수정 요청(설계 5.4, 결재 유형 PERIOD_CORRECTION).
--      승인돼도 자동 반영하지 않고 담당자가 되돌리기(REVERT) 또는 다음 월 소급(RETRO)으로 처리(RESOLVED)한다.
-- 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 계산 없음.

INSERT INTO app_permission (perm_code, perm_name) VALUES ('ATTENDANCE_CLOSE', '근태 월 마감 단계 진행');
INSERT INTO app_permission (perm_code, perm_name) VALUES ('ATTENDANCE_CLOSE_REVERT', '근태 월 마감 되돌리기');
INSERT INTO app_permission (perm_code, perm_name) VALUES ('PAYROLL_CLOSE', '급여 월 단계 진행');
INSERT INTO app_permission (perm_code, perm_name) VALUES ('PAYROLL_CLOSE_REVERT', '급여 월 단계 되돌리기');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('ADMIN', 'ATTENDANCE_CLOSE');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('HR', 'ATTENDANCE_CLOSE');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('ADMIN', 'ATTENDANCE_CLOSE_REVERT');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('ADMIN', 'PAYROLL_CLOSE');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('PAYROLL', 'PAYROLL_CLOSE');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('ADMIN', 'PAYROLL_CLOSE_REVERT');
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT tenant_id, role_code, 'ATTENDANCE_CLOSE' FROM tenant_role WHERE role_code IN ('ADMIN', 'HR');
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT tenant_id, role_code, 'ATTENDANCE_CLOSE_REVERT' FROM tenant_role WHERE role_code = 'ADMIN';
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT tenant_id, role_code, 'PAYROLL_CLOSE' FROM tenant_role WHERE role_code IN ('ADMIN', 'PAYROLL');
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT tenant_id, role_code, 'PAYROLL_CLOSE_REVERT' FROM tenant_role WHERE role_code = 'ADMIN';

CREATE TABLE work_period (
    enter_cd      VARCHAR2(10 CHAR) NOT NULL,
    period_kind   VARCHAR2(30 CHAR) NOT NULL
        CONSTRAINT ck_work_period_kind CHECK (period_kind IN ('ATTENDANCE_MONTH', 'PAYROLL_MONTH')),
    period_month  CHAR(6 CHAR)      NOT NULL
        CONSTRAINT ck_work_period_month CHECK (REGEXP_LIKE(period_month, '^[0-9]+$')),
    stage         VARCHAR2(20 CHAR) NOT NULL
        CONSTRAINT ck_work_period_stage CHECK (REGEXP_LIKE(stage, '^[A-Z][A-Z_]*$', 'c')),
    updated_by    VARCHAR2(50 CHAR) NOT NULL,
    updated_at    TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_work_period PRIMARY KEY (enter_cd, period_kind, period_month),
    CONSTRAINT ck_work_period_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_work_period_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd)
);

CREATE TABLE work_period_hist (
    hist_id         NUMBER(15) GENERATED ALWAYS AS IDENTITY,
    enter_cd        VARCHAR2(10 CHAR) NOT NULL,
    period_kind     VARCHAR2(30 CHAR) NOT NULL,
    period_month    CHAR(6 CHAR)      NOT NULL,
    action          VARCHAR2(10 CHAR) NOT NULL
        CONSTRAINT ck_work_period_hist_action CHECK (action IN ('ADVANCE', 'REVERT')),
    from_stage      VARCHAR2(20 CHAR) NOT NULL,
    to_stage        VARCHAR2(20 CHAR) NOT NULL,
    reason          VARCHAR2(500 CHAR),
    actor_login_id  VARCHAR2(50 CHAR) NOT NULL,
    actor_emp_id    NUMBER(12),
    acted_at        TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_work_period_hist PRIMARY KEY (enter_cd, hist_id),
    CONSTRAINT ck_work_period_hist_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_work_period_hist_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_work_period_hist_period FOREIGN KEY (enter_cd, period_kind, period_month)
        REFERENCES work_period (enter_cd, period_kind, period_month),
    CONSTRAINT ck_work_period_hist_reason CHECK (action <> 'REVERT' OR reason IS NOT NULL)
);

CREATE INDEX ix_work_period_hist_period ON work_period_hist (enter_cd, period_kind, period_month, hist_id);

CREATE TABLE work_period_correction (
    correction_id       NUMBER(15) GENERATED ALWAYS AS IDENTITY,
    enter_cd            VARCHAR2(10 CHAR)   NOT NULL,
    period_kind         VARCHAR2(30 CHAR)   NOT NULL
        CONSTRAINT ck_work_period_corr_kind CHECK (period_kind IN ('ATTENDANCE_MONTH', 'PAYROLL_MONTH')),
    period_month        CHAR(6 CHAR)        NOT NULL
        CONSTRAINT ck_work_period_corr_month CHECK (REGEXP_LIKE(period_month, '^[0-9]+$')),
    requester_emp_id    NUMBER(12)          NOT NULL,
    requester_login_id  VARCHAR2(50 CHAR)   NOT NULL,
    content             VARCHAR2(1000 CHAR) NOT NULL,
    status              VARCHAR2(10 CHAR)   NOT NULL
        CONSTRAINT ck_work_period_corr_status
            CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'RESOLVED')),
    requested_at        TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    decided_at          TIMESTAMP(6),
    resolution          VARCHAR2(10 CHAR)
        CONSTRAINT ck_work_period_corr_resolution CHECK (resolution IN ('REVERT', 'RETRO')),
    resolve_note        VARCHAR2(500 CHAR),
    resolved_by         VARCHAR2(50 CHAR),
    resolved_at         TIMESTAMP(6),

    CONSTRAINT pk_work_period_correction PRIMARY KEY (enter_cd, correction_id),
    CONSTRAINT ck_work_period_corr_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_work_period_corr_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_work_period_corr_emp FOREIGN KEY (enter_cd, requester_emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_work_period_corr_resolved CHECK ((status = 'RESOLVED' AND resolution IS NOT NULL)
        OR (status <> 'RESOLVED' AND resolution IS NULL))
);

CREATE INDEX ix_work_period_corr_status ON work_period_correction (enter_cd, status, period_kind);
