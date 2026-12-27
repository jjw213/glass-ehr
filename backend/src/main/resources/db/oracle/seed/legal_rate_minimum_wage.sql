-- #420 최저임금 시간급(원/시간). 확인일 2026-12-28. 사람 승인 전 운영 적용 금지.
-- 최저임금법 제10조제1항·제2항 | https://www.law.go.kr/법령/최저임금법/제10조
-- 2024년 금액 대조: https://1350.moel.go.kr/rtmview.do?id=1000269546
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('MINIMUM_WAGE_HOURLY', '최저임금 시간급(원/시간)', 'WON',
        '최저임금법 제10조제1항·제2항 | https://www.law.go.kr/법령/최저임금법/제10조 | 확인 2026-12-28');
    legal_rate_api.insert_period('MINIMUM_WAGE_HOURLY', DATE '2024-01-01', DATE '2025-01-01', 9860, 'WON',
        '최저임금법 제10조제1항·제2항 | 고용노동부고시 제2023-43호 1. 최저임금액 | 확인 2026-12-28',
        'https://moel.go.kr/info/lawinfo/instruction/view.do?bbs_seq=20230800254', 'codex-source-check-20261228');
    legal_rate_api.insert_period('MINIMUM_WAGE_HOURLY', DATE '2025-01-01', DATE '2026-01-01', 10030, 'WON',
        '최저임금법 제10조제1항·제2항 | 고용노동부고시 제2024-50호 1. 최저임금액 | 확인 2026-12-28',
        'https://law.go.kr/LSW/flDownload.do?flSeq=143392457', 'codex-source-check-20261228');
    legal_rate_api.insert_period('MINIMUM_WAGE_HOURLY', DATE '2026-01-01', DATE '2027-01-01', 10320, 'WON',
        '최저임금법 제10조제1항·제2항 | 고용노동부고시 제2025-47호 1. 최저임금액 | 확인 2026-12-28',
        'https://www.law.go.kr/LSW/flDownload.do?flSeq=155278071', 'codex-source-check-20261228');
    legal_rate_api.insert_period('MINIMUM_WAGE_HOURLY', DATE '2027-01-01', DATE '2028-01-01', 10700, 'WON',
        '최저임금법 제10조제1항·제2항 | 고용노동부고시 제2026-60호 1. 최저임금액 | 확인 2026-12-28',
        'https://www.law.go.kr/LSW/flDownload.do?flSeq=167847381', 'codex-source-check-20261228');
END;
/
COMMIT;
