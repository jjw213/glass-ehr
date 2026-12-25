-- #419 원문 확인 2026-12-25. 지원 시작 2024-03-01, 종료일 제외. 적용례는 docs/legal-rate-seed-sources.md 참조.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_1_FROM', '간이세액표 초과 1구간 하한(초과)', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_1_FROM', DATE '2024-03-01', NULL, 10000000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_1_ADD', '간이세액표 초과 1구간 가산액', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_1_ADD', DATE '2024-03-01', NULL, 25000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_1_RATE', '간이세액표 초과 1구간 세율', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_1_RATE', DATE '2024-03-01', NULL, 35, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_1_FACTOR', '간이세액표 초과 1구간 초과분 반영률', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_1_FACTOR', DATE '2024-03-01', NULL, 98, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_2_FROM', '간이세액표 초과 2구간 하한(초과)', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_2_FROM', DATE '2024-03-01', NULL, 14000000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_2_ADD', '간이세액표 초과 2구간 가산액', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_2_ADD', DATE '2024-03-01', NULL, 1397000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_2_RATE', '간이세액표 초과 2구간 세율', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_2_RATE', DATE '2024-03-01', NULL, 38, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_2_FACTOR', '간이세액표 초과 2구간 초과분 반영률', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_2_FACTOR', DATE '2024-03-01', NULL, 98, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_3_FROM', '간이세액표 초과 3구간 하한(초과)', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_3_FROM', DATE '2024-03-01', NULL, 28000000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_3_ADD', '간이세액표 초과 3구간 가산액', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_3_ADD', DATE '2024-03-01', NULL, 6610600, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_3_RATE', '간이세액표 초과 3구간 세율', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_3_RATE', DATE '2024-03-01', NULL, 40, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_3_FACTOR', '간이세액표 초과 3구간 초과분 반영률', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_3_FACTOR', DATE '2024-03-01', NULL, 98, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_4_FROM', '간이세액표 초과 4구간 하한(초과)', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_4_FROM', DATE '2024-03-01', NULL, 30000000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_4_ADD', '간이세액표 초과 4구간 가산액', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_4_ADD', DATE '2024-03-01', NULL, 7394600, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_4_RATE', '간이세액표 초과 4구간 세율', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_4_RATE', DATE '2024-03-01', NULL, 40, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_5_FROM', '간이세액표 초과 5구간 하한(초과)', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_5_FROM', DATE '2024-03-01', NULL, 45000000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_5_ADD', '간이세액표 초과 5구간 가산액', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_5_ADD', DATE '2024-03-01', NULL, 13394600, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_5_RATE', '간이세액표 초과 5구간 세율', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_5_RATE', DATE '2024-03-01', NULL, 42, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_6_FROM', '간이세액표 초과 6구간 하한(초과)', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_6_FROM', DATE '2024-03-01', NULL, 87000000, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_6_ADD', '간이세액표 초과 6구간 가산액', 'WON', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_6_ADD', DATE '2024-03-01', NULL, 31034600, 'WON',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TABLE_OVER_6_RATE', '간이세액표 초과 6구간 세율', 'PERCENT', '소득세법 시행령 별표 2 제6호 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TABLE_OVER_6_RATE', DATE '2024-03-01', NULL, 45, 'PERCENT',
        '소득세법 시행령 별표 2 제6호 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_CHILD_DEDUCTION_ONE', '자녀 공제 1명', 'WON', '소득세법 시행령 별표 2 제3호가목 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_ONE', DATE '2024-03-01', DATE '2026-03-01', 12500, 'WON',
        '소득세법 시행령 별표 2 제3호가목 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_ONE', DATE '2026-03-01', NULL, 20830, 'WON',
        '소득세법 시행령 별표 2 제3호가목 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=164357181', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_CHILD_DEDUCTION_TWO', '자녀 공제 2명', 'WON', '소득세법 시행령 별표 2 제3호나목 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_TWO', DATE '2024-03-01', DATE '2026-03-01', 29160, 'WON',
        '소득세법 시행령 별표 2 제3호나목 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_TWO', DATE '2026-03-01', NULL, 45830, 'WON',
        '소득세법 시행령 별표 2 제3호나목 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=164357181', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_CHILD_DEDUCTION_EXTRA', '자녀 공제 2명 초과 1명당', 'WON', '소득세법 시행령 별표 2 제3호다목 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_EXTRA', DATE '2024-03-01', DATE '2026-03-01', 25000, 'WON',
        '소득세법 시행령 별표 2 제3호다목 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_EXTRA', DATE '2026-03-01', NULL, 33330, 'WON',
        '소득세법 시행령 별표 2 제3호다목 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=164357181', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_CHILD_DEDUCTION_MIN_AGE', '자녀 공제 최소 연령', 'YEARS', '소득세법 시행령 별표 2 제3호 본문 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_MIN_AGE', DATE '2024-03-01', NULL, 8, 'YEARS',
        '소득세법 시행령 별표 2 제3호 본문 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_CHILD_DEDUCTION_MAX_AGE', '자녀 공제 최대 연령', 'YEARS', '소득세법 시행령 별표 2 제3호 본문 | https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun= | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_CHILD_DEDUCTION_MAX_AGE', DATE '2024-03-01', NULL, 20, 'YEARS',
        '소득세법 시행령 별표 2 제3호 본문 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/flDownload.do?bylClsCd=110201&flSeq=148117819&gubun=', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_WITHHOLDING_RATIO_80', '원천징수 비율 80%', 'PERCENT', '소득세법 시행령 제194조제1항 | https://www.law.go.kr/LSW/lsLinkCommonInfo.do?lsJoLnkSeq=1032472721 | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_WITHHOLDING_RATIO_80', DATE '2024-03-01', NULL, 80, 'PERCENT',
        '소득세법 시행령 제194조제1항 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/lsLinkCommonInfo.do?lsJoLnkSeq=1032472721', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_WITHHOLDING_RATIO_100', '원천징수 비율 100%', 'PERCENT', '소득세법 시행령 제194조제1항 | https://www.law.go.kr/LSW/lsLinkCommonInfo.do?lsJoLnkSeq=1032472721 | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_WITHHOLDING_RATIO_100', DATE '2024-03-01', NULL, 100, 'PERCENT',
        '소득세법 시행령 제194조제1항 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/lsLinkCommonInfo.do?lsJoLnkSeq=1032472721', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_WITHHOLDING_RATIO_120', '원천징수 비율 120%', 'PERCENT', '소득세법 시행령 제194조제1항 | https://www.law.go.kr/LSW/lsLinkCommonInfo.do?lsJoLnkSeq=1032472721 | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_WITHHOLDING_RATIO_120', DATE '2024-03-01', NULL, 120, 'PERCENT',
        '소득세법 시행령 제194조제1항 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/lsLinkCommonInfo.do?lsJoLnkSeq=1032472721', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_SMALL_AMOUNT_EXEMPT', '소액부징수 미만 기준', 'WON', '소득세법 제86조제1호 | https://law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1021862057 | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_SMALL_AMOUNT_EXEMPT', DATE '2024-03-01', NULL, 1000, 'WON',
        '소득세법 제86조제1호 | 확인 2026-12-25', 'https://law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1021862057', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LOCAL_INCOME_TAX_RATE', '개인지방소득세 특별징수율', 'PERCENT', '지방세법 제103조의13제1항 | https://www.law.go.kr/LSW/lsLinkProc.do?joLnkStr=%EC%A0%9C103%EC%A1%B0%EC%9D%9813&lsNm=%EC%A7%80%EB%B0%A9%EC%84%B8%EB%B2%95&mode=11 | 확인 2026-12-25');
    legal_rate_api.insert_period('LOCAL_INCOME_TAX_RATE', DATE '2024-03-01', NULL, 10, 'PERCENT',
        '지방세법 제103조의13제1항 | 확인 2026-12-25', 'https://www.law.go.kr/LSW/lsLinkProc.do?joLnkStr=%EC%A0%9C103%EC%A1%B0%EC%9D%9813&lsNm=%EC%A7%80%EB%B0%A9%EC%84%B8%EB%B2%95&mode=11', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_TRUNCATE_UNIT', '국고금 끝수 버림 단위', 'WON', '국고금 관리법 제47조제1항 | https://www.law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1031067671 | 확인 2026-12-25');
    legal_rate_api.insert_period('INCOME_TAX_TRUNCATE_UNIT', DATE '2024-03-01', NULL, 10, 'WON',
        '국고금 관리법 제47조제1항 | 확인 2026-12-25', 'https://www.law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1031067671', 'codex-source-check-20261225');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LOCAL_INCOME_TAX_OPTIONAL_TRUNCATE_UNIT', '지방세입 끝수 버림 가능 단위', 'WON', '지방회계법 제55조 본문 | https://www.law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1033382405 | 확인 2026-12-25');
    legal_rate_api.insert_period('LOCAL_INCOME_TAX_OPTIONAL_TRUNCATE_UNIT', DATE '2024-03-01', NULL, 10, 'WON',
        '지방회계법 제55조 본문 | 확인 2026-12-25', 'https://www.law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1033382405', 'codex-source-check-20261225');
END;
/
COMMIT;
