-- 사용자 지원 전환: 대상자 메신저 시스템 알림 (#200). 설계: docs/support-login-design.md 5.1·6장
--
-- 이 마이그레이션이 하는 일
--   1. msg_message 에 msg_kind(USER·SUPPORT_LOGIN_START·SUPPORT_LOGIN_END)와 ref_id(시스템 메시지면 support_id)를 더한다.
--      기존 메시지는 모두 USER. 사용자 보내기 API 는 항상 USER 로 넣고, 시스템 메시지는 SupportLoginNotifier 만 넣는다.
--      메시지는 원래 추가만 한다(V030) — 시스템 메시지도 수정·삭제 API 가 없다.
--   2. msg_direct_thread: 같은 법인 두 사원의 1:1 대화방 한 개. (enter_cd, 작은 emp_id, 큰 emp_id) PK 로
--      같은 쌍의 방이 동시에 두 개 생기지 않게 막는다. 대화방 FK 는 법인이 들어간 복합 FK(V040 규칙).
-- 정규식에 중괄호를 쓰지 않는다(V006 참고). 법령 수치 계산 없음.

ALTER TABLE msg_message ADD (
    msg_kind VARCHAR2(20 CHAR) DEFAULT 'USER' NOT NULL,
    ref_id   NUMBER(15)
);
ALTER TABLE msg_message ADD CONSTRAINT ck_msg_message_kind
    CHECK (msg_kind IN ('USER', 'SUPPORT_LOGIN_START', 'SUPPORT_LOGIN_END'));
ALTER TABLE msg_message ADD CONSTRAINT ck_msg_message_ref
    CHECK ((msg_kind = 'USER' AND ref_id IS NULL) OR (msg_kind <> 'USER' AND ref_id IS NOT NULL));

CREATE TABLE msg_direct_thread (
    enter_cd    VARCHAR2(10 CHAR) NOT NULL
        CONSTRAINT ck_msg_direct_thread_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    emp_lo     NUMBER(10)        NOT NULL,
    emp_hi      NUMBER(10)        NOT NULL,
    thread_id   NUMBER(15)        NOT NULL,
    created_at  TIMESTAMP(6)      DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_msg_direct_thread PRIMARY KEY (enter_cd, emp_lo, emp_hi),
    CONSTRAINT uq_msg_direct_thread UNIQUE (enter_cd, thread_id),
    CONSTRAINT fk_msg_direct_thread_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_msg_direct_thread FOREIGN KEY (enter_cd, thread_id) REFERENCES msg_thread (enter_cd, thread_id),
    CONSTRAINT fk_msg_direct_lo FOREIGN KEY (enter_cd, emp_lo) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT fk_msg_direct_hi FOREIGN KEY (enter_cd, emp_hi) REFERENCES employee (enter_cd, emp_id),
    CONSTRAINT ck_msg_direct_order CHECK (emp_lo < emp_hi)
);
