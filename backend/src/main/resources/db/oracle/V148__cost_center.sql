-- 코스트센터와 부서의 사업장·코스트센터(2026-12-27 저장소 주인 요청). 4대보험 회사 부담·예수금을 코스트센터별로 집계하는 기반.
--   1. cost_center: 법인별 코스트센터(코드·이름·사용 여부·정렬). 부서 이력이 참조하면 지우지 못하고 사용 안 함으로 바꾼다.
--   2. org_dept_hist 에 site_code(사업장)·cost_center_code(코스트센터) — 부서 속성이라 이름·상위부서처럼 적용일부터 새 이력 행으로 바뀐다.
--      기존 행은 비어 있다(조직도에서 넣는다). 사원의 코스트센터는 그날 소속 부서의 코스트센터다.
-- 법정 수치 없음.

CREATE TABLE cost_center (
    enter_cd        VARCHAR2(10 CHAR)   NOT NULL,
    cc_code         VARCHAR2(20 CHAR)   NOT NULL,
    cc_name         VARCHAR2(100 CHAR)  NOT NULL,
    use_yn          CHAR(1 CHAR)        DEFAULT 'Y' NOT NULL,
    sort_order      NUMBER(5)           DEFAULT 0 NOT NULL,
    memo            VARCHAR2(200 CHAR),
    created_by      VARCHAR2(50 CHAR)   NOT NULL,
    created_at      TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    updated_by      VARCHAR2(50 CHAR),
    updated_at      TIMESTAMP(6),

    CONSTRAINT pk_cost_center PRIMARY KEY (enter_cd, cc_code),
    CONSTRAINT ck_cost_center_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_cost_center_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_cost_center_code CHECK (REGEXP_LIKE(cc_code, '^[A-Z0-9][A-Z0-9_-]*$', 'c')),
    CONSTRAINT ck_cost_center_name CHECK (LENGTH(TRIM(cc_name)) > 0),
    CONSTRAINT ck_cost_center_use CHECK (use_yn IN ('Y', 'N')),
    CONSTRAINT ck_cost_center_sort CHECK (sort_order BETWEEN 0 AND 99999)
);

ALTER TABLE org_dept_hist ADD (site_code VARCHAR2(3 CHAR), cost_center_code VARCHAR2(20 CHAR));
ALTER TABLE org_dept_hist ADD CONSTRAINT fk_org_dept_hist_site FOREIGN KEY (enter_cd, site_code)
    REFERENCES biz_site (enter_cd, site_code);
ALTER TABLE org_dept_hist ADD CONSTRAINT fk_org_dept_hist_cc FOREIGN KEY (enter_cd, cost_center_code)
    REFERENCES cost_center (enter_cd, cc_code);
