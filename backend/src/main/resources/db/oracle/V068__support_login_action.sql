-- 사용자 지원 전환 중 작업 기록 (#198). 설계: docs/support-login-design.md 4장
--
-- 이 마이그레이션이 하는 일
--   1. support_login_action: 전환 중 GET·HEAD·OPTIONS 를 뺀 모든 /api 요청 한 건(추가만). 관리자(actor)·대상자(subject)를
--      행마다 중복 저장해 행만 봐도 둘 다 보이게 한다. 변경 전후 요약은 마스킹된 값만(4.2). 수정·삭제 API 없음.
--   2. privacy_access_log·rrn_access_log 에 support_id·subject_login_id 를 더한다(4.3). 전환 중 열람이면
--      accessor_id = 관리자(실제로 본 사람), subject_login_id = 대상자. 평소에는 둘 다 NULL.
-- 보관 2년의 조문·기간은 아직 law.go.kr 원문으로 확인되지 않아(설계 4.4) 파기 작업은 legal_rate 항목을 받은 뒤 별도 이슈로 한다.
-- 이 마이그레이션은 행을 지우지 않는다. 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 계산 없음.

CREATE TABLE support_login_action (
    action_id         NUMBER(15) GENERATED ALWAYS AS IDENTITY,
    enter_cd          VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_support_action_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    support_id        NUMBER(15)         NOT NULL,
    tenant_id         VARCHAR2(10 CHAR)  NOT NULL,
    actor_login_id    VARCHAR2(50 CHAR)  NOT NULL,
    subject_login_id  VARCHAR2(50 CHAR)  NOT NULL,
    http_method       VARCHAR2(10 CHAR)  NOT NULL,
    api_pattern       VARCHAR2(200 CHAR) NOT NULL,
    target_type       VARCHAR2(50 CHAR),
    target_id         VARCHAR2(100 CHAR),
    result            VARCHAR2(10 CHAR)  NOT NULL,
    http_status       NUMBER(3)          NOT NULL,
    change_summary    VARCHAR2(2000 CHAR),
    acted_at          TIMESTAMP(6)       NOT NULL,

    CONSTRAINT pk_support_login_action PRIMARY KEY (enter_cd, action_id),
    CONSTRAINT fk_support_action_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_support_action_session FOREIGN KEY (enter_cd, support_id)
        REFERENCES support_login_session (enter_cd, support_id),
    CONSTRAINT fk_support_action_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_support_action_result CHECK (result IN ('SUCCESS', 'FAILED', 'BLOCKED')),
    CONSTRAINT ck_support_action_method CHECK (http_method NOT IN ('GET', 'HEAD', 'OPTIONS'))
);

CREATE INDEX ix_support_action_session ON support_login_action (enter_cd, support_id, acted_at);
CREATE INDEX ix_support_action_at ON support_login_action (acted_at);

ALTER TABLE privacy_access_log ADD (support_id NUMBER(15), subject_login_id VARCHAR2(50 CHAR));
ALTER TABLE privacy_access_log ADD CONSTRAINT ck_privacy_log_support
    CHECK ((support_id IS NULL AND subject_login_id IS NULL) OR (support_id IS NOT NULL AND subject_login_id IS NOT NULL));
ALTER TABLE rrn_access_log ADD (support_id NUMBER(15), subject_login_id VARCHAR2(50 CHAR));
ALTER TABLE rrn_access_log ADD CONSTRAINT ck_rrn_log_support
    CHECK ((support_id IS NULL AND subject_login_id IS NULL) OR (support_id IS NOT NULL AND subject_login_id IS NOT NULL));
