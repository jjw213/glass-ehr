-- #35 연차 유급휴가 사용 촉진 기준값. 국가법령정보센터·고용노동부 원문 확인일 2026-12-09.
-- #35 구현의 legal_rate_item 등록 후 SQL*Plus에서 실행한다. 적용례는 docs/legal-rate-seed-sources.md 참조.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_1ST_BEFORE_MONTHS', DATE '2012-08-02', NULL, 6, 'MONTHS',
        '근로기준법 제61조제1항제1호; 확인 2026-12-09', 'https://www.law.go.kr/LSW/lsSideInfoP.do?docCls=jo&joBrNo=00&joNo=0061&lsiSeq=283457&urlMode=lsScJoRltInfoR', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_1ST_WINDOW_DAYS', DATE '2012-08-02', NULL, 10, 'DAYS',
        '근로기준법 제61조제1항제1호; 확인 2026-12-09', 'https://www.law.go.kr/LSW/lsSideInfoP.do?docCls=jo&joBrNo=00&joNo=0061&lsiSeq=283457&urlMode=lsScJoRltInfoR', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_EMPLOYEE_REPLY_DAYS', DATE '2012-08-02', NULL, 10, 'DAYS',
        '근로기준법 제61조제1항제2호·제2항제2호; 확인 2026-12-09', 'https://www.law.go.kr/LSW/lsSideInfoP.do?docCls=jo&joBrNo=00&joNo=0061&lsiSeq=283457&urlMode=lsScJoRltInfoR', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_2ND_BEFORE_MONTHS', DATE '2012-08-02', NULL, 2, 'MONTHS',
        '근로기준법 제61조제1항제2호; 확인 2026-12-09', 'https://www.law.go.kr/LSW/lsSideInfoP.do?docCls=jo&joBrNo=00&joNo=0061&lsiSeq=283457&urlMode=lsScJoRltInfoR', 'codex-20261209');

    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_U1Y_1ST_BEFORE_MONTHS', DATE '2020-03-31', NULL, 3, 'MONTHS',
        '근로기준법 제61조제2항제1호 본문 및 법률 제17185호 부칙 제1조·제2조; 확인 2026-12-09', 'https://www.law.go.kr/%EB%B2%95%EB%A0%B9/%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95/(17185,20200331)', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_BEFORE_MONTHS', DATE '2020-03-31', NULL, 1, 'MONTHS',
        '근로기준법 제61조제2항제1호 단서 및 법률 제17185호 부칙 제1조·제2조; 확인 2026-12-09', 'https://www.law.go.kr/%EB%B2%95%EB%A0%B9/%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95/(17185,20200331)', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_WINDOW_DAYS', DATE '2020-03-31', NULL, 5, 'DAYS',
        '근로기준법 제61조제2항제1호 단서 및 법률 제17185호 부칙 제1조·제2조; 확인 2026-12-09', 'https://www.law.go.kr/%EB%B2%95%EB%A0%B9/%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95/(17185,20200331)', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_U1Y_2ND_BEFORE_MONTHS', DATE '2020-03-31', NULL, 1, 'MONTHS',
        '근로기준법 제61조제2항제2호 본문 및 법률 제17185호 부칙 제1조·제2조; 확인 2026-12-09', 'https://www.law.go.kr/%EB%B2%95%EB%A0%B9/%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95/(17185,20200331)', 'codex-20261209');
    legal_rate_api.insert_period('ANNUAL_LEAVE_PROMO_U1Y_2ND_LATE_BEFORE_DAYS', DATE '2020-03-31', NULL, 10, 'DAYS',
        '근로기준법 제61조제2항제2호 단서 및 법률 제17185호 부칙 제1조·제2조; 확인 2026-12-09', 'https://www.law.go.kr/%EB%B2%95%EB%A0%B9/%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95/(17185,20200331)', 'codex-20261209');
END;
/
COMMIT;
