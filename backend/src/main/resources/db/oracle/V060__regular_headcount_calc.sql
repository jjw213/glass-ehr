-- 상시근로자 수 산정 도우미(#173)용 legal_rate 항목코드 등록. V003·V005·V015 와 같은 원칙: 항목만 등록하고 값(legal_rate 행)은
-- 넣지 않는다. 값은 seed/legal_rate_scope.sql(법령 데이터 PR #194, 사람 승인 머지)로 넣는다.
-- 코드 목록은 com.glassehr.legalrate.LegalRateItem 과 같아야 한다(LegalRateItemRegistrationTest).
-- 미달 일수 비율(2분의 1)을 비율 그대로 두기 위해 단위 RATIO 를 추가한다. 기존 단위는 모두 유지한다.
-- (seed/legal_rate_scope.sql 의 오류 문구는 이 항목 등록을 'V059'로 적었지만 V059 는 #176 이 먼저 써서 이 파일은 V060 이다.)

ALTER TABLE legal_rate_item DROP CONSTRAINT ck_legal_rate_item_unit;
ALTER TABLE legal_rate_item ADD CONSTRAINT ck_legal_rate_item_unit
    CHECK (unit IN ('PERCENT', 'HOURS', 'DAYS', 'MONTHS', 'YEARS', 'HOUR_OF_DAY', 'WEEKS', 'COUNT', 'MINUTES', 'RATIO'));

-- 근로기준법 제11조 제3항, 시행령 제7조의2 제1항: 산정 사유 발생일 전 1개월(산정 기간)
INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis) VALUES
    ('REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS', '상시근로자 수 산정 기간(사유 발생일 전 개월 수)', 'MONTHS',
     '근로기준법 제11조 제3항, 시행령 제7조의2 제1항');
-- 근로기준법 시행령 제7조의2 제2항 제1호·제2호: 법 적용 기준 미달 일수의 가동 일수 대비 비율(2분의 1)
INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis) VALUES
    ('REGULAR_HEADCOUNT_UNDER_DAYS_RATIO', '상시근로자 수 산정 미달 일수 비율(가동 일수 대비)', 'RATIO',
     '근로기준법 시행령 제7조의2 제2항');
