-- V137 (#430): 모듈을 해지했다가 다시 구독한 고객사의 비어 있는 기간(구독하지 않은 날들).
--
-- 이 마이그레이션이 하는 일
--   1. tenant_module_gap(고객사 단위, enter_cd 없음)을 만든다. 행 하나 = 그 모듈을 쓰지 않은 기간 [off_from, off_to].
--      운영자가 끝난 모듈을 다시 켤 때(OpsTenantService.setModule) 마지막으로 켜져 있던 날 다음 날 ~ 다시 켜진 날 전날을
--      넣는다. tenant_module 은 지금 구독 기간 한 줄뿐이라, 다시 켜면 앞 구독이 언제 끝났는지 이 테이블에만 남는다.
--   2. 근태(attendance)는 이 기간의 일별 집계를 만들지 않는다 — 출퇴근 기록이 없다고 결근으로 만들지 않는다.
-- 법령 수치 계산 없음.

CREATE TABLE tenant_module_gap (
    tenant_id   VARCHAR2(10 CHAR)  NOT NULL,
    module_id   VARCHAR2(20 CHAR)  NOT NULL,
    off_from    DATE               NOT NULL,
    off_to      DATE               NOT NULL,
    created_at  TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_module_gap PRIMARY KEY (tenant_id, module_id, off_from),
    CONSTRAINT fk_tenant_module_gap_module FOREIGN KEY (tenant_id, module_id)
        REFERENCES tenant_module (tenant_id, module_id),
    CONSTRAINT ck_tenant_module_gap_range CHECK (off_from <= off_to)
);

COMMENT ON TABLE tenant_module_gap IS '모듈 재구독 전 비어 있던 기간(#430). 근태는 이 기간을 집계·결근 처리하지 않는다';
COMMENT ON COLUMN tenant_module_gap.off_from IS '쓰지 않은 첫날(마지막 켜진 날 다음 날)';
COMMENT ON COLUMN tenant_module_gap.off_to IS '쓰지 않은 마지막 날(다시 켜진 날 전날)';
