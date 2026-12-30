-- #494 급여항목 버전별 무급 휴직 기간 지급 여부
ALTER TABLE pay_item ADD (
    pay_during_leave_yn CHAR(1) DEFAULT 'N' NOT NULL
        CONSTRAINT ck_pay_item_pay_during_leave CHECK (pay_during_leave_yn IN ('Y', 'N'))
);
COMMENT ON COLUMN pay_item.pay_during_leave_yn IS '무급 휴직 기간에도 월 지급액 유지(Y). 입퇴사 일할 여부와 별개';

-- 확정본에 보관해 재계산해도 이전 명세서 대상이 변하지 않는다.
ALTER TABLE pay_ledger_emp ADD (
    unpaid_leave_yn CHAR(1) DEFAULT 'N' NOT NULL
        CONSTRAINT ck_ledger_emp_unpaid CHECK (unpaid_leave_yn IN ('Y', 'N'))
);
