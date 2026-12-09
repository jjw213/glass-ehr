-- #36 배우자 출산전후휴가의 산전 사용 시작일. 원문 확인일 2026-12-09.
-- #36 구현에서 DAYS 항목을 등록한 뒤 최초 1회 실행한다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    -- 남녀고용평등법 제18조의2제3항 및 법률 제21476호 부칙 제1조
    legal_rate_api.insert_period('SPOUSE_MATERNITY_LEAVE_PRENATAL_START_DAYS', DATE '2026-09-18', NULL, 50, 'DAYS',
        '남녀고용평등법 제18조의2제3항 및 법률 제21476호 부칙 제1조',
        'https://www.law.go.kr/LSW/lsRvsDocListP.do?lsId=000130&lsRvsGubun=all', 'codex-20261209');
END;
/
COMMIT;
