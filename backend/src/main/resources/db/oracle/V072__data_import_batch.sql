-- 데이터 가져오기 공통 부품: 가져오기 묶음과 되돌리기 (#206). 설계: docs/saas-design.md 2장(고객사·법인은 세션에서만)
--
-- 이 마이그레이션이 하는 일
--   1. import_batch: 확정한 가져오기 한 번(파일 하나). 대상(target, 예: EMPLOYEE)·파일 이름·건수·확정한 사람.
--      되돌리면 status 를 UNDONE 으로 바꾸고 되돌린 사람·시각을 남긴다(행은 지우지 않는다).
--   2. import_batch_item: 묶음이 만든 건. ref_id 는 대상 테이블의 id(사원이면 emp_id), ref_label 은 사람이 알아볼 이름
--      (사번 등, 고유식별정보 아님). 되돌리면 대상 행이 지워지므로 대상 테이블로 FK 를 걸지 않는다.
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest).

CREATE TABLE import_batch (
    batch_id   NUMBER(12) GENERATED ALWAYS AS IDENTITY,
    enter_cd   VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_import_batch_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    target     VARCHAR2(30 CHAR)  NOT NULL,
    file_name  VARCHAR2(200 CHAR),
    row_count  NUMBER(6)          NOT NULL,
    status     VARCHAR2(10 CHAR)  NOT NULL,
    created_by VARCHAR2(50 CHAR)  NOT NULL,
    created_at TIMESTAMP(6)       NOT NULL,
    undone_by  VARCHAR2(50 CHAR),
    undone_at  TIMESTAMP(6),

    CONSTRAINT pk_import_batch PRIMARY KEY (enter_cd, batch_id),
    CONSTRAINT uq_import_batch_id UNIQUE (batch_id),
    CONSTRAINT fk_import_batch_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_import_batch_target CHECK (REGEXP_LIKE(target, '^[A-Z_]+$', 'c')),
    CONSTRAINT ck_import_batch_rows CHECK (row_count >= 0),
    CONSTRAINT ck_import_batch_status CHECK (status IN ('APPLIED', 'UNDONE')),
    CONSTRAINT ck_import_batch_undone CHECK ((status = 'APPLIED' AND undone_at IS NULL AND undone_by IS NULL)
        OR (status = 'UNDONE' AND undone_at IS NOT NULL AND undone_by IS NOT NULL))
);

CREATE INDEX ix_import_batch_target ON import_batch (enter_cd, target, batch_id);

CREATE TABLE import_batch_item (
    enter_cd  VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_import_batch_item_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    batch_id  NUMBER(12)         NOT NULL,
    seq       NUMBER(6)          NOT NULL,
    row_no    NUMBER(7)          NOT NULL,
    ref_id    NUMBER(19)         NOT NULL,
    ref_label VARCHAR2(100 CHAR),

    CONSTRAINT pk_import_batch_item PRIMARY KEY (enter_cd, batch_id, seq),
    CONSTRAINT fk_import_batch_item_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_import_batch_item_batch FOREIGN KEY (enter_cd, batch_id) REFERENCES import_batch (enter_cd, batch_id)
);
