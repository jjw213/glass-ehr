-- 고객사별 모듈 구독(대메뉴 켜기·끄기) (#154). 설계: docs/saas-design.md 2.4
--
-- 이 마이그레이션이 하는 일
--   1. tenant_module(고객사 단위 데이터, enter_cd 없음)을 만든다. 행 하나 = 고객사가 그 모듈을 구독하는 기간.
--   2. 기존 고객사 T001 은 모든 모듈을 켠다(saas-design.md 2.5).
--
-- module_id 는 프론트 nav.ts 의 ModuleId 와 같은 값이다(서버 상수 com.glassehr.tenant.TenantModules, 일치 검사 테스트
--   TenantModulesTest). 값을 더하면 이 CHECK·서버 상수·nav.ts 를 함께 바꾼다.
-- 필수 모듈(home·hr·settings·system)은 끌 수 없다: enabled = 'Y', ends_at 없음만 허용한다. 애플리케이션도 필수 모듈은
--   행과 상관없이 늘 켠 것으로 본다(행이 없는 고객사도 기본 기능은 쓴다).
-- 그 밖의 모듈은 enabled = 'Y' 이고 started_at <= 오늘(Asia/Seoul) <= ends_at(없으면 끝 없음)일 때 켜진 것이다.
--   행이 없으면 꺼진 것이다. 구독을 끊어도 데이터는 지우지 않는다(2.4).
-- 켜기·끄기 화면·API 는 운영자 콘솔 이슈에서 만든다. 지금은 마이그레이션·시드로만 바꾼다.
-- 법령 수치 계산 없음.

CREATE TABLE tenant_module (
    tenant_id   VARCHAR2(10 CHAR)  NOT NULL,
    module_id   VARCHAR2(20 CHAR)  NOT NULL,
    enabled     CHAR(1 CHAR)       DEFAULT 'Y' NOT NULL,
    started_at  DATE               NOT NULL,
    ends_at     DATE,
    created_at  TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    updated_at  TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_module PRIMARY KEY (tenant_id, module_id),
    CONSTRAINT fk_tenant_module_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_tenant_module_id CHECK (module_id IN
        ('home', 'hr', 'attendance', 'payroll', 'approval', 'messages', 'system', 'settings')),
    CONSTRAINT ck_tenant_module_enabled CHECK (enabled IN ('Y', 'N')),
    CONSTRAINT ck_tenant_module_period CHECK (ends_at IS NULL OR ends_at >= started_at),
    CONSTRAINT ck_tenant_module_required CHECK (module_id NOT IN ('home', 'hr', 'settings', 'system')
        OR (enabled = 'Y' AND ends_at IS NULL))
);

-- 기존 고객사 T001 은 모든 모듈 구독(saas-design.md 2.5).
INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)
SELECT t.tenant_id, m.module_id, 'Y', TRUNC(t.created_at)
FROM tenant t
CROSS JOIN (SELECT 'home' AS module_id FROM dual UNION ALL SELECT 'hr' FROM dual
    UNION ALL SELECT 'attendance' FROM dual UNION ALL SELECT 'payroll' FROM dual
    UNION ALL SELECT 'approval' FROM dual UNION ALL SELECT 'messages' FROM dual
    UNION ALL SELECT 'system' FROM dual UNION ALL SELECT 'settings' FROM dual) m
WHERE t.tenant_id = 'T001';
