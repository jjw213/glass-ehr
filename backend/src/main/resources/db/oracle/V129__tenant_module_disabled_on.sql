-- #428 모듈 읽기 전용 상태(켜짐 / 읽기 전용 / 꺼짐).
-- 운영자가 모듈을 바로 끈 날(enabled 'Y' → 'N'). 이 날부터 모듈 정책 READONLY_DAYS(V127)일 동안 조회만 된다.
-- 다시 켜면 비운다. 이 열이 없는 옛 'N' 행은 지금처럼 바로 꺼진 것으로 본다(DbTenantModuleResolver.lastOnDay).
ALTER TABLE tenant_module ADD (disabled_on DATE);

COMMENT ON COLUMN tenant_module.disabled_on IS '운영자가 바로 끈 날(Asia/Seoul). 그날부터 읽기 전용 기간 시작. 켜면 NULL';
