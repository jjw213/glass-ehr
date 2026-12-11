-- 고객사별 모듈 하위 옵션 구독 (#283). 설계: docs/saas-design.md 2.4(모듈 구독)의 하위 단위
--
-- 이 마이그레이션이 하는 일
--   1. tenant_module_option(고객사 단위 데이터, enter_cd 없음)을 만든다. 행 하나 = 고객사가 그 옵션을 구독하는 기간.
--
-- option_key 는 '부모모듈.옵션' 형식이다(부모 모듈 = 점 앞부분, tenant_module.module_id 값).
--   서버 상수 com.glassehr.tenant.TenantModuleOptions·프론트 nav.ts 의 MODULE_OPTIONS 와 같은 값이다
--   (일치 검사 테스트 TenantModuleOptionsTest). 값을 더하면 이 CHECK·서버 상수·nav.ts 를 함께 바꾼다.
-- 옵션이 켜진 것 = enabled = 'Y' 이고 started_at <= 오늘(Asia/Seoul) <= ends_at(없으면 끝 없음)이며, 부모 모듈도 그날 켜져
--   있을 때다. 부모 모듈이 꺼지거나 기간이 끝나면 옵션 행과 상관없이 꺼진 것으로 본다(애플리케이션 DbTenantModuleResolver).
--   행이 없으면 꺼진 것이다. 끈 행도 지우지 않는다(모듈과 같음).
-- 지금은 판매할 옵션이 없다. attendance.demo_option 은 구조 시험용 키이고 화면에 노출하지 않는다.
--   첫 판매 옵션(attendance.mobile_app, 앱 출퇴근)은 앱 출시 때 더한다.
-- 기존 고객사에는 행을 넣지 않는다(시험용 옵션만 있으므로). 체험 고객사는 생성 때 모든 옵션을 켠다(TrialService).
-- 법령 수치 계산 없음.

CREATE TABLE tenant_module_option (
    tenant_id   VARCHAR2(10 CHAR)  NOT NULL,
    option_key  VARCHAR2(60 CHAR)  NOT NULL,
    enabled     CHAR(1 CHAR)       DEFAULT 'Y' NOT NULL,
    started_at  DATE               NOT NULL,
    ends_at     DATE,
    created_at  TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,
    updated_at  TIMESTAMP(6)       DEFAULT SYSTIMESTAMP NOT NULL,

    CONSTRAINT pk_tenant_module_option PRIMARY KEY (tenant_id, option_key),
    CONSTRAINT fk_tenant_module_option_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (tenant_id),
    CONSTRAINT ck_tenant_module_option_key CHECK (option_key IN
        ('attendance.demo_option')),
    CONSTRAINT ck_tenant_module_option_enabled CHECK (enabled IN ('Y', 'N')),
    CONSTRAINT ck_tenant_module_option_period CHECK (ends_at IS NULL OR ends_at >= started_at)
);
