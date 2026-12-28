-- #421 임금명세서 공개(교부)와 직원 열람 기록(docs/payroll-design.md 8.1·8.4).
--   명세서 내용은 따로 저장하지 않고 급여대장 확정본(V152 pay_ledger_*)을 그대로 읽는다(확정 뒤 행을 고치지 않으므로
--   같은 확정본이면 언제 열어도 같은 명세서다).
--   공개는 차수 단위 한 줄. confirm_no 는 공개할 때의 마지막 확정본 번호 — 확정을 되돌렸다가 다시 확정하면 번호가 달라져
--   다시 공개하기 전까지 직원에게 보이지 않는다. 공개 취소는 canceled_at 을 채운다(행을 지우지 않음).
--   publish_at 은 직원에게 보이기 시작하는 시각(Asia/Seoul). 공개를 누른 시각(published_at)보다 늦을 수 있다(예약 공개).
--   임금명세서 교부 근거: 근로기준법 제48조 제2항, 기재사항: 같은 법 시행령 제27조의2(두 조문 모두 원문 미확인 — PR 참고).
-- 법정 수치 없음. 금액 칸 없음.

CREATE TABLE pay_slip_publish (
    enter_cd       VARCHAR2(10 CHAR)  NOT NULL,
    run_id         NUMBER(15)         NOT NULL,
    confirm_no     NUMBER(5)          NOT NULL,
    publish_at     TIMESTAMP(6)       NOT NULL,
    published_by   VARCHAR2(50 CHAR)  NOT NULL,
    published_at   TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    canceled_by    VARCHAR2(50 CHAR),
    canceled_at    TIMESTAMP(6),

    CONSTRAINT pk_pay_slip_publish PRIMARY KEY (enter_cd, run_id),
    CONSTRAINT ck_pay_slip_publish_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_slip_publish_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_slip_publish_confirm FOREIGN KEY (enter_cd, run_id, confirm_no)
        REFERENCES pay_ledger_confirm (enter_cd, run_id, confirm_no),
    CONSTRAINT ck_pay_slip_publish_cancel CHECK ((canceled_at IS NULL AND canceled_by IS NULL)
        OR (canceled_at IS NOT NULL AND canceled_by IS NOT NULL))
);

-- 직원 본인 열람 기록(차수·사원당 한 줄). 처음·마지막 열람 시각과 횟수. 담당자 화면의 열람 현황에 쓴다.
CREATE TABLE pay_slip_view (
    enter_cd         VARCHAR2(10 CHAR)  NOT NULL,
    run_id           NUMBER(15)         NOT NULL,
    emp_id           NUMBER(15)         NOT NULL,
    first_viewed_at  TIMESTAMP(6)       NOT NULL,
    last_viewed_at   TIMESTAMP(6)       NOT NULL,
    view_count       NUMBER(9)          DEFAULT 1 NOT NULL,

    CONSTRAINT pk_pay_slip_view PRIMARY KEY (enter_cd, run_id, emp_id),
    CONSTRAINT ck_pay_slip_view_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_slip_view_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_slip_view_run FOREIGN KEY (enter_cd, run_id) REFERENCES pay_run (enter_cd, run_id),
    CONSTRAINT ck_pay_slip_view_count CHECK (view_count >= 1)
);

-- 명세서 공개 알림(ref_id = run_id). 금액은 넣지 않는다.
ALTER TABLE msg_message DROP CONSTRAINT ck_msg_message_kind;
ALTER TABLE msg_message ADD CONSTRAINT ck_msg_message_kind
    CHECK (msg_kind IN ('USER', 'SUPPORT_LOGIN_START', 'SUPPORT_LOGIN_END', 'LEAVE_PROMO_REFUSAL',
        'LEAVE_PROMO_REMIND', 'CONTRACT_DELIVERY', 'CONTRACT_DELIVERY_REMIND', 'LEAVE_PROMO_ALERT', 'ACCOUNT_NOTICE',
        'PAYSLIP_PUBLISH'));
