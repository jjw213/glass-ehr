-- #562 2026 귀속 근로소득 연말정산. 확인 2027-01-01. 사람 승인 전 운영 적용 금지.
-- 소득세법 제5조제1항. 종료일 제외. 2026년에는 윤일이 없다. 다른 귀속연도에는 이 판을 사용하지 않는다.
-- 미등록 구간 상한은 무한대다. 적용 조건·환산 근거는 docs/legal-rate-seed-sources.md 참조.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_1_UPPER_WON', '근로소득공제 1구간 총급여 상한', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_1_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 5000000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_1_BASE_WON', '근로소득공제 1구간 기초액', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_1_BASE_WON', DATE '2026-01-01', DATE '2027-01-01', 0, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_1_RATE_PERCENT', '근로소득공제 1구간 초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_1_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 70, 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_2_UPPER_WON', '근로소득공제 2구간 총급여 상한', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_2_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 15000000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_2_BASE_WON', '근로소득공제 2구간 기초액', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_2_BASE_WON', DATE '2026-01-01', DATE '2027-01-01', 3500000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_2_RATE_PERCENT', '근로소득공제 2구간 초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_2_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 40, 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_3_UPPER_WON', '근로소득공제 3구간 총급여 상한', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_3_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 45000000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_3_BASE_WON', '근로소득공제 3구간 기초액', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_3_BASE_WON', DATE '2026-01-01', DATE '2027-01-01', 7500000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_3_RATE_PERCENT', '근로소득공제 3구간 초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_3_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_4_UPPER_WON', '근로소득공제 4구간 총급여 상한', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_4_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 100000000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_4_BASE_WON', '근로소득공제 4구간 기초액', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_4_BASE_WON', DATE '2026-01-01', DATE '2027-01-01', 12000000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_4_RATE_PERCENT', '근로소득공제 4구간 초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_4_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 5, 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_5_BASE_WON', '근로소득공제 5구간 기초액', 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_5_BASE_WON', DATE '2026-01-01', DATE '2027-01-01', 14750000, 'WON',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_BRACKET_5_RATE_PERCENT', '근로소득공제 5구간 초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_BRACKET_5_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 2, 'PERCENT',
        '재정경제부 소득세법 제47조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_DEDUCTION_MAX_WON', '근로소득공제 한도', 'WON',
        '재정경제부 소득세법 제47조제1항 단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_DEDUCTION_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 20000000, 'WON',
        '재정경제부 소득세법 제47조제1항 단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_1_UPPER_WON', '종합소득세 1구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_1_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 14000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_1_RATE_PERCENT', '종합소득세 1구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_1_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 6, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_1_PROGRESSIVE_DEDUCTION_WON', '종합소득세 1구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_1_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 0, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_2_UPPER_WON', '종합소득세 2구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_2_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 50000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_2_RATE_PERCENT', '종합소득세 2구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_2_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_2_PROGRESSIVE_DEDUCTION_WON', '종합소득세 2구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_2_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 1260000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_3_UPPER_WON', '종합소득세 3구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_3_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 88000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_3_RATE_PERCENT', '종합소득세 3구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_3_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 24, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_3_PROGRESSIVE_DEDUCTION_WON', '종합소득세 3구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_3_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 5760000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_4_UPPER_WON', '종합소득세 4구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_4_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 150000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_4_RATE_PERCENT', '종합소득세 4구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_4_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 35, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_4_PROGRESSIVE_DEDUCTION_WON', '종합소득세 4구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_4_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 15440000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_5_UPPER_WON', '종합소득세 5구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_5_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 300000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_5_RATE_PERCENT', '종합소득세 5구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_5_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 38, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_5_PROGRESSIVE_DEDUCTION_WON', '종합소득세 5구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_5_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 19940000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_6_UPPER_WON', '종합소득세 6구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_6_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 500000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_6_RATE_PERCENT', '종합소득세 6구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_6_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 40, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_6_PROGRESSIVE_DEDUCTION_WON', '종합소득세 6구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_6_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 25940000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_7_UPPER_WON', '종합소득세 7구간 과세표준 상한', 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_7_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 1000000000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_7_RATE_PERCENT', '종합소득세 7구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_7_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 42, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_7_PROGRESSIVE_DEDUCTION_WON', '종합소득세 7구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_7_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 35940000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_8_RATE_PERCENT', '종합소득세 8구간 세율', 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_8_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 45, 'PERCENT',
        '재정경제부 소득세법 제55조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_TAX_BRACKET_8_PROGRESSIVE_DEDUCTION_WON', '종합소득세 8구간 누진공제액', 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제55조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_TAX_BRACKET_8_PROGRESSIVE_DEDUCTION_WON', DATE '2026-01-01', DATE '2027-01-01', 65940000, 'WON',
        '재정경제부 소득세법 제55조제1항 표 환산 · 국세청 종합소득세율 표 대조(2023~2025년 귀속 비교용) https://www.nts.go.kr/nts/cm/cntnts/cntntsView.do?cntntsId=7667&mi=2226 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제55조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PERSONAL_BASIC_PER_PERSON_WON', '기본공제 1인당', 'WON',
        '재정경제부 소득세법 제50조제1항제1호~제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제50조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PERSONAL_BASIC_PER_PERSON_WON', DATE '2026-01-01', DATE '2027-01-01', 1500000, 'WON',
        '재정경제부 소득세법 제50조제1항제1호~제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제50조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DEPENDENT_INCOME_LIMIT_WON', '배우자·부양가족 소득금액 상한', 'WON',
        '재정경제부 소득세법 제50조제1항제2호·제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제50조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DEPENDENT_INCOME_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 1000000, 'WON',
        '재정경제부 소득세법 제50조제1항제2호·제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제50조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DEPENDENT_WAGE_ONLY_LIMIT_WON', '근로소득만 있는 경우 총급여 상한', 'WON',
        '재정경제부 소득세법 제50조제1항제2호·제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제50조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DEPENDENT_WAGE_ONLY_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 5000000, 'WON',
        '재정경제부 소득세법 제50조제1항제2호·제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제50조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DEPENDENT_AGE_CHILD', '직계비속 등 나이 상한', 'COUNT',
        '재정경제부 소득세법 제50조제1항제3호나목 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제50조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DEPENDENT_AGE_CHILD', DATE '2026-01-01', DATE '2027-01-01', 20, 'COUNT',
        '재정경제부 소득세법 제50조제1항제3호나목 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제50조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DEPENDENT_AGE_PARENT', '직계존속 나이 하한', 'COUNT',
        '재정경제부 소득세법 제50조제1항제3호가목 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제50조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DEPENDENT_AGE_PARENT', DATE '2026-01-01', DATE '2027-01-01', 60, 'COUNT',
        '재정경제부 소득세법 제50조제1항제3호가목 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제50조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PERSONAL_ADD_ELDERLY_WON', '경로우대 추가공제', 'WON',
        '재정경제부 소득세법 제51조제1항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제51조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PERSONAL_ADD_ELDERLY_WON', DATE '2026-01-01', DATE '2027-01-01', 1000000, 'WON',
        '재정경제부 소득세법 제51조제1항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제51조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PERSONAL_ADD_DISABLED_WON', '장애인 추가공제', 'WON',
        '재정경제부 소득세법 제51조제1항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제51조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PERSONAL_ADD_DISABLED_WON', DATE '2026-01-01', DATE '2027-01-01', 2000000, 'WON',
        '재정경제부 소득세법 제51조제1항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제51조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PERSONAL_ADD_WOMAN_WON', '부녀자 추가공제', 'WON',
        '재정경제부 소득세법 제51조제1항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제51조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PERSONAL_ADD_WOMAN_WON', DATE '2026-01-01', DATE '2027-01-01', 500000, 'WON',
        '재정경제부 소득세법 제51조제1항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제51조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PERSONAL_ADD_SINGLE_PARENT_WON', '한부모 추가공제', 'WON',
        '재정경제부 소득세법 제51조제1항제6호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제51조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PERSONAL_ADD_SINGLE_PARENT_WON', DATE '2026-01-01', DATE '2027-01-01', 1000000, 'WON',
        '재정경제부 소득세법 제51조제1항제6호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제51조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PERSONAL_ELDERLY_AGE', '경로우대 하한', 'COUNT',
        '재정경제부 소득세법 제51조제1항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제51조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PERSONAL_ELDERLY_AGE', DATE '2026-01-01', DATE '2027-01-01', 70, 'COUNT',
        '재정경제부 소득세법 제51조제1항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제51조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_WOMAN_DEDUCTION_INCOME_LIMIT_WON', '부녀자 종합소득금액 상한', 'WON',
        '재정경제부 소득세법 제51조제1항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제51조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_WOMAN_DEDUCTION_INCOME_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 30000000, 'WON',
        '재정경제부 소득세법 제51조제1항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제51조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_TAX_UPPER_WON', '근로소득세액공제 산출세액 분기점', 'WON',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_TAX_UPPER_WON', DATE '2026-01-01', DATE '2027-01-01', 1300000, 'WON',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_RATE_1_PERCENT', '산출세액 이하 구간 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_RATE_1_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 55, 'PERCENT',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_RATE_2_PERCENT', '산출세액 초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_RATE_2_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 30, 'PERCENT',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_BASE_2_WON', '초과 구간 기초액', 'WON',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_BASE_2_WON', DATE '2026-01-01', DATE '2027-01-01', 715000, 'WON',
        '재정경제부 소득세법 제59조제1항 표 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_WAGE_UPPER_1_WON', '근로소득세액공제 급여 1구간 상한', 'WON',
        '재정경제부 소득세법 제59조제2항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_WAGE_UPPER_1_WON', DATE '2026-01-01', DATE '2027-01-01', 33000000, 'WON',
        '재정경제부 소득세법 제59조제2항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_BASE_1_WON', '근로소득세액공제 급여 1구간 한도 기초액', 'WON',
        '재정경제부 소득세법 제59조제2항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_BASE_1_WON', DATE '2026-01-01', DATE '2027-01-01', 740000, 'WON',
        '재정경제부 소득세법 제59조제2항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_WAGE_UPPER_2_WON', '근로소득세액공제 급여 2구간 상한', 'WON',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_WAGE_UPPER_2_WON', DATE '2026-01-01', DATE '2027-01-01', 70000000, 'WON',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_BASE_2_WON', '근로소득세액공제 급여 2구간 한도 기초액', 'WON',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_BASE_2_WON', DATE '2026-01-01', DATE '2027-01-01', 740000, 'WON',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_FLOOR_2_WON', '근로소득세액공제 급여 2구간 한도 하한', 'WON',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_FLOOR_2_WON', DATE '2026-01-01', DATE '2027-01-01', 660000, 'WON',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_REDUCTION_2_PERCENT', '근로소득세액공제 급여 2구간 한도 감소율', 'PERCENT',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_REDUCTION_2_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 0.8, 'PERCENT',
        '재정경제부 소득세법 제59조제2항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_WAGE_UPPER_3_WON', '근로소득세액공제 급여 3구간 상한', 'WON',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_WAGE_UPPER_3_WON', DATE '2026-01-01', DATE '2027-01-01', 120000000, 'WON',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_BASE_3_WON', '근로소득세액공제 급여 3구간 한도 기초액', 'WON',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_BASE_3_WON', DATE '2026-01-01', DATE '2027-01-01', 660000, 'WON',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_FLOOR_3_WON', '근로소득세액공제 급여 3구간 한도 하한', 'WON',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_FLOOR_3_WON', DATE '2026-01-01', DATE '2027-01-01', 500000, 'WON',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_REDUCTION_3_PERCENT', '근로소득세액공제 급여 3구간 한도 감소율', 'PERCENT',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_REDUCTION_3_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 50, 'PERCENT',
        '재정경제부 소득세법 제59조제2항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_BASE_4_WON', '근로소득세액공제 급여 4구간 한도 기초액', 'WON',
        '재정경제부 소득세법 제59조제2항제4호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_BASE_4_WON', DATE '2026-01-01', DATE '2027-01-01', 500000, 'WON',
        '재정경제부 소득세법 제59조제2항제4호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_LIMIT_FLOOR_4_WON', '근로소득세액공제 급여 4구간 한도 하한', 'WON',
        '재정경제부 소득세법 제59조제2항제4호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_LIMIT_FLOOR_4_WON', DATE '2026-01-01', DATE '2027-01-01', 200000, 'WON',
        '재정경제부 소득세법 제59조제2항제4호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EARNED_TAX_CREDIT_REDUCTION_4_PERCENT', '근로소득세액공제 급여 4구간 한도 감소율', 'PERCENT',
        '재정경제부 소득세법 제59조제2항제4호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EARNED_TAX_CREDIT_REDUCTION_4_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 50, 'PERCENT',
        '재정경제부 소득세법 제59조제2항제4호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_1_WON', '1명 자녀 공제 합계', 'WON',
        '재정경제부 소득세법 제59조의2제1항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_1_WON', DATE '2026-01-01', DATE '2027-01-01', 250000, 'WON',
        '재정경제부 소득세법 제59조의2제1항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_BIRTH_ADOPTION_1_WON', '출산·입양 1번째', 'WON',
        '재정경제부 소득세법 제59조의2제3항제1호 · 법률 제22151호 부칙 제21조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_BIRTH_ADOPTION_1_WON', DATE '2026-01-01', DATE '2027-01-01', 300000, 'WON',
        '재정경제부 소득세법 제59조의2제3항제1호 · 법률 제22151호 부칙 제21조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_2_WON', '2명 자녀 공제 합계', 'WON',
        '재정경제부 소득세법 제59조의2제1항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_2_WON', DATE '2026-01-01', DATE '2027-01-01', 550000, 'WON',
        '재정경제부 소득세법 제59조의2제1항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_BIRTH_ADOPTION_2_WON', '출산·입양 2번째', 'WON',
        '재정경제부 소득세법 제59조의2제3항제2호 · 법률 제22151호 부칙 제21조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_BIRTH_ADOPTION_2_WON', DATE '2026-01-01', DATE '2027-01-01', 500000, 'WON',
        '재정경제부 소득세법 제59조의2제3항제2호 · 법률 제22151호 부칙 제21조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_3_WON', '셋째부터 추가 1명당', 'WON',
        '재정경제부 소득세법 제59조의2제1항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_3_WON', DATE '2026-01-01', DATE '2027-01-01', 400000, 'WON',
        '재정경제부 소득세법 제59조의2제1항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_BIRTH_ADOPTION_3_WON', '출산·입양 셋째 이상', 'WON',
        '재정경제부 소득세법 제59조의2제3항제3호 · 법률 제22151호 부칙 제21조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_BIRTH_ADOPTION_3_WON', DATE '2026-01-01', DATE '2027-01-01', 700000, 'WON',
        '재정경제부 소득세법 제59조의2제3항제3호 · 법률 제22151호 부칙 제21조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CHILD_CREDIT_MIN_AGE', '2026 귀속 자녀·손자녀 나이 하한', 'COUNT',
        '재정경제부 소득세법 제59조의2제1항 · 법률 제21548호 부칙 제1조·제2조제1항·제2항제1호 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CHILD_CREDIT_MIN_AGE', DATE '2026-01-01', DATE '2027-01-01', 9, 'COUNT',
        '재정경제부 소득세법 제59조의2제1항 · 법률 제21548호 부칙 제1조·제2조제1항·제2항제1호 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_RATE_PERCENT', '연금계좌 일반 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 12, 'PERCENT',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_HIGH_RATE_PERCENT', '연금계좌 우대 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_HIGH_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_WAGE_LIMIT_WON', '근로소득만 있는 경우 우대 총급여 상한', 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_WAGE_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 55000000, 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_INCOME_LIMIT_WON', '우대 종합소득금액 상한', 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_INCOME_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 45000000, 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_SAVINGS_MAX_WON', '연금저축 납입액 한도', 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_SAVINGS_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 6000000, 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_TOTAL_MAX_WON', '연금저축·퇴직연금 합산 납입액 한도', 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_TOTAL_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 9000000, 'WON',
        '재정경제부 소득세법 제59조의3제1항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_ISA_RATE_PERCENT', 'ISA 전환액 추가 한도 산정률', 'PERCENT',
        '재정경제부 소득세법 제59조의3제3항·제4항 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_ISA_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 10, 'PERCENT',
        '재정경제부 소득세법 제59조의3제3항·제4항 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_PENSION_ACCOUNT_CREDIT_ISA_MAX_WON', 'ISA 전환 추가 한도 상한', 'WON',
        '재정경제부 소득세법 제59조의3제3항·제4항 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_PENSION_ACCOUNT_CREDIT_ISA_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 3000000, 'WON',
        '재정경제부 소득세법 제59조의3제3항·제4항 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의3', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_LEASE_RATE_PERCENT', '주택임차차입금 원리금 공제율', 'PERCENT',
        '재정경제부 소득세법 제52조제4항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_LEASE_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 40, 'PERCENT',
        '재정경제부 소득세법 제52조제4항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_LEASE_SAVINGS_MAX_WON', '임차차입금·주택마련저축 합산 한도', 'WON',
        '재정경제부 소득세법 제52조제4항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_LEASE_SAVINGS_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 4000000, 'WON',
        '재정경제부 소득세법 제52조제4항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_PRICE_MAX_WON', '2026 취득 주택 기준시가 상한', 'WON',
        '재정경제부 소득세법 제52조제5항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_PRICE_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 600000000, 'WON',
        '재정경제부 소득세법 제52조제5항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_MORTGAGE_MAX_WON', '장기주택저당차입금 포함 기본 합산 한도', 'WON',
        '재정경제부 소득세법 제52조제5항 본문·단서 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_MORTGAGE_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 8000000, 'WON',
        '재정경제부 소득세법 제52조제5항 본문·단서 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_MORTGAGE_MAX_1_WON', '15년 이상 고정금리·비거치식 모두 합산 한도', 'WON',
        '재정경제부 소득세법 제52조제6항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_MORTGAGE_MAX_1_WON', DATE '2026-01-01', DATE '2027-01-01', 20000000, 'WON',
        '재정경제부 소득세법 제52조제6항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_MORTGAGE_MAX_2_WON', '15년 이상 고정금리 또는 비거치식 합산 한도', 'WON',
        '재정경제부 소득세법 제52조제6항제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_MORTGAGE_MAX_2_WON', DATE '2026-01-01', DATE '2027-01-01', 18000000, 'WON',
        '재정경제부 소득세법 제52조제6항제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_HOUSING_MORTGAGE_MAX_3_WON', '10년 이상 15년 미만 고정금리 또는 비거치식 합산 한도', 'WON',
        '재정경제부 소득세법 제52조제6항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제52조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_HOUSING_MORTGAGE_MAX_3_WON', DATE '2026-01-01', DATE '2027-01-01', 6000000, 'WON',
        '재정경제부 소득세법 제52조제6항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제52조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_THRESHOLD_PERCENT', '카드 최저사용액 비율', 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제1항 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_THRESHOLD_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 25, 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제1항 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_MARKET_RATE_PERCENT', '전통시장 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_MARKET_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 40, 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_TRANSIT_RATE_PERCENT', '대중교통 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제2호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_TRANSIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 40, 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제2호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_CULTURE_RATE_PERCENT', '문화체육 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제3호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_CULTURE_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 30, 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제3호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_DEBIT_RATE_PERCENT', '직불카드·현금영수증 등 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제4호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_DEBIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 30, 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제4호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_CREDIT_RATE_PERCENT', '일반 신용카드 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제5호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_CREDIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 조세특례제한법 제126조의2제2항제5호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_WAGE_LIMIT_WON', '카드 한도·문화체육 총급여 분기점', 'WON',
        '재정경제부 조세특례제한법 제126조의2제2항·제10항·제11항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_WAGE_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 70000000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제2항·제10항·제11항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_BASIC_MAX_1_WON', '총급여 7천만원 이하 자녀등 없음 카드 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항 본문 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_BASIC_MAX_1_WON', DATE '2026-01-01', DATE '2027-01-01', 3000000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항 본문 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_BASIC_ONE_CHILD_MAX_1_WON', '총급여 7천만원 이하 자녀등 1명 카드 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_BASIC_ONE_CHILD_MAX_1_WON', DATE '2026-01-01', DATE '2027-01-01', 3500000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_BASIC_TWO_PLUS_CHILDREN_MAX_1_WON', '총급여 7천만원 이하 자녀등 2명 이상 카드 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_BASIC_TWO_PLUS_CHILDREN_MAX_1_WON', DATE '2026-01-01', DATE '2027-01-01', 4000000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_ADDITIONAL_MAX_1_WON', '총급여 7천만원 이하 카드 추가 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제11항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_ADDITIONAL_MAX_1_WON', DATE '2026-01-01', DATE '2027-01-01', 3000000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제11항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_BASIC_MAX_2_WON', '총급여 7천만원 초과 자녀등 없음 카드 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항 본문 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_BASIC_MAX_2_WON', DATE '2026-01-01', DATE '2027-01-01', 2500000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항 본문 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_BASIC_ONE_CHILD_MAX_2_WON', '총급여 7천만원 초과 자녀등 1명 카드 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제2호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_BASIC_ONE_CHILD_MAX_2_WON', DATE '2026-01-01', DATE '2027-01-01', 2750000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제2호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_BASIC_TWO_PLUS_CHILDREN_MAX_2_WON', '총급여 7천만원 초과 자녀등 2명 이상 카드 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제2호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_BASIC_TWO_PLUS_CHILDREN_MAX_2_WON', DATE '2026-01-01', DATE '2027-01-01', 3000000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제10항제2호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CARD_ADDITIONAL_MAX_2_WON', '총급여 7천만원 초과 카드 추가 한도', 'WON',
        '재정경제부 조세특례제한법 제126조의2제11항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제126조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CARD_ADDITIONAL_MAX_2_WON', DATE '2026-01-01', DATE '2027-01-01', 2000000, 'WON',
        '재정경제부 조세특례제한법 제126조의2제11항제1호 · 법률 제21223호 부칙 제1조·제47조 · 법률 제22152호 부칙 제68조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제126조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_INSURANCE_CREDIT_RATE_PERCENT', '일반 보장성보험료 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_INSURANCE_CREDIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 12, 'PERCENT',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_INSURANCE_CREDIT_DISABLED_RATE_PERCENT', '장애인전용 보장성보험료 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_INSURANCE_CREDIT_DISABLED_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_INSURANCE_CREDIT_MAX_WON', '일반 보장성보험료 한도', 'WON',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_INSURANCE_CREDIT_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 1000000, 'WON',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_INSURANCE_CREDIT_DISABLED_MAX_WON', '장애인전용 보장성보험료 한도', 'WON',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_INSURANCE_CREDIT_DISABLED_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 1000000, 'WON',
        '재정경제부 소득세법 제59조의4제1항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_MEDICAL_CREDIT_THRESHOLD_PERCENT', '의료비 총급여 문턱', 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_MEDICAL_CREDIT_THRESHOLD_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 3, 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_MEDICAL_CREDIT_MAX_WON', '일반 의료비 문턱 차감 후 한도', 'WON',
        '재정경제부 소득세법 제59조의4제2항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_MEDICAL_CREDIT_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 7000000, 'WON',
        '재정경제부 소득세법 제59조의4제2항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_MEDICAL_CREDIT_RATE_PERCENT', '일반·본인 등 의료비 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_MEDICAL_CREDIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_MEDICAL_CREDIT_PRETERM_RATE_PERCENT', '미숙아·선천성이상아 의료비 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제3호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_MEDICAL_CREDIT_PRETERM_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 20, 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제3호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_MEDICAL_CREDIT_INFERTILITY_RATE_PERCENT', '난임시술비 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제4호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_MEDICAL_CREDIT_INFERTILITY_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 30, 'PERCENT',
        '재정경제부 소득세법 제59조의4제2항제4호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EDUCATION_CREDIT_RATE_PERCENT', '교육비 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제3항 · 법률 제21221호 부칙 제1조·제5조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EDUCATION_CREDIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제59조의4제3항 · 법률 제21221호 부칙 제1조·제5조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EDUCATION_CREDIT_SCHOOL_MAX_WON', '취학 전·초중고 1인당 교육비 한도', 'WON',
        '재정경제부 소득세법 제59조의4제3항제1호 단서 · 법률 제21221호 부칙 제1조·제5조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EDUCATION_CREDIT_SCHOOL_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 3000000, 'WON',
        '재정경제부 소득세법 제59조의4제3항제1호 단서 · 법률 제21221호 부칙 제1조·제5조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_EDUCATION_CREDIT_COLLEGE_MAX_WON', '대학생 1인당 교육비 한도', 'WON',
        '재정경제부 소득세법 제59조의4제3항제1호 단서 · 법률 제21221호 부칙 제1조·제5조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_EDUCATION_CREDIT_COLLEGE_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 9000000, 'WON',
        '재정경제부 소득세법 제59조의4제3항제1호 단서 · 법률 제21221호 부칙 제1조·제5조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DONATION_CREDIT_UPPER_1_WON', '특례·일반기부금 세율 분기점', 'WON',
        '재정경제부 소득세법 제59조의4제4항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DONATION_CREDIT_UPPER_1_WON', DATE '2026-01-01', DATE '2027-01-01', 10000000, 'WON',
        '재정경제부 소득세법 제59조의4제4항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DONATION_CREDIT_RATE_1_PERCENT', '분기점 이하 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DONATION_CREDIT_RATE_1_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DONATION_CREDIT_RATE_2_PERCENT', '초과분 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제1호·제2호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DONATION_CREDIT_RATE_2_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 30, 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제1호·제2호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_STANDARD_CREDIT_WON', '근로자 표준세액공제', 'WON',
        '재정경제부 소득세법 제59조의4제9항제1호 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_STANDARD_CREDIT_WON', DATE '2026-01-01', DATE '2027-01-01', 130000, 'WON',
        '재정경제부 소득세법 제59조의4제9항제1호 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_RATE_PERCENT', '월세 일반 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 15, 'PERCENT',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_HIGH_RATE_PERCENT', '월세 우대 공제율', 'PERCENT',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_HIGH_RATE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 17, 'PERCENT',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_WAGE_LIMIT_WON', '월세 총급여 상한', 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_WAGE_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 80000000, 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_INCOME_LIMIT_WON', '월세 종합소득금액 상한', 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_INCOME_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 70000000, 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_HIGH_RATE_WAGE_LIMIT_WON', '월세 우대 총급여 상한', 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_HIGH_RATE_WAGE_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 55000000, 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_HIGH_RATE_INCOME_LIMIT_WON', '월세 우대 종합소득금액 상한', 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_HIGH_RATE_INCOME_LIMIT_WON', DATE '2026-01-01', DATE '2027-01-01', 45000000, 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_RENT_CREDIT_MAX_WON', '월세액 한도', 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | https://www.law.go.kr/법령/조세특례제한법/제95조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_RENT_CREDIT_MAX_WON', DATE '2026-01-01', DATE '2027-01-01', 10000000, 'WON',
        '재정경제부 조세특례제한법 제95조의2제1항 본문·단서 · 법률 제21223호 부칙 제1조·제17조 · 법률 제22152호 부칙 제55조 https://www.law.go.kr/lsRvsDocListP.do?lsId=001584 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/조세특례제한법/제95조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_INSTALLMENT_MIN_ADDITIONAL_TAX_WON', '분납 추가 납부세액 문턱(초과)', 'WON',
        '재정경제부 소득세법 제137조제4항 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제137조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_INSTALLMENT_MIN_ADDITIONAL_TAX_WON', DATE '2026-01-01', DATE '2027-01-01', 100000, 'WON',
        '재정경제부 소득세법 제137조제4항 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제137조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_INSTALLMENT_MAX_MONTHS', '분납 가능 월수(다음 해 2~4월)', 'COUNT',
        '재정경제부 소득세법 제137조제4항 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제137조 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_INSTALLMENT_MAX_MONTHS', DATE '2026-01-01', DATE '2027-01-01', 3, 'COUNT',
        '재정경제부 소득세법 제137조제4항 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제137조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_LOCAL_INCOME_TAX_RATIO_PERCENT', '개인지방소득세 결정세액 적용률', 'PERCENT',
        '행정안전부 지방세법 제103조의15제1항 | 2026 귀속 | https://www.law.go.kr/법령/지방세법/제103조의15 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_LOCAL_INCOME_TAX_RATIO_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 10, 'PERCENT',
        '행정안전부 지방세법 제103조의15제1항 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/지방세법/제103조의15', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_CORRECTION_CLAIM_YEARS', '연말정산세액 납부기한 경과 후 통상 경정청구 연수', 'COUNT',
        '재정경제부 국세기본법 제45조의2제1항제1호·제5항 | 2026 귀속 | https://www.law.go.kr/법령/국세기본법/제45조의2 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_CORRECTION_CLAIM_YEARS', DATE '2026-01-01', DATE '2027-01-01', 5, 'COUNT',
        '재정경제부 국세기본법 제45조의2제1항제1호·제5항 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/국세기본법/제45조의2', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DONATION_CREDIT_RELIGIOUS_BASE_PERCENT', '종교단체 기부 시 일반기부금 기본 한도율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제2호가목 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DONATION_CREDIT_RELIGIOUS_BASE_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 10, 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제2호가목 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DONATION_CREDIT_RELIGIOUS_EXTRA_PERCENT', '종교단체 외 기부액과 비교할 추가 한도율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제2호가목 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DONATION_CREDIT_RELIGIOUS_EXTRA_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 20, 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제2호가목 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('YE_DONATION_CREDIT_GENERAL_LIMIT_PERCENT', '종교단체 기부가 없는 일반기부금 한도율', 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제2호나목 | 2026 귀속 | https://www.law.go.kr/법령/소득세법/제59조의4 | 확인 2027-01-01');
    legal_rate_api.insert_period('YE_DONATION_CREDIT_GENERAL_LIMIT_PERCENT', DATE '2026-01-01', DATE '2027-01-01', 30, 'PERCENT',
        '재정경제부 소득세법 제59조의4제4항제2호나목 | 2026 귀속 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제59조의4', 'codex-source-check-20270101');
END;
/
COMMIT;
