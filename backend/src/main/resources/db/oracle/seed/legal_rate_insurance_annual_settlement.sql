-- #504 민간 근로자 연말정산 일반 규정. 확인일 2026-12-31. 사람 승인 전 운영 적용 금지.
-- 공단 재산정일 기준. 개정 전 재산정 후 개정일 이후 징수도 종전 기준을 적용한다.
-- 법정 한도와 실제 승인 회차는 다르다. 정관 개정 시차와 특례는 docs/legal-rate-seed-sources.md 참조.
-- 2026-12-31 사람 확인: 2024-05-07 이후 재산정분은 종전 5회나 법정 상한으로 기본 회차를 정하지 않는다.
-- 공단 공식 근거 확보 전까지 기본 회차·끝수 배분 자동 계산을 보류하고 확정 고지 일정만 사용한다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_ANNUAL_INSTALLMENT_MAX_COUNT', '건강보험 연말정산 신청 분납 법정 상한', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항·대통령령 제34497호 부칙 제1조·제3조·대통령령 제36675호에서 상한 유지 | https://www.law.go.kr/lsRvsDocListP.do?lsId=002813 | 확인 2026-12-31');
    legal_rate_api.insert_period('NHI_ANNUAL_INSTALLMENT_MAX_COUNT', DATE '2018-03-20', DATE '2024-05-07', 10, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항제1호·대통령령 제28710호 부칙 및 제34497호 부칙 제1조·제3조 | 확인 2026-12-31',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261231');
    legal_rate_api.insert_period('NHI_ANNUAL_INSTALLMENT_MAX_COUNT', DATE '2024-05-07', NULL, 12, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항·대통령령 제34497호 부칙 제1조·제3조·대통령령 제36675호에서 상한 유지 | 확인 2026-12-31',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261231');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_ANNUAL_INSTALLMENT_DEFAULT_COUNT', '건강보험 정기 연말정산 일반 기본 회차(특례 제외)', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항제1호·대통령령 제28710호 부칙 및 제34497호 부칙 제1조·제3조 본문·제32047호 제39조제4항 단서 특례 제외 | https://www.law.go.kr/lsRvsDocListP.do?lsId=002813 | 확인 2026-12-31');
    legal_rate_api.insert_period('NHI_ANNUAL_INSTALLMENT_DEFAULT_COUNT', DATE '2018-03-20', DATE '2024-05-07', 5, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항제1호·대통령령 제28710호 부칙 및 제34497호 부칙 제1조·제3조 본문·제32047호 제39조제4항 단서 특례 제외 | 확인 2026-12-31',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261231');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_ANNUAL_INSTALLMENT_MIN_MULTIPLE', '건강보험 연말정산 고지월 근로자 보험료 대비 최소 배수', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항·대통령령 제34497호 부칙 제1조·제3조·제36675호 부칙 제1조·제2조 | https://www.law.go.kr/lsRvsDocListP.do?lsId=002813 | 확인 2026-12-31');
    legal_rate_api.insert_period('NHI_ANNUAL_INSTALLMENT_MIN_MULTIPLE', DATE '2018-03-20', DATE '2024-05-07', 1, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항제1호·대통령령 제28710호 부칙 및 제34497호 부칙 제1조·제3조 | 확인 2026-12-31',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261231');
    legal_rate_api.insert_period('NHI_ANNUAL_INSTALLMENT_MIN_MULTIPLE', DATE '2024-05-07', DATE '2026-10-01', 1, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제39조제4항·대통령령 제34497호 부칙 제1조·제3조·제36675호 부칙 제1조·제2조 | 확인 2026-12-31',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=002813', 'codex-source-check-20261231');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_ANNUAL_INSTALLMENT_MIN_AMOUNT', '건강보험 연말정산 근로자 추가징수액 분납 하한', 'WON',
        '보건복지부 국민건강보험법 시행령 제39조제4항·제32조제2호가목·대통령령 제36675호 부칙 제1조·제2조제1호·제2호 https://www.law.go.kr/LSW/lsInfoR.do?chrClsCd=010202&efYd=20261001&lsiSeq=289701 | 보건복지부 월별 건강보험료액의 상한과 하한에 관한 고시 제2025-222호 제3조제1호·부칙 제1조·제2조 | https://www.law.go.kr/LSW/admRulLsInfoR.do?admRulSeq=2100000270472&chrClsCd=010201 | 확인 2026-12-31');
    legal_rate_api.insert_period('NHI_ANNUAL_INSTALLMENT_MIN_AMOUNT', DATE '2026-10-01', NULL, 20160, 'WON',
        '보건복지부 국민건강보험법 시행령 제39조제4항·제32조제2호가목·대통령령 제36675호 부칙 제1조·제2조제1호·제2호 https://www.law.go.kr/LSW/lsInfoR.do?chrClsCd=010202&efYd=20261001&lsiSeq=289701 | 보건복지부 월별 건강보험료액의 상한과 하한에 관한 고시 제2025-222호 제3조제1호·부칙 제1조·제2조 | 확인 2026-12-31',
        'https://www.law.go.kr/LSW/admRulLsInfoR.do?admRulSeq=2100000270472&chrClsCd=010201', 'codex-source-check-20261231');
END;
/
COMMIT;
