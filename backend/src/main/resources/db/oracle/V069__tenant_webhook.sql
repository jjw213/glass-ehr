-- 고객사 웹훅(사원·발령·휴가 이벤트) (#204). 설계: docs/saas-design.md 2장(2.3 고객사는 세션에서만·2.4 모듈 구독)
--
-- 이 마이그레이션이 하는 일
--   1. tenant_webhook: 그룹 관리자가 등록한 웹훅. 등록한 세션의 고객사·현재 법인에 묶인다(#203 API 키와 같은 규칙).
--      target_url 은 https 주소만(사설·내부 주소 거부는 앱 WebhookUrlGuard 가 등록·전송 때 검사).
--      events 는 이벤트 코드를 쉼표로 이은 값(WebhookEventType 과 같아야 한다).
--      signing_secret 은 HMAC-SHA256 서명 비밀값. 서명하려면 원문이 필요해 해시로 둘 수 없다.
--      등록 응답에서 한 번만 보여 주고 목록·조회 API 는 내주지 않는다. 해지는 disabled_at 을 채운다(전송 기록 때문에 행은 남긴다).
--   2. tenant_webhook_delivery: 이벤트 하나 × 웹훅 하나의 전송 기록(아웃박스). 업무 변경과 같은 트랜잭션에서 PENDING 으로
--      넣고, 전송 잡이 next_attempt_at 이 된 것을 보낸다. 실패하면 지수 백오프로 다시 잡고 최대 횟수가 차면 FAILED.
--      payload 에는 ID 와 바뀐 항목 이름만 넣는다(개인정보 값 없음, Open API 로 조회).
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest).

CREATE TABLE tenant_webhook (
    webhook_id     NUMBER(12) GENERATED ALWAYS AS IDENTITY,
    tenant_id      VARCHAR2(10 CHAR)  NOT NULL,
    enter_cd       VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_tenant_webhook_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    target_url     VARCHAR2(500 CHAR) NOT NULL,
    events         VARCHAR2(500 CHAR) NOT NULL,
    signing_secret VARCHAR2(100 CHAR) NOT NULL,
    created_by     VARCHAR2(50 CHAR)  NOT NULL,
    created_at     TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    disabled_by    VARCHAR2(50 CHAR),
    disabled_at    TIMESTAMP(6),

    CONSTRAINT pk_tenant_webhook PRIMARY KEY (enter_cd, webhook_id),
    CONSTRAINT uq_tenant_webhook_id UNIQUE (webhook_id),
    CONSTRAINT fk_tenant_webhook_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT fk_tenant_webhook_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_tenant_webhook_url CHECK (target_url LIKE 'https://%'),
    CONSTRAINT ck_tenant_webhook_events CHECK (REGEXP_LIKE(events, '^[a-z_.]+(,[a-z_.]+)*$', 'c')),
    CONSTRAINT ck_tenant_webhook_disabled CHECK ((disabled_at IS NULL AND disabled_by IS NULL)
        OR (disabled_at IS NOT NULL AND disabled_by IS NOT NULL))
);

CREATE INDEX ix_tenant_webhook_tenant ON tenant_webhook (tenant_id);

CREATE TABLE tenant_webhook_delivery (
    delivery_id      NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    webhook_id       NUMBER(12)          NOT NULL,
    enter_cd         VARCHAR2(10 CHAR)   NOT NULL
        CONSTRAINT ck_webhook_delivery_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    event_id         VARCHAR2(36 CHAR)   NOT NULL,
    event_type       VARCHAR2(40 CHAR)   NOT NULL,
    payload          VARCHAR2(2000 CHAR) NOT NULL,
    delivery_status  VARCHAR2(10 CHAR)   NOT NULL,
    attempt_count    NUMBER(3)           DEFAULT 0 NOT NULL,
    next_attempt_at  TIMESTAMP(6),
    last_attempt_at  TIMESTAMP(6),
    last_http_status NUMBER(3),
    last_error       VARCHAR2(200 CHAR),
    created_at       TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    delivered_at     TIMESTAMP(6),

    CONSTRAINT pk_tenant_webhook_delivery PRIMARY KEY (enter_cd, delivery_id),
    CONSTRAINT uq_tenant_webhook_delivery_id UNIQUE (delivery_id),
    CONSTRAINT fk_webhook_delivery_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_webhook_delivery_hook FOREIGN KEY (enter_cd, webhook_id) REFERENCES tenant_webhook (enter_cd, webhook_id),
    CONSTRAINT ck_webhook_delivery_status CHECK (delivery_status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_webhook_delivery_attempts CHECK (attempt_count >= 0),
    CONSTRAINT ck_webhook_delivery_next CHECK (delivery_status <> 'PENDING' OR next_attempt_at IS NOT NULL)
);

CREATE INDEX ix_webhook_delivery_due ON tenant_webhook_delivery (delivery_status, next_attempt_at);
CREATE INDEX ix_webhook_delivery_hook ON tenant_webhook_delivery (enter_cd, webhook_id, delivery_id);
