-- #418 일반 사업장 근로자. 자료 수록 시작일과 법령 최초 시행일은 다를 수 있다.
-- 시작일 포함, 종료일 제외. 예외와 적용 범위는 docs/legal-rate-seed-sources.md 참조.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_EMPLOYEE_RATE', '국민연금 근로자', 'PERCENT',
            '구 국민연금법 제88조제3항 | https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=267373 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2024-01-01', DATE '2026-01-01', 4.5, 'PERCENT',
        '구 국민연금법 제88조제3항 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=267373', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2026-01-01', DATE '2027-01-01', 4.75, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제1호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2027-01-01', DATE '2028-01-01', 5.0, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제2호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2028-01-01', DATE '2029-01-01', 5.25, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제3호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2029-01-01', DATE '2030-01-01', 5.5, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제4호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2030-01-01', DATE '2031-01-01', 5.75, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제5호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2031-01-01', DATE '2032-01-01', 6.0, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제6호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2032-01-01', DATE '2033-01-01', 6.25, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제7호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYEE_RATE', DATE '2033-01-01', NULL, 6.5, 'PERCENT',
        '국민연금법 제88조제3항 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제88조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_EMPLOYEE_RATE', '건강보험 근로자', 'PERCENT',
            '국민건강보험법 시행령 제44조제1항 구법 | https://www.law.go.kr/lsRvsDocListP.do?lsId=002813 | 국민건강보험법 제73조제1항 https://www.law.go.kr/법령/국민건강보험법/제73조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_EMPLOYEE_RATE', DATE '2024-01-01', DATE '2026-01-01', 3.545, 'PERCENT',
        '국민건강보험법 시행령 제44조제1항 구법 | 국민건강보험법 제73조제1항 https://www.law.go.kr/법령/국민건강보험법/제73조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261225');
    legal_rate_api.insert_period('HEALTH_EMPLOYEE_RATE', DATE '2026-01-01', NULL, 3.595, 'PERCENT',
        '국민건강보험법 시행령 제44조제1항 개정 부칙 제2조 | 국민건강보험법 제73조제1항 https://www.law.go.kr/법령/국민건강보험법/제73조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_UNEMPLOYMENT_EMPLOYEE_RATE', '실업급여 근로자', 'PERCENT',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제2호 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제2항·제4항제2호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제14조제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제14조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_UNEMPLOYMENT_EMPLOYEE_RATE', DATE '2022-07-01', NULL, 0.9, 'PERCENT',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제2호 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제2항·제4항제2호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제14조제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제14조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_EMPLOYER_RATE', '국민연금 사업주', 'PERCENT',
            '구 국민연금법 제88조제3항 | https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=267373 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2024-01-01', DATE '2026-01-01', 4.5, 'PERCENT',
        '구 국민연금법 제88조제3항 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=267373', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2026-01-01', DATE '2027-01-01', 4.75, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제1호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2027-01-01', DATE '2028-01-01', 5.0, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제2호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2028-01-01', DATE '2029-01-01', 5.25, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제3호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2029-01-01', DATE '2030-01-01', 5.5, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제4호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2030-01-01', DATE '2031-01-01', 5.75, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제5호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2031-01-01', DATE '2032-01-01', 6.0, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제6호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2032-01-01', DATE '2033-01-01', 6.25, 'PERCENT',
        '국민연금법 법률 제20903호 부칙 제4조제1항제7호 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=291347', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_EMPLOYER_RATE', DATE '2033-01-01', NULL, 6.5, 'PERCENT',
        '국민연금법 제88조제3항 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제88조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_EMPLOYER_RATE', '건강보험 사업주', 'PERCENT',
            '국민건강보험법 시행령 제44조제1항 구법 | https://www.law.go.kr/lsRvsDocListP.do?lsId=002813 | 국민건강보험법 제73조제1항 https://www.law.go.kr/법령/국민건강보험법/제73조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_EMPLOYER_RATE', DATE '2024-01-01', DATE '2026-01-01', 3.545, 'PERCENT',
        '국민건강보험법 시행령 제44조제1항 구법 | 국민건강보험법 제73조제1항 https://www.law.go.kr/법령/국민건강보험법/제73조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261225');
    legal_rate_api.insert_period('HEALTH_EMPLOYER_RATE', DATE '2026-01-01', NULL, 3.595, 'PERCENT',
        '국민건강보험법 시행령 제44조제1항 개정 부칙 제2조 | 국민건강보험법 제73조제1항 https://www.law.go.kr/법령/국민건강보험법/제73조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_UNEMPLOYMENT_EMPLOYER_RATE', '실업급여 사업주', 'PERCENT',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제2호 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제2항·제4항제2호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제14조제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제14조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_UNEMPLOYMENT_EMPLOYER_RATE', DATE '2022-07-01', NULL, 0.9, 'PERCENT',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제2호 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제2항·제4항제2호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제14조제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제14조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LONG_TERM_CARE_INCOME_RATE', '장기요양보험료율(건보료에 곱할 비율의 분자)', 'PERCENT',
            '구 노인장기요양보험법 시행령 제4조 | https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=257005 | 노인장기요양보험법 제9조제1항 https://www.law.go.kr/법령/노인장기요양보험법/제9조 | 확인 2026-12-25');
    legal_rate_api.insert_period('LONG_TERM_CARE_INCOME_RATE', DATE '2024-01-01', DATE '2026-01-01', 0.9182, 'PERCENT',
        '구 노인장기요양보험법 시행령 제4조 | 노인장기요양보험법 제9조제1항 https://www.law.go.kr/법령/노인장기요양보험법/제9조 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=257005', 'codex-source-check-20261225');
    legal_rate_api.insert_period('LONG_TERM_CARE_INCOME_RATE', DATE '2026-01-01', NULL, 0.9448, 'PERCENT',
        '노인장기요양보험법 시행령 제4조 | 노인장기요양보험법 제9조제1항 https://www.law.go.kr/법령/노인장기요양보험법/제9조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/노인장기요양보험법시행령/제4조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LONG_TERM_CARE_EMPLOYEE_SHARE', '장기요양 근로자 부담 비중', 'PERCENT',
            '노인장기요양보험법 제9조제1항 | https://www.law.go.kr/법령/노인장기요양보험법/제9조 | 노인장기요양보험법 제11조 https://www.law.go.kr/법령/노인장기요양보험법/제11조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25');
    legal_rate_api.insert_period('LONG_TERM_CARE_EMPLOYEE_SHARE', DATE '2024-01-01', NULL, 50, 'PERCENT',
        '노인장기요양보험법 제9조제1항 | 노인장기요양보험법 제11조 https://www.law.go.kr/법령/노인장기요양보험법/제11조 | 국민건강보험법 제76조제1항제1호 https://www.law.go.kr/법령/국민건강보험법/제76조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/노인장기요양보험법/제9조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_BASE_MIN', '국민연금 기준소득월액 하한', 'WON',
            '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000254486 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MIN', DATE '2023-07-01', DATE '2024-07-01', 370000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/행정규칙/국민연금기준소득월액하한액과상한액/(2023-46,20230322)', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MIN', DATE '2024-07-01', DATE '2025-07-01', 390000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulInfoP.do?admRulSeq=2100000235432', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MIN', DATE '2025-07-01', DATE '2026-07-01', 400000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000254486', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_BASE_MAX', '국민연금 기준소득월액 상한', 'WON',
            '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000254486 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MAX', DATE '2023-07-01', DATE '2024-07-01', 5900000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/행정규칙/국민연금기준소득월액하한액과상한액/(2023-46,20230322)', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MAX', DATE '2024-07-01', DATE '2025-07-01', 6170000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulInfoP.do?admRulSeq=2100000235432', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MAX', DATE '2025-07-01', DATE '2026-07-01', 6370000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000254486', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MIN', DATE '2026-07-01', DATE '2027-07-01', 410000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000274228', 'codex-source-check-20261225');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_MAX', DATE '2026-07-01', DATE '2027-07-01', 6590000, 'WON',
        '국민연금 기준소득월액 하한액과 상한액 제1호가목·나목 및 제2호 | 국민연금법 제3조제1항제5호 https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000274228', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_PREMIUM_MIN', '건강보험 보수월액보험료 합계 하한', 'WON',
            '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000252124 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_PREMIUM_MIN', DATE '2024-01-01', DATE '2025-01-01', 19780, 'WON',
        '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/admRulLsInfoP.do?admRulSeq=2100000233364', 'codex-source-check-20261225');
    legal_rate_api.insert_period('HEALTH_PREMIUM_MIN', DATE '2025-01-01', DATE '2026-01-01', 19780, 'WON',
        '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000252124', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_PREMIUM_MAX', '건강보험 보수월액보험료 합계 상한', 'WON',
            '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000252124 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_PREMIUM_MAX', DATE '2024-01-01', DATE '2025-01-01', 8481420, 'WON',
        '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25',
        'https://www.law.go.kr/LSW/admRulLsInfoP.do?admRulSeq=2100000233364', 'codex-source-check-20261225');
    legal_rate_api.insert_period('HEALTH_PREMIUM_MAX', DATE '2025-01-01', DATE '2026-01-01', 9008340, 'WON',
        '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000252124', 'codex-source-check-20261225');
    legal_rate_api.insert_period('HEALTH_PREMIUM_MIN', DATE '2026-01-01', NULL, 20160, 'WON',
        '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000270472', 'codex-source-check-20261225');
    legal_rate_api.insert_period('HEALTH_PREMIUM_MAX', DATE '2026-01-01', NULL, 9183480, 'WON',
        '월별 건강보험료액의 상한과 하한에 관한 고시 제2조제1호·제3조제1호 | 국민건강보험법 제69조제4항제1호·제6항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 국민건강보험법 시행령 제32조 https://www.law.go.kr/법령/국민건강보험법시행령/제32조 | 확인 2026-12-25',
        'https://www.law.go.kr/admRulLsInfoP.do?admRulSeq=2100000270472', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_BASE_TRUNC_UNIT', '신고 소득월액 절사 단위(단위 미만 버림)', 'WON',
            '국민연금법 제3조제1항제5호 | https://www.law.go.kr/법령/국민연금법/제3조 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_BASE_TRUNC_UNIT', DATE '2024-01-01', NULL, 1000, 'WON',
        '국민연금법 제3조제1항제5호 | 국민연금법 시행령 제5조제1항제1호·제2호 https://www.law.go.kr/법령/국민연금법시행령/제5조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제3조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_PREMIUM_TRUNC_UNIT', '건강보험료 끝수 버림 단위', 'WON',
            '국민건강보험법 제107조 | https://www.law.go.kr/법령/국민건강보험법/제107조 | 국고금관리법 제47조제1항 https://www.law.go.kr/법령/국고금관리법/제47조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '국민건강보험법 제107조 | 국고금관리법 제47조제1항 https://www.law.go.kr/법령/국고금관리법/제47조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민건강보험법/제107조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_MAX_AGE', '사업장 당연가입 상한(미만)', 'YEARS',
            '국민연금법 제6조 | https://www.law.go.kr/법령/국민연금법/제6조 | 국민연금법 제8조제1항 https://www.law.go.kr/법령/국민연금법/제8조 | 국민연금법 제12조제1항제4호 https://www.law.go.kr/법령/국민연금법/제12조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_MAX_AGE', DATE '2024-01-01', NULL, 60, 'YEARS',
        '국민연금법 제6조 | 국민연금법 제8조제1항 https://www.law.go.kr/법령/국민연금법/제8조 | 국민연금법 제12조제1항제4호 https://www.law.go.kr/법령/국민연금법/제12조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제6조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_UNEMPLOYMENT_EXEMPT_AGE', '실업급여 신규 고용 제외 연령(계속고용 예외)', 'YEARS',
            '고용보험법 제10조제2항 | https://www.law.go.kr/법령/고용보험법/제10조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제3항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_UNEMPLOYMENT_EXEMPT_AGE', DATE '2024-01-01', DATE '2027-01-01', 65, 'YEARS',
        '고용보험법 제10조제2항 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제3항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험법/제10조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_MONTHLY_MIN_MINUTES', 'NATIONAL_PENSION 단시간 제외 기준(미만, 예외 별도)', 'MINUTES',
            '국민연금법 시행령 제2조제4호 | https://www.law.go.kr/법령/국민연금법시행령/제2조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_MONTHLY_MIN_MINUTES', DATE '2026-01-01', NULL, 3600, 'MINUTES',
        '국민연금법 시행령 제2조제4호 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법시행령/제2조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_MONTHLY_MIN_MINUTES', 'HEALTH 단시간 제외 기준(미만, 예외 별도)', 'MINUTES',
            '국민건강보험법 시행령 제9조제1호 | https://www.law.go.kr/법령/국민건강보험법시행령/제9조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_MONTHLY_MIN_MINUTES', DATE '2024-01-01', NULL, 3600, 'MINUTES',
        '국민건강보험법 시행령 제9조제1호 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민건강보험법시행령/제9조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_MONTHLY_MIN_MINUTES', 'EMPLOYMENT 단시간 제외 기준(미만, 예외 별도)', 'MINUTES',
            '고용보험법 제10조제1항제2호 | https://www.law.go.kr/법령/고용보험법/제10조 | 고용보험법 시행령 제3조제1항·제2항제1호·제2호 https://www.law.go.kr/법령/고용보험법시행령/제3조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_MONTHLY_MIN_MINUTES', DATE '2024-01-01', DATE '2027-01-01', 3600, 'MINUTES',
        '고용보험법 제10조제1항제2호 | 고용보험법 시행령 제3조제1항·제2항제1호·제2호 https://www.law.go.kr/법령/고용보험법시행령/제3조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험법/제10조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_WEEKLY_MIN_MINUTES', '고용보험 주 소정시간 미만 기준', 'MINUTES',
            '고용보험법 제10조제1항제2호 | https://www.law.go.kr/법령/고용보험법/제10조 | 고용보험법 시행령 제3조제1항·제2항제1호·제2호 https://www.law.go.kr/법령/고용보험법시행령/제3조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_WEEKLY_MIN_MINUTES', DATE '2024-01-01', DATE '2027-01-01', 900, 'MINUTES',
        '고용보험법 제10조제1항제2호 | 고용보험법 시행령 제3조제1항·제2항제1호·제2호 https://www.law.go.kr/법령/고용보험법시행령/제3조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험법/제10조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_CONTINUOUS_MONTHS', '단시간 계속근로 예외(이상)', 'MONTHS',
            '고용보험법 제10조제1항제2호 | https://www.law.go.kr/법령/고용보험법/제10조 | 고용보험법 시행령 제3조제1항·제2항제1호·제2호 https://www.law.go.kr/법령/고용보험법시행령/제3조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_CONTINUOUS_MONTHS', DATE '2024-01-01', DATE '2027-01-01', 3, 'MONTHS',
        '고용보험법 제10조제1항제2호 | 고용보험법 시행령 제3조제1항·제2항제1호·제2호 https://www.law.go.kr/법령/고용보험법시행령/제3조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험법/제10조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_ACQUIRE_MONTH_DAY', '일반 신규 취득월 부과일(매월 1일)', 'DAYS',
            '국민연금법 제17조제1항제1호·제2호·제3호 | https://www.law.go.kr/법령/국민연금법/제17조 | 국민연금법 제88조제2항 https://www.law.go.kr/법령/국민연금법/제88조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_ACQUIRE_MONTH_DAY', DATE '2024-01-01', NULL, 1, 'DAYS',
        '국민연금법 제17조제1항제1호·제2호·제3호 | 국민연금법 제88조제2항 https://www.law.go.kr/법령/국민연금법/제88조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제17조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_LOSS_LOOKBACK_DAYS', '마지막 부과월 산정 시 상실일에서 뺄 일수', 'DAYS',
            '국민연금법 제17조제1항제1호·제2호·제3호 | https://www.law.go.kr/법령/국민연금법/제17조 | 국민연금법 제88조제2항 https://www.law.go.kr/법령/국민연금법/제88조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_LOSS_LOOKBACK_DAYS', DATE '2024-01-01', NULL, 1, 'DAYS',
        '국민연금법 제17조제1항제1호·제2호·제3호 | 국민연금법 제88조제2항 https://www.law.go.kr/법령/국민연금법/제88조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제17조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_ACQUIRE_MONTH_DAY', '일반 신규 취득월 부과일(매월 1일)', 'DAYS',
            '국민건강보험법 제69조제2항 | https://www.law.go.kr/법령/국민건강보험법/제69조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_ACQUIRE_MONTH_DAY', DATE '2024-01-01', NULL, 1, 'DAYS',
        '국민건강보험법 제69조제2항 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민건강보험법/제69조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('HEALTH_LOSS_LOOKBACK_DAYS', '마지막 부과월 산정 시 상실일에서 뺄 일수', 'DAYS',
            '국민건강보험법 제69조제2항 | https://www.law.go.kr/법령/국민건강보험법/제69조 | 확인 2026-12-25');
    legal_rate_api.insert_period('HEALTH_LOSS_LOOKBACK_DAYS', DATE '2024-01-01', NULL, 1, 'DAYS',
        '국민건강보험법 제69조제2항 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민건강보험법/제69조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LONG_TERM_CARE_ACQUIRE_MONTH_DAY', '일반 신규 취득월 부과일(매월 1일)', 'DAYS',
            '노인장기요양보험법 제11조 | https://www.law.go.kr/법령/노인장기요양보험법/제11조 | 국민건강보험법 제69조제2항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 확인 2026-12-25');
    legal_rate_api.insert_period('LONG_TERM_CARE_ACQUIRE_MONTH_DAY', DATE '2024-01-01', NULL, 1, 'DAYS',
        '노인장기요양보험법 제11조 | 국민건강보험법 제69조제2항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/노인장기요양보험법/제11조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LONG_TERM_CARE_LOSS_LOOKBACK_DAYS', '마지막 부과월 산정 시 상실일에서 뺄 일수', 'DAYS',
            '노인장기요양보험법 제11조 | https://www.law.go.kr/법령/노인장기요양보험법/제11조 | 국민건강보험법 제69조제2항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 확인 2026-12-25');
    legal_rate_api.insert_period('LONG_TERM_CARE_LOSS_LOOKBACK_DAYS', DATE '2024-01-01', NULL, 1, 'DAYS',
        '노인장기요양보험법 제11조 | 국민건강보험법 제69조제2항 https://www.law.go.kr/법령/국민건강보험법/제69조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/노인장기요양보험법/제11조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_ACQUIRE_MONTH_DAY', '일반 신규 취득월 부과일(매월 1일)', 'DAYS',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의4제1호 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의4 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의2제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의2 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의3제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의3 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_ACQUIRE_MONTH_DAY', DATE '2024-01-01', NULL, 1, 'DAYS',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의4제1호 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의2제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의2 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의3제1항 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의3 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의4', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150', '고용안정·직업능력개발 150명 미만', 'PERCENT',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호가목 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150', DATE '2024-01-01', NULL, 0.25, 'PERCENT',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호가목 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_STABILITY_EMPLOYER_RATE_PRIORITY_GE150', '고용안정·직업능력개발 150명 이상 우선지원', 'PERCENT',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호나목 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_STABILITY_EMPLOYER_RATE_PRIORITY_GE150', DATE '2024-01-01', NULL, 0.45, 'PERCENT',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호나목 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_STABILITY_EMPLOYER_RATE_150_999', '고용안정·직업능력개발 150~999명 비우선', 'PERCENT',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호다목 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_STABILITY_EMPLOYER_RATE_150_999', DATE '2024-01-01', NULL, 0.65, 'PERCENT',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호다목 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_STABILITY_EMPLOYER_RATE_GE1000_PUBLIC', '고용안정·직업능력개발 1000명 이상 비우선 또는 국가·지자체 직영', 'PERCENT',
            '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호라목 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25');
    legal_rate_api.insert_period('EMPLOYMENT_STABILITY_EMPLOYER_RATE_GE1000_PUBLIC', DATE '2024-01-01', NULL, 0.85, 'PERCENT',
        '고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 시행령 제12조제1항제1호라목 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제13조제4항제1호 https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제13조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률시행령/제12조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NATIONAL_PENSION_PREMIUM_TRUNC_UNIT', '국민연금 합계 보험료 끝수 버림 단위', 'WON',
            '국민연금법 제117조 | 국민연금법 제3조제1항제10호 https://www.law.go.kr/법령/국민연금법/제3조 | 국고금관리법 제47조제1항 https://www.law.go.kr/법령/국고금관리법/제47조 | https://www.law.go.kr/법령/국민연금법/제117조 | 확인 2026-12-25');
    legal_rate_api.insert_period('NATIONAL_PENSION_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '국민연금법 제117조 | 국민연금법 제3조제1항제10호 https://www.law.go.kr/법령/국민연금법/제3조 | 국고금관리법 제47조제1항 https://www.law.go.kr/법령/국고금관리법/제47조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/국민연금법/제117조', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LONG_TERM_CARE_PREMIUM_TRUNC_UNIT', '장기요양 보험료 끝수 버림 단위', 'WON',
            '노인장기요양보험법 제64조 | 국민건강보험법 제107조 https://www.law.go.kr/법령/국민건강보험법/제107조 | 국고금관리법 제47조제1항 https://www.law.go.kr/법령/국고금관리법/제47조 | https://www.law.go.kr/법령/노인장기요양보험법/제64조 | 확인 2026-12-25');
    legal_rate_api.insert_period('LONG_TERM_CARE_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '노인장기요양보험법 제64조 | 국민건강보험법 제107조 https://www.law.go.kr/법령/국민건강보험법/제107조 | 국고금관리법 제47조제1항 https://www.law.go.kr/법령/국고금관리법/제47조 | 확인 2026-12-25',
        'https://www.law.go.kr/법령/노인장기요양보험법/제64조', 'codex-source-check-20261225');
END;
/
COMMIT;
