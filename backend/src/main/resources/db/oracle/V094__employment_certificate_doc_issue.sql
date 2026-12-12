-- V094 (#222): 사용증명서(근로기준법 제39조)를 문서 양식 엔진(V087)으로 발급한다.
-- 사용증명서 발급 기록(employment_certificate)에 엔진 발급 기록(doc_issue)의 ID·문서 번호를 남긴다.
--   doc_issue_id  엔진 발급 기록(PDF·SHA-256 은 doc_issue 에 있다). 이 마이그레이션 전 기록은 NULL(PDF 없이 발급된 것).
--   doc_no        발급 당시 문서 번호(doc_issue.doc_no 와 같다). 발급 기록은 고치지 않으므로 그대로 둔다.
-- 법령 수치 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest).

ALTER TABLE employment_certificate ADD (
    doc_issue_id NUMBER(19),
    doc_no       VARCHAR2(40 CHAR)
);

ALTER TABLE employment_certificate ADD CONSTRAINT fk_employment_cert_doc FOREIGN KEY (enter_cd, doc_issue_id)
    REFERENCES doc_issue (enter_cd, issue_id);
ALTER TABLE employment_certificate ADD CONSTRAINT ck_employment_cert_doc
    CHECK ((doc_issue_id IS NULL AND doc_no IS NULL) OR (doc_issue_id IS NOT NULL AND doc_no IS NOT NULL));
