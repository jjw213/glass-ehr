-- #425 원문 확인 2026-12-29. 상시근로자 30인 이상. 5인 미만 적용 경과 규정 제외.
-- 법률 제7379호 부칙 제1조 본문 https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=66567
-- 법률 제10967호 부칙 제1조 https://www.law.go.kr/LSW/lsRvsDocListP.do?lsId=009883&chrClsCd=010102
-- 2012-07-26 전부개정 전후 제4조·제8조의 하한은 동일하다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('SEVERANCE_DAYS_PER_YEAR', '계속근로 1년당 최소 평균임금 일수', 'DAYS', '근로자퇴직급여 보장법 제8조제1항 | https://www.law.go.kr/법령/근로자퇴직급여보장법/제8조 | 확인 2026-12-29');
    legal_rate_api.insert_period('SEVERANCE_DAYS_PER_YEAR', DATE '2005-12-01', NULL, 30, 'DAYS',
        '근로자퇴직급여 보장법 제8조제1항 | 법률 제7379호 부칙 제1조 본문 | 확인 2026-12-29', 'https://www.law.go.kr/법령/근로자퇴직급여보장법/제8조', 'codex-source-check-20261229');

    -- 2005-12-01은 이 시드의 법 적용 시작일. 제정 전에도 365로 일할한 사례가 있다.
    -- 청주지법 2002나2110 이유 중 786/365 https://www.law.go.kr/LSW/precInfoP.do?mode=0&precSeq=69566
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('SEVERANCE_PRORATION_DAYS', '퇴직금 재직일수 일할 분모', 'DAYS', '근로자퇴직급여 보장법 제8조제1항 | https://www.law.go.kr/법령/근로자퇴직급여보장법/제8조 | 고용노동부 퇴직금 계산 예제 다 | 확인 2026-12-29');
    legal_rate_api.insert_period('SEVERANCE_PRORATION_DAYS', DATE '2005-12-01', NULL, 365, 'DAYS',
        '근로자퇴직급여 보장법 제8조제1항 | 법률 제7379호 부칙 제1조 본문 | 고용노동부 퇴직금 계산 예제 다 | 확인 2026-12-29', 'https://www.moel.go.kr/retirementpayCal.do', 'codex-source-check-20261229');

    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('SEVERANCE_MIN_SERVICE_YEARS', '퇴직급여 최소 계속근로기간', 'YEARS', '근로자퇴직급여 보장법 제4조제1항 단서 | https://www.law.go.kr/법령/근로자퇴직급여보장법/제4조 | 확인 2026-12-29');
    legal_rate_api.insert_period('SEVERANCE_MIN_SERVICE_YEARS', DATE '2005-12-01', NULL, 1, 'YEARS',
        '근로자퇴직급여 보장법 제4조제1항 단서 | 법률 제7379호 부칙 제1조 본문 | 확인 2026-12-29', 'https://www.law.go.kr/법령/근로자퇴직급여보장법/제4조', 'codex-source-check-20261229');

    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('SEVERANCE_MIN_WEEKLY_HOURS', '퇴직급여 4주 평균 1주 소정근로시간 하한', 'HOURS', '근로자퇴직급여 보장법 제4조제1항 단서 | https://www.law.go.kr/법령/근로자퇴직급여보장법/제4조 | 확인 2026-12-29');
    legal_rate_api.insert_period('SEVERANCE_MIN_WEEKLY_HOURS', DATE '2005-12-01', NULL, 15, 'HOURS',
        '근로자퇴직급여 보장법 제4조제1항 단서 | 법률 제7379호 부칙 제1조 본문 | 확인 2026-12-29', 'https://www.law.go.kr/법령/근로자퇴직급여보장법/제4조', 'codex-source-check-20261229');

    -- 2005-12-01부터 구 제13조제1호가목, 2012-07-26부터 제20조제1항.
    -- 비율은 항목 사전에만 둔다. 임금총액을 적용일의 분모로 나누어 하한을 계산한다.
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('DC_CONTRIBUTION_RATIO', '확정기여형 사용자 부담금 하한 비율', 'RATIO', '근로자퇴직급여 보장법 구 제13조제1호가목·현 제20조제1항 | 연간 임금총액의 1/12 이상 | https://www.law.go.kr/법령/근로자퇴직급여보장법/제20조 | 확인 2026-12-29');

    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('DC_CONTRIBUTION_DENOMINATOR', '확정기여형 사용자 부담금 하한 비율의 분모', 'COUNT', '근로자퇴직급여 보장법 구 제13조제1호가목·현 제20조제1항 | 연간 임금총액의 1/12 이상 | https://www.law.go.kr/법령/근로자퇴직급여보장법/제20조 | 확인 2026-12-29');
    legal_rate_api.insert_period('DC_CONTRIBUTION_DENOMINATOR', DATE '2005-12-01', NULL, 12, 'COUNT',
        '근로자퇴직급여 보장법 구 제13조제1호가목·현 제20조제1항 | 법률 제7379호 부칙 제1조 본문 | 확인 2026-12-29', 'https://www.law.go.kr/법령/근로자퇴직급여보장법/제20조', 'codex-source-check-20261229');
END;
/
COMMIT;
