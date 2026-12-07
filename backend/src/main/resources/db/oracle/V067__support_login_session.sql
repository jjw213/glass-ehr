-- 사용자 지원 전환: 권한과 전환 세션 (#197). 설계: docs/support-login-design.md 1.1·2.1
--
-- 이 마이그레이션이 하는 일
--   1. 전체 공통 권한 USER_SUPPORT_LOGIN(사용자 지원 전환)을 더하고 기본 역할 원본(app_role_permission)의 ADMIN·GROUP_ADMIN과
--      기존 고객사의 같은 역할(tenant_role_permission)에 연결한다(V063·V065 규칙). 고객사는 역할 화면에서 다른 역할에 줄 수 있다.
--   2. support_login_session: 관리자(actor)가 대상자(subject)로 전환한 한 번. 행은 지우지 않는다(추가만).
--      바꾸는 열은 ended_at·end_reason·notice_message_id·subject_ack_at 뿐이고 저장소가 IS NULL 조건부로 한 번만 바꾼다.
--      30분은 저장소 주인이 정한 운영값(glassehr.support-login.max-minutes, 법정 수치 아님)이라 열에 넣지 않고 expires_at 만 둔다.
--      진행 중 전환은 관리자(법인·아이디)당 하나: 함수 기반 유일 인덱스(ended_at IS NULL 인 행만 키가 생긴다).
-- 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 계산 없음.

INSERT INTO app_permission (perm_code, perm_name) VALUES ('USER_SUPPORT_LOGIN', '사용자 지원 전환');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('ADMIN', 'USER_SUPPORT_LOGIN');
INSERT INTO app_role_permission (role_code, perm_code) VALUES ('GROUP_ADMIN', 'USER_SUPPORT_LOGIN');
INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)
SELECT tenant_id, role_code, 'USER_SUPPORT_LOGIN' FROM tenant_role WHERE role_code IN ('ADMIN', 'GROUP_ADMIN');

CREATE TABLE support_login_session (
    support_id        NUMBER(15) GENERATED ALWAYS AS IDENTITY,
    tenant_id         VARCHAR2(10 CHAR)  NOT NULL,
    enter_cd          VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT ck_support_login_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    actor_login_id    VARCHAR2(50 CHAR)  NOT NULL,
    actor_enter_cd    VARCHAR2(10 CHAR)  NOT NULL,
    actor_emp_id      NUMBER(12)         NOT NULL,
    actor_name        VARCHAR2(100 CHAR) NOT NULL,
    subject_login_id  VARCHAR2(50 CHAR)  NOT NULL,
    subject_emp_id    NUMBER(12)         NOT NULL,
    subject_name      VARCHAR2(100 CHAR) NOT NULL,
    actor_perms       VARCHAR2(1000 CHAR) NOT NULL,
    subject_perms     VARCHAR2(1000 CHAR) NOT NULL,
    reason            VARCHAR2(500 CHAR) NOT NULL,
    started_at        TIMESTAMP(6)       NOT NULL,
    expires_at        TIMESTAMP(6)       NOT NULL,
    ended_at          TIMESTAMP(6),
    end_reason        VARCHAR2(20 CHAR),
    notice_message_id NUMBER(15),
    subject_ack_at    TIMESTAMP(6),
    client_ip         VARCHAR2(45 CHAR),

    CONSTRAINT pk_support_login_session PRIMARY KEY (enter_cd, support_id),
    CONSTRAINT fk_support_login_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT fk_support_login_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT ck_support_login_reason CHECK (LENGTH(TRIM(reason)) >= 5),
    CONSTRAINT ck_support_login_expires CHECK (expires_at > started_at),
    CONSTRAINT ck_support_login_end_reason CHECK (end_reason IN
        ('MANUAL', 'EXPIRED', 'LOGOUT', 'ROLE_CHANGED', 'SESSION_LOST')),
    CONSTRAINT ck_support_login_ended CHECK ((ended_at IS NULL AND end_reason IS NULL)
        OR (ended_at IS NOT NULL AND end_reason IS NOT NULL)),
    CONSTRAINT ck_support_login_not_self CHECK (NOT (actor_enter_cd = enter_cd AND actor_login_id = subject_login_id))
);

CREATE UNIQUE INDEX uq_support_login_active ON support_login_session (
    CASE WHEN ended_at IS NULL THEN actor_enter_cd END,
    CASE WHEN ended_at IS NULL THEN actor_login_id END);
CREATE INDEX ix_support_login_subject ON support_login_session (enter_cd, subject_login_id, started_at);
CREATE INDEX ix_support_login_open ON support_login_session (ended_at, expires_at);
