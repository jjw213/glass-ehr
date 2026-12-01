-- 고객사 설정: 로그인 실패 잠금 (#172). 설계: docs/saas-design.md 1장 T6·3장
--
-- 이 마이그레이션이 하는 일
--   서버 설정 glassehr.auth.max-failed-attempts·lock-duration(application.yml, 서버 전체 하나)을 고객사마다 둘 수 있게
--   tenant 에 열 두 개를 더한다. NULL = 그 고객사는 서버 설정값(새 고객사의 기본값)을 쓴다. 기존 고객사는 모두 NULL
--   이라 지금 동작이 그대로다.
--     auth_max_failed_attempts  연속 비밀번호 실패 허용 횟수(이 횟수가 되면 잠금)
--     auth_lock_minutes         잠금 시간(분)
--     settings_updated_by       마지막으로 고객사 설정을 바꾼 로그인 아이디
--   입력 범위(횟수 3~10, 잠금 1~1440분)는 com.glassehr.tenant.TenantSettingKey 가 검사한다. DB 는 1 이상만 막는다.
--
-- 법정 수치가 아니라 운영 설정이다. 개인정보의 안전성 확보조치 기준은 '일정 횟수 이상 인증 실패 시 접근 제한'만 요구한다
-- (docs/auth-design.md 8장). 법령 수치 계산 없음.
-- JPA 엔티티 com.glassehr.tenant.Tenant 는 이 열을 매핑하지 않는다(TenantSettingRepository 가 JdbcTemplate 으로 읽고 쓴다).

ALTER TABLE tenant ADD (
    auth_max_failed_attempts NUMBER(3),
    auth_lock_minutes        NUMBER(5),
    settings_updated_by      VARCHAR2(50 CHAR)
);

ALTER TABLE tenant ADD CONSTRAINT ck_tenant_auth_attempts
    CHECK (auth_max_failed_attempts IS NULL OR auth_max_failed_attempts >= 1);
ALTER TABLE tenant ADD CONSTRAINT ck_tenant_auth_lock
    CHECK (auth_lock_minutes IS NULL OR auth_lock_minutes >= 1);
