-- 문서 양식 엔진(템플릿·PDF) (#221). 설계: docs/common-parts-design.md 6장(문서 양식)
--
-- 이 마이그레이션이 하는 일
--   1. doc_template: 법인의 문서 양식(문서 종류·이름·사용 여부). 문서 종류와 쓸 수 있는 치환 필드는 코드(DocKind)가 정한다(6.2).
--   2. doc_template_version: 양식 버전. HTML 본문(치환 필드 포함)·적용시작일. 만든 버전은 고치지 않는다(7.2).
--      날짜 d 의 버전 = effective_from <= d 중 가장 늦은 행.
--   3. doc_issue: 발급 기록. 문서 번호·양식 버전·대상 사원·생성된 PDF·PDF SHA-256(진위 확인)·발급자·발급 시각.
--      발급본은 원본 데이터가 바뀌어도 바꾸지 않는다(6.3). 추가만 한다.
-- 권한은 새로 만들지 않는다: 양식 관리 = CODE_WRITE(신청서 양식 #217 과 같음), 발급 = EMP_WRITE, 조회·내려받기·진위 확인 = EMP_READ_ALL.
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest). 정규식에 중괄호를 쓰지 않는다(V006 참고).

CREATE TABLE doc_template (
    template_id   NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    enter_cd      VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_doc_tpl_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    doc_kind      VARCHAR2(30 CHAR)  NOT NULL,
    template_name VARCHAR2(100 CHAR) NOT NULL,
    use_yn        CHAR(1)            DEFAULT 'Y' NOT NULL,
    created_by    VARCHAR2(50 CHAR)  NOT NULL,
    created_at    TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    updated_by    VARCHAR2(50 CHAR)  NOT NULL,
    updated_at    TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_doc_template PRIMARY KEY (enter_cd, template_id),
    CONSTRAINT uq_doc_tpl_id UNIQUE (template_id),
    CONSTRAINT fk_doc_tpl_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_doc_tpl_kind CHECK (REGEXP_LIKE(doc_kind, '^[A-Z][A-Z0-9_]*$', 'c')),
    CONSTRAINT ck_doc_tpl_name CHECK (TRIM(template_name) IS NOT NULL),
    CONSTRAINT ck_doc_tpl_use CHECK (use_yn IN ('Y', 'N'))
);

CREATE TABLE doc_template_version (
    version_id     NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    enter_cd       VARCHAR2(10 CHAR) NOT NULL
        CONSTRAINT ck_doc_ver_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    template_id    NUMBER(19)        NOT NULL,
    version_no     NUMBER(5)         NOT NULL,
    body_html      CLOB              NOT NULL,
    effective_from DATE              NOT NULL,
    created_by     VARCHAR2(50 CHAR) NOT NULL,
    created_at     TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_doc_template_version PRIMARY KEY (enter_cd, version_id),
    CONSTRAINT uq_doc_ver_id UNIQUE (version_id),
    CONSTRAINT uq_doc_ver_no UNIQUE (enter_cd, template_id, version_no),
    CONSTRAINT uq_doc_ver_from UNIQUE (enter_cd, template_id, effective_from),
    CONSTRAINT fk_doc_ver_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_doc_ver_tpl FOREIGN KEY (enter_cd, template_id) REFERENCES doc_template (enter_cd, template_id),
    CONSTRAINT ck_doc_ver_no CHECK (version_no >= 1),
    CONSTRAINT ck_doc_ver_from CHECK (effective_from = TRUNC(effective_from))
);

CREATE TABLE doc_issue (
    issue_id     NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    enter_cd     VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_doc_issue_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    doc_no       VARCHAR2(40 CHAR)  NOT NULL,
    template_id  NUMBER(19)         NOT NULL,
    version_id   NUMBER(19)         NOT NULL,
    doc_kind     VARCHAR2(30 CHAR)  NOT NULL,
    emp_id       NUMBER(19)         NOT NULL,
    purpose      VARCHAR2(200 CHAR),
    pdf_content  BLOB               NOT NULL,
    pdf_sha256   CHAR(64 CHAR)      NOT NULL,
    issued_by    VARCHAR2(50 CHAR)  NOT NULL,
    issued_at    TIMESTAMP(6)       NOT NULL,

    CONSTRAINT pk_doc_issue PRIMARY KEY (enter_cd, issue_id),
    CONSTRAINT uq_doc_issue_id UNIQUE (issue_id),
    CONSTRAINT uq_doc_issue_no UNIQUE (enter_cd, doc_no),
    CONSTRAINT fk_doc_issue_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_doc_issue_tpl FOREIGN KEY (enter_cd, template_id) REFERENCES doc_template (enter_cd, template_id),
    CONSTRAINT fk_doc_issue_ver FOREIGN KEY (enter_cd, version_id) REFERENCES doc_template_version (enter_cd, version_id),
    CONSTRAINT fk_doc_issue_emp FOREIGN KEY (enter_cd, emp_id) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_doc_issue_sha CHECK (REGEXP_LIKE(pdf_sha256, '^[0-9a-f]+$', 'c') AND LENGTH(pdf_sha256) = 64)
);

CREATE INDEX ix_doc_issue_emp ON doc_issue (enter_cd, emp_id, issued_at);
CREATE INDEX ix_doc_issue_sha ON doc_issue (enter_cd, pdf_sha256);
