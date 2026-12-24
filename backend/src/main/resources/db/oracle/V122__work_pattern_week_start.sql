-- 근무유형별 1주 시작 요일 덮어쓰기 (#355).
--
-- 규칙
--   - 근로기준법 제2조 제1항 제7호는 1주를 "휴일을 포함한 7일"로만 정하고 시작 요일은 정하지 않는다(취업규칙으로 정함).
--   - 법인 기본값은 enter_setting 의 WEEK_START_DAY(적용시작일 이력, 기본 1 = 월요일)이다.
--   - week_start_dow: ISO 요일 1(월) ~ 7(일). NULL 이면 법인 기본값을 쓴다.
--   - 주 중간에 근무유형이 바뀌면 그 주는 바뀌기 전 경계를 끝까지 쓰고 다음 날부터 새 경계를 쓴다(WeekBoundary).
-- JPA 엔티티: com.glassehr.attendance.WorkPattern (ddl-auto: validate)

ALTER TABLE work_pattern ADD (
    week_start_dow NUMBER(1) NULL,
    CONSTRAINT ck_work_pattern_week_start CHECK (week_start_dow IS NULL OR week_start_dow BETWEEN 1 AND 7)
);

COMMENT ON COLUMN work_pattern.week_start_dow IS '1주 시작 요일 덮어쓰기(1=월~7=일, NULL=법인 기본값 WEEK_START_DAY, #355)';
