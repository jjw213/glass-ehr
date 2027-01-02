-- #561 거주자 수기 지급. 2018-01-01부터 수록하며 종료일은 제외한다.
-- 일용은 근로일 기준. 사업은 제3호 본문만, 기타 필요경비율은 일시 강연료 기준. docs/legal-rate-seed-sources.md 참조.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_BUSINESS_INCOME_RATE', '원천징수대상 사업소득 일반세율', 'PERCENT',
        '재정경제부 소득세법 제129조제1항제3호 본문 | https://www.law.go.kr/법령/소득세법/제129조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_BUSINESS_INCOME_RATE', DATE '2018-01-01', DATE '2027-01-01', 3, 'PERCENT',
        '재정경제부 소득세법 제129조제1항제3호 본문 | 법률 제22151호 부칙 제1조·제13조 https://www.law.go.kr/LSW/lsInfoP.do?efYd=20270101&lsiSeq=292829 | 확인 2027-01-02',
        'https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1033235019', 'codex-source-check-20270102');
    legal_rate_api.insert_period('WHT_BUSINESS_INCOME_RATE', DATE '2027-01-01', NULL, 2, 'PERCENT',
        '재정경제부 소득세법 제129조제1항제3호 본문 | 법률 제22151호 부칙 제1조·제13조 https://www.law.go.kr/LSW/lsInfoP.do?efYd=20270101&lsiSeq=292829 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제129조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_DAILY_EARNED_DEDUCTION_PER_DAY', '일용근로소득 1일 공제 한도', 'WON',
        '재정경제부 소득세법 제47조제2항·제3항 | https://www.law.go.kr/법령/소득세법/제47조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_DAILY_EARNED_DEDUCTION_PER_DAY', DATE '2018-01-01', DATE '2019-01-01', 100000, 'WON',
        '재정경제부 소득세법 제47조제2항·제3항 | 법률 제16104호 부칙 제1조·제2조제1항 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270102');
    legal_rate_api.insert_period('WHT_DAILY_EARNED_DEDUCTION_PER_DAY', DATE '2019-01-01', NULL, 150000, 'WON',
        '재정경제부 소득세법 제47조제2항·제3항 | 법률 제16104호 부칙 제1조·제2조제1항 https://www.law.go.kr/lsRvsDocListP.do?lsId=001565 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제47조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_DAILY_EARNED_TAX_CREDIT_RATE', '일용근로소득 산출세액 공제율', 'PERCENT',
        '재정경제부 소득세법 제59조제3항 | https://www.law.go.kr/법령/소득세법/제59조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_DAILY_EARNED_TAX_CREDIT_RATE', DATE '2018-01-01', NULL, 55, 'PERCENT',
        '재정경제부 소득세법 제59조제3항 | 소득세법 제134조제3항 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제59조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_DAILY_EARNED_TAX_RATE', '일용근로소득 원천징수세율', 'PERCENT',
        '재정경제부 소득세법 제129조제1항제4호 단서 | https://www.law.go.kr/법령/소득세법/제129조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_DAILY_EARNED_TAX_RATE', DATE '2018-01-01', NULL, 6, 'PERCENT',
        '재정경제부 소득세법 제129조제1항제4호 단서 | 소득세법 제134조제3항 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제129조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_LOCAL_INCOME_TAX_RATE', '거주자 원천징수 소득세 대비 개인지방소득세 특별징수율', 'PERCENT',
        '행정안전부 지방세법 제103조의13제1항 | https://www.law.go.kr/법령/지방세법/제103조의13 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_LOCAL_INCOME_TAX_RATE', DATE '2018-01-01', NULL, 10, 'PERCENT',
        '행정안전부 지방세법 제103조의13제1항 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/지방세법/제103조의13', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_OTHER_INCOME_MIN_TAXABLE', '그 밖의 기타소득금액 건별 비과세 상한(이하)', 'WON',
        '재정경제부 소득세법 제84조제3호 | https://www.law.go.kr/법령/소득세법/제84조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_OTHER_INCOME_MIN_TAXABLE', DATE '2018-01-01', NULL, 50000, 'WON',
        '재정경제부 소득세법 제84조제3호 | 소득세법 제21조제1항제19호가목 강연료 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제84조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_OTHER_INCOME_NECESSARY_EXPENSE_RATE', '일시 강연료 등 필요경비 인정률(실제 경비 초과분 별도)', 'PERCENT',
        '재정경제부 소득세법 시행령 제87조제1호의2 | https://www.law.go.kr/법령/소득세법시행령/제87조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_OTHER_INCOME_NECESSARY_EXPENSE_RATE', DATE '2018-01-01', DATE '2018-04-01', 80, 'PERCENT',
        '재정경제부 소득세법 시행령 제87조제1호나목(종전) | 대통령령 제28637호 부칙 제1조제1호·제8조 https://www.law.go.kr/lsRvsDocListP.do?lsId=003956 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법시행령/제87조', 'codex-source-check-20270102');
    legal_rate_api.insert_period('WHT_OTHER_INCOME_NECESSARY_EXPENSE_RATE', DATE '2018-04-01', DATE '2019-01-01', 70, 'PERCENT',
        '재정경제부 소득세법 시행령 제87조제1호의2 | 대통령령 제28637호 부칙 제1조제1호·제8조 https://www.law.go.kr/lsRvsDocListP.do?lsId=003956 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법시행령/제87조', 'codex-source-check-20270102');
    legal_rate_api.insert_period('WHT_OTHER_INCOME_NECESSARY_EXPENSE_RATE', DATE '2019-01-01', NULL, 60, 'PERCENT',
        '재정경제부 소득세법 시행령 제87조제1호의2 | 대통령령 제28637호 부칙 제1조제1호·제8조 https://www.law.go.kr/lsRvsDocListP.do?lsId=003956 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법시행령/제87조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_OTHER_INCOME_RATE', '그 밖의 기타소득 원천징수세율', 'PERCENT',
        '재정경제부 소득세법 제129조제1항제6호라목 | https://www.law.go.kr/법령/소득세법/제129조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_OTHER_INCOME_RATE', DATE '2018-01-01', NULL, 20, 'PERCENT',
        '재정경제부 소득세법 제129조제1항제6호라목 | 소득세법 제145조제1항 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제129조', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('WHT_SMALL_AMOUNT_EXEMPT', '원천징수세액 소액부징수 미만 기준(법정 제외 대상 별도)', 'WON',
        '재정경제부 소득세법 제86조제1호 | https://www.law.go.kr/법령/소득세법/제86조 | 확인 2027-01-02');
    legal_rate_api.insert_period('WHT_SMALL_AMOUNT_EXEMPT', DATE '2018-01-01', NULL, 1000, 'WON',
        '재정경제부 소득세법 제86조제1호 | 확인 2027-01-02',
        'https://www.law.go.kr/법령/소득세법/제86조', 'codex-source-check-20270102');
END;
/
COMMIT;
