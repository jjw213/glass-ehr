-- V102 (#257): 로그인 화면 비밀번호 찾기(회사 메일로 재설정 링크). 저장소 주인 결정 2026-12-07.
--
-- password_reset_token: 재설정 링크 토큰. 토큰 원문(무작위 32바이트)은 메일 링크에만 있고, 서버에는 SHA-256 해시(16진수 64자)만
--   둔다. 30분 만료(expires_at), 1회용(used_at), 같은 계정이 새로 요청하면 이전 토큰을 무효(revoked_at)로 한다.
--   계정은 (고객사, 법인, 아이디)로 묶어 다른 고객사·법인 주소에서 쓸 수 없게 한다. 링크로는 해시만 알 수 있어 해시는 유일하다.
-- password_reset_request: 요청 횟수 제한용(같은 계정·같은 IP, 15분). 식별된 고객사의 쓸 수 있는 법인 요청만 남기고,
--   그 안에서는 계정이 없어도 같은 응답을 주려고 함께 센다. 입력한 아이디와 IP 만 두고, 하루 지난 행은 새 요청 때 지운다.
--   메일 주소·토큰은 두지 않는다.
-- 시간 값(30분·15분·횟수)은 법령 수치가 아니라 운영 설정이다.

CREATE TABLE password_reset_token (
    enter_cd     VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT fk_pw_reset_token_enter REFERENCES enter_company (enter_cd)
        CONSTRAINT ck_pw_reset_token_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    token_hash   VARCHAR2(64 CHAR)  NOT NULL,
    tenant_id    VARCHAR2(10 CHAR)  NOT NULL,
    login_id     VARCHAR2(50 CHAR)  NOT NULL,
    created_at   TIMESTAMP(6)       NOT NULL,
    expires_at   TIMESTAMP(6)       NOT NULL,
    used_at      TIMESTAMP(6),
    revoked_at   TIMESTAMP(6),

    -- app_user 외래키는 두지 않는다(계정 삭제 작업을 막지 않게). 계정이 없어진 토큰은 확인 때 무효로 본다.
    CONSTRAINT pk_password_reset_token PRIMARY KEY (enter_cd, token_hash),
    CONSTRAINT uq_password_reset_token_hash UNIQUE (token_hash)
);

CREATE INDEX ix_pw_reset_token_user ON password_reset_token (enter_cd, login_id);

CREATE TABLE password_reset_request (
    enter_cd      VARCHAR2(10 CHAR)  NOT NULL
        CONSTRAINT fk_pw_reset_req_enter REFERENCES enter_company (enter_cd)
        CONSTRAINT ck_pw_reset_req_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    request_id    NUMBER(19) GENERATED ALWAYS AS IDENTITY,
    tenant_id     VARCHAR2(10 CHAR)  NOT NULL,
    login_id      VARCHAR2(50 CHAR)  NOT NULL,
    client_ip     VARCHAR2(45 CHAR),
    requested_at  TIMESTAMP(6)       NOT NULL,

    CONSTRAINT pk_password_reset_request PRIMARY KEY (enter_cd, request_id)
);

CREATE INDEX ix_pw_reset_req_account ON password_reset_request (enter_cd, login_id, requested_at);
CREATE INDEX ix_pw_reset_req_ip ON password_reset_request (enter_cd, client_ip, requested_at);
