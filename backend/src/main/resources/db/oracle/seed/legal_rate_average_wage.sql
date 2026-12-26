-- #463 원문 확인 2026-12-26. 법률 제8372호 전부개정 시행일부터 지원.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('AVG_WAGE_PERIOD_MONTHS', '평균임금 산정기간', 'MONTHS', '근로기준법 제2조제1항제6호 | https://www.law.go.kr/법령/근로기준법/제2조 | 확인 2026-12-26');
    legal_rate_api.insert_period('AVG_WAGE_PERIOD_MONTHS', DATE '2007-04-11', NULL, 3, 'MONTHS',
        '근로기준법 제2조제1항제6호 | 법률 제8372호 | 확인 2026-12-26', 'https://www.law.go.kr/법령/근로기준법/제2조', 'codex-source-check-20261226');
END;
/
COMMIT;
