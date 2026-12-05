-- 고객사 슬랙 알림 연동 (#208). 설계: docs/saas-design.md 2장(2.3 고객사는 세션에서만·2.4 모듈 구독)
-- 저장소 주인 결정(2026-12-04): 슬랙 알림(이 이슈)과 구글 캘린더 일정 연동(OAuth)은 이슈를 나눈다.
--   민감 휴가 표시 이름(기본 '휴가')을 고객사 설정에 두고, 가족 관련 휴가 3종(육아휴직·육아기 근로시간 단축·가족돌봄휴직)은
--   종류 이름 대신 이 이름으로만 보낸다.
--
-- 이 마이그레이션이 하는 일
--   1. tenant_slack_config: 고객사당 하나. Incoming Webhook 주소는 주소 자체가 비밀값이라 서버 마스터 키로 암호화해
--      저장하고(RrnCrypto.sealSecret, #205 SSO client secret 과 같은 방식) 응답으로 내주지 않는다.
--      events 는 알림 종류 코드(WebhookEventType 의 leave.* 코드)를 쉼표로 이은 값.
--      enabled = 'N' 이면 전송 기록을 넣지 않고, 기다리던 전송도 보내지 않는다.
--   2. tenant_slack_delivery: 이벤트 하나의 슬랙 전송 기록(아웃박스). 업무 변경과 같은 트랜잭션에서 PENDING 으로 넣고
--      전송 잡이 보낸다. message_text 는 넣을 때 만든 문장(사원 이름·표시 이름·기간).
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest).

CREATE TABLE tenant_slack_config (
    tenant_id             VARCHAR2(10 CHAR)  NOT NULL,
    webhook_url_enc       RAW(2000)          NOT NULL,
    url_key_version       NUMBER(5)          NOT NULL,
    events                VARCHAR2(500 CHAR) NOT NULL,
    sensitive_leave_label VARCHAR2(30 CHAR)  DEFAULT '휴가' NOT NULL,
    enabled_yn            CHAR(1)            DEFAULT 'Y' NOT NULL,
    updated_by            VARCHAR2(50 CHAR)  NOT NULL,
    updated_at            TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_slack_config PRIMARY KEY (tenant_id),
    CONSTRAINT fk_tenant_slack_config_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_tenant_slack_events CHECK (REGEXP_LIKE(events, '^[a-z_.]+(,[a-z_.]+)*$', 'c')),
    CONSTRAINT ck_tenant_slack_enabled CHECK (enabled_yn IN ('Y', 'N'))
);

CREATE TABLE tenant_slack_delivery (
    delivery_id      NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    tenant_id        VARCHAR2(10 CHAR)   NOT NULL,
    enter_cd         VARCHAR2(10 CHAR)   NOT NULL
        CONSTRAINT ck_slack_delivery_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    event_type       VARCHAR2(40 CHAR)   NOT NULL,
    message_text     VARCHAR2(1000 CHAR) NOT NULL,
    delivery_status  VARCHAR2(10 CHAR)   NOT NULL,
    attempt_count    NUMBER(3)           DEFAULT 0 NOT NULL,
    next_attempt_at  TIMESTAMP(6),
    last_attempt_at  TIMESTAMP(6),
    last_http_status NUMBER(3),
    last_error       VARCHAR2(200 CHAR),
    created_at       TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    delivered_at     TIMESTAMP(6),

    CONSTRAINT pk_tenant_slack_delivery PRIMARY KEY (enter_cd, delivery_id),
    CONSTRAINT uq_tenant_slack_delivery_id UNIQUE (delivery_id),
    CONSTRAINT fk_slack_delivery_config FOREIGN KEY (tenant_id) REFERENCES tenant_slack_config (tenant_id),
    CONSTRAINT fk_slack_delivery_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_slack_delivery_status CHECK (delivery_status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_slack_delivery_attempts CHECK (attempt_count >= 0),
    CONSTRAINT ck_slack_delivery_next CHECK (delivery_status <> 'PENDING' OR next_attempt_at IS NOT NULL)
);

CREATE INDEX ix_slack_delivery_due ON tenant_slack_delivery (delivery_status, next_attempt_at);
CREATE INDEX ix_slack_delivery_tenant ON tenant_slack_delivery (tenant_id, delivery_id);
