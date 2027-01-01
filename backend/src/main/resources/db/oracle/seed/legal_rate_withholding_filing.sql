-- #553 비일용 근로소득. 수록 시작일·제외 대상·달력 기한은 docs/legal-rate-seed-sources.md #553 참조.
-- 원천세는 징수일, 간이지급명세서는 제135조 특례를 반영한 지급일 기준. 보존 기간은 미등록.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_FILING_MONTHLY_NEXT_MONTH_DAY', '원천세 월별 신고·납부 기한(징수월 다음 달 일자)', 'COUNT',
        '재정경제부 소득세법 제128조제1항·시행령 제185조제1항 https://www.law.go.kr/법령/소득세법시행령/제185조 | https://www.law.go.kr/법령/소득세법/제128조 | 확인 2027-01-01');
    legal_rate_api.insert_period('WHT_FILING_MONTHLY_NEXT_MONTH_DAY', DATE '2026-01-01', NULL, 10, 'COUNT',
        '재정경제부 소득세법 제128조제1항·시행령 제185조제1항 https://www.law.go.kr/법령/소득세법시행령/제185조 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제128조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_FILING_SEMIANNUAL_NEXT_MONTH_DAY', '원천세 반기 신고·납부 기한(반기 종료 다음 달 일자)', 'COUNT',
        '재정경제부 소득세법 제128조제2항·시행령 제185조제1항 https://www.law.go.kr/법령/소득세법시행령/제185조 | https://www.law.go.kr/법령/소득세법/제128조 | 확인 2027-01-01');
    legal_rate_api.insert_period('WHT_FILING_SEMIANNUAL_NEXT_MONTH_DAY', DATE '2026-01-01', NULL, 10, 'COUNT',
        '재정경제부 소득세법 제128조제2항·시행령 제185조제1항 https://www.law.go.kr/법령/소득세법시행령/제185조 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제128조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_SEMIANNUAL_MAX_HEADCOUNT', '원천세 반기납부 직전 연도 월말 평균 상시고용인원 상한', 'COUNT',
        '재정경제부 소득세법 시행령 제186조제1항제1호·제2항·제4항 | https://www.law.go.kr/법령/소득세법시행령/제186조 | 확인 2027-01-01');
    legal_rate_api.insert_period('WHT_SEMIANNUAL_MAX_HEADCOUNT', DATE '2026-01-01', NULL, 20, 'COUNT',
        '재정경제부 소득세법 시행령 제186조제1항제1호·제2항·제4항 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법시행령/제186조', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('SIMPLIFIED_PAY_STMT_EARNED_PERIOD_MONTHS', '근로소득 간이지급명세서 제출 단위(개월 수)', 'COUNT',
        '재정경제부 소득세법 제164조의3제1항제1호·법률 제19196호 부칙 제1조제5호·제6조제2항·제5항(법률 제21221호 개정) https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | https://www.law.go.kr/법령/소득세법/제164조의3 | 확인 2027-01-01');
    legal_rate_api.insert_period('SIMPLIFIED_PAY_STMT_EARNED_PERIOD_MONTHS', DATE '2026-01-01', DATE '2026-12-31', 6, 'COUNT',
        '재정경제부 소득세법 제164조의3제1항제1호·법률 제19196호 부칙 제1조제5호·제6조제2항·제5항(법률 제21221호 개정) https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 종전 규정(법률 제17925호) 반기 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제164조의3', 'codex-source-check-20270101');
    legal_rate_api.insert_period('SIMPLIFIED_PAY_STMT_EARNED_PERIOD_MONTHS', DATE '2027-01-01', NULL, 1, 'COUNT',
        '재정경제부 소득세법 제164조의3제1항제1호·법률 제19196호 부칙 제1조제5호·제6조제2항·제5항(법률 제21221호 개정) https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 월별 | 확인 2027-01-01',
        'https://www.law.go.kr/법령/소득세법/제164조의3', 'codex-source-check-20270101');
END;
/
COMMIT;
