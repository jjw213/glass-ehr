-- 신청서 양식 빌더(서버) (#217). 설계: docs/common-parts-design.md 4장(신청서 양식)
--
-- 이 마이그레이션이 하는 일
--   1. form_def: 법인의 사용자 신청서 양식(양식 키·이름·사용 대상자 조건 1장 JSON·사용 여부).
--      결재 신청 유형은 'CUSTOM:' || form_key 다(4.3). form_key 는 바꿀 수 없다.
--   2. form_def_version: 양식 버전. 칸 정의 JSON(fields_json)·연계 종류(link_type)·적용시작일.
--      만든 버전은 고치지 않는다(4.5). 바꾸려면 새 버전을 만든다. 날짜 d 의 버전 = effective_from <= d 중 가장 늦은 행(7.2).
--      연계 종류는 1차로 'NONE'만 둔다(결정 필요 9 — 급여 입력 원장 등 연계 대상 테이블이 아직 없다).
--      승인 후 연계 지점은 애플리케이션 이벤트(FormRequestApprovedEvent)로 정의한다.
--   3. form_request: 신청서. 제출 당시 버전 ID 와 입력값 JSON 을 들고 가서, 양식이 바뀌어도 그 버전으로 보인다.
--   4. approval_template.request_type CHECK 를 'CUSTOM:<양식 키>' 까지 받도록 넓힌다.
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest).

CREATE TABLE form_def (
    form_id      NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    enter_cd     VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_form_def_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    form_key     VARCHAR2(20 CHAR)  NOT NULL,
    form_name    VARCHAR2(100 CHAR) NOT NULL,
    target_rule  CLOB,
    use_yn       CHAR(1)            DEFAULT 'Y' NOT NULL,
    created_by   VARCHAR2(50 CHAR)  NOT NULL,
    created_at   TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    updated_by   VARCHAR2(50 CHAR)  NOT NULL,
    updated_at   TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_form_def PRIMARY KEY (enter_cd, form_id),
    CONSTRAINT uq_form_def_id UNIQUE (form_id),
    CONSTRAINT uq_form_def_key UNIQUE (enter_cd, form_key),
    CONSTRAINT fk_form_def_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_form_def_key CHECK (REGEXP_LIKE(form_key, '^[A-Z][A-Z0-9_]*$', 'c')),
    CONSTRAINT ck_form_def_name CHECK (TRIM(form_name) IS NOT NULL),
    CONSTRAINT ck_form_def_use CHECK (use_yn IN ('Y', 'N'))
);

CREATE TABLE form_def_version (
    version_id     NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    enter_cd       VARCHAR2(10 CHAR) NOT NULL
        CONSTRAINT ck_form_ver_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    form_id        NUMBER(19)        NOT NULL,
    version_no     NUMBER(5)         NOT NULL,
    fields_json    CLOB              NOT NULL,
    link_type      VARCHAR2(20 CHAR) DEFAULT 'NONE' NOT NULL,
    effective_from DATE              NOT NULL,
    created_by     VARCHAR2(50 CHAR) NOT NULL,
    created_at     TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_form_def_version PRIMARY KEY (enter_cd, version_id),
    CONSTRAINT uq_form_ver_id UNIQUE (version_id),
    CONSTRAINT uq_form_ver_no UNIQUE (enter_cd, form_id, version_no),
    CONSTRAINT uq_form_ver_from UNIQUE (enter_cd, form_id, effective_from),
    CONSTRAINT fk_form_ver_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_form_ver_form FOREIGN KEY (enter_cd, form_id) REFERENCES form_def (enter_cd, form_id),
    CONSTRAINT ck_form_ver_no CHECK (version_no >= 1),
    CONSTRAINT ck_form_ver_from CHECK (effective_from = TRUNC(effective_from)),
    CONSTRAINT ck_form_ver_link CHECK (link_type IN ('NONE'))
);

CREATE TABLE form_request (
    request_id    NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    enter_cd      VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_form_req_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    form_id       NUMBER(19)         NOT NULL,
    version_id    NUMBER(19)         NOT NULL,
    emp_id        NUMBER(19)         NOT NULL,
    title         VARCHAR2(200 CHAR) NOT NULL,
    values_json   CLOB               NOT NULL,
    status        VARCHAR2(20 CHAR)  NOT NULL,
    submitted_at  TIMESTAMP(6)       NOT NULL,
    decided_at    TIMESTAMP(6),

    CONSTRAINT pk_form_request PRIMARY KEY (enter_cd, request_id),
    CONSTRAINT uq_form_req_id UNIQUE (request_id),
    CONSTRAINT fk_form_req_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_form_req_form FOREIGN KEY (enter_cd, form_id) REFERENCES form_def (enter_cd, form_id),
    CONSTRAINT fk_form_req_version FOREIGN KEY (enter_cd, version_id) REFERENCES form_def_version (enter_cd, version_id),
    CONSTRAINT fk_form_req_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_form_req_title CHECK (TRIM(title) IS NOT NULL),
    CONSTRAINT ck_form_req_status CHECK (status IN ('IN_PROGRESS', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    CONSTRAINT ck_form_req_decided CHECK ((status = 'IN_PROGRESS' AND decided_at IS NULL)
        OR (status <> 'IN_PROGRESS' AND decided_at IS NOT NULL))
);

CREATE INDEX ix_form_req_emp ON form_request (enter_cd, emp_id, request_id);

-- 사용자 신청서 결재선(4.3): 'CUSTOM:' + 양식 키. 길이 30 = 7 + 양식 키 최대 20.
ALTER TABLE approval_template DROP CONSTRAINT ck_approval_template_type;
ALTER TABLE approval_template ADD CONSTRAINT ck_approval_template_type
    CHECK (REGEXP_LIKE(request_type, '^([A-Z][A-Z_]*|CUSTOM:[A-Z][A-Z0-9_]*)$', 'c'));
