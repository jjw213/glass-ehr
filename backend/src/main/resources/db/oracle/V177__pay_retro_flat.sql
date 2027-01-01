-- #570 원 귀속월 단일세율로 신고 시 과세로 전환하는 비과세 차액. 기존 소급 내역은 일반 구분을 유지한다.
ALTER TABLE pay_retro_line ADD (
    flat_nontax_diff NUMBER(15) DEFAULT 0 NOT NULL,
    CONSTRAINT ck_pay_retro_flat_diff CHECK (flat_nontax_diff BETWEEN 0 AND nontax_diff)
);
