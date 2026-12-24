-- #297 급여항목 마스터 및 WON 단위 마이그레이션 적용 후 한 번 실행. 원문 확인 2026-12-24.
-- 기간은 시작일 포함, 종료일 제외. NULL은 고정 원화 한도 없음. 자격·실비·자녀 수는 별도 판단.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NONTAX_MEAL_MONTHLY_LIMIT', '식사대 월 한도', 'WON',
            '소득세법 제12조제3호러목(식사 기타 음식물 미제공) | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1001059372 | 확인 2026-12-24');
    INSERT INTO payroll_nontax_kind (kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order)
    VALUES ('MEAL', '식사대', '소득세법 제12조제3호러목(식사 기타 음식물 미제공) | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1001059372 | 확인 2026-12-24',
            'NONTAX_MEAL_MONTHLY_LIMIT', 'MONTH', 10);
    legal_rate_api.insert_period('NONTAX_MEAL_MONTHLY_LIMIT', DATE '1996-08-22', DATE '2004-01-01', 50000, 'WON',
        '구 소득세법 시행령 제17조의2제2호, 대통령령 제15138호 부칙 제1항 | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=003956', 'codex-source-check-20261224');
    legal_rate_api.insert_period('NONTAX_MEAL_MONTHLY_LIMIT', DATE '2004-01-01', DATE '2023-01-01', 100000, 'WON',
        '구 소득세법 시행령 제17조의2제2호, 대통령령 제18173호 부칙 제1조·제2조 | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=003956', 'codex-source-check-20261224');
    legal_rate_api.insert_period('NONTAX_MEAL_MONTHLY_LIMIT', DATE '2023-01-01', NULL, 200000, 'WON',
        '소득세법 제12조제3호러목, 법률 제18975호 부칙 제1조·제2조(받는 날 기준) | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=001565', 'codex-source-check-20261224');

    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NONTAX_CAR_ALLOWANCE_MONTHLY_LIMIT', '자가운전보조금 월 한도', 'WON',
            '소득세법 제12조제3호자목·소득세법 시행령 제12조제3호(본인 소유·본인 명의 임차 차량 직접 운전, 업무상 시내출장 등 실제 여비 대신 사내 지급기준에 따라 지급) | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1028395329 | 확인 2026-12-24');
    INSERT INTO payroll_nontax_kind (kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order)
    VALUES ('CAR_ALLOWANCE', '자가운전보조금', '소득세법 제12조제3호자목·소득세법 시행령 제12조제3호(본인 소유·본인 명의 임차 차량 직접 운전, 업무상 시내출장 등 실제 여비 대신 사내 지급기준에 따라 지급) | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1028395329 | 확인 2026-12-24',
            'NONTAX_CAR_ALLOWANCE_MONTHLY_LIMIT', 'MONTH', 20);
    legal_rate_api.insert_period('NONTAX_CAR_ALLOWANCE_MONTHLY_LIMIT', DATE '1991-01-01', NULL, 200000, 'WON',
        '구 소득세법 시행령 제8조제3호, 대통령령 제13194호 부칙 제1조·제2조 | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=003956', 'codex-source-check-20261224');

    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NONTAX_CHILDCARE_MONTHLY_LIMIT', '보육수당 월 한도', 'WON',
            '소득세법 제12조제3호머목2)(과세기간 개시일 기준 6세 이하, 2026년부터 해당 자녀 1명당) | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1033237287 | 확인 2026-12-24');
    INSERT INTO payroll_nontax_kind (kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order)
    VALUES ('CHILDCARE', '보육수당', '소득세법 제12조제3호머목2)(과세기간 개시일 기준 6세 이하, 2026년부터 해당 자녀 1명당) | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1033237287 | 확인 2026-12-24',
            'NONTAX_CHILDCARE_MONTHLY_LIMIT', 'MONTH', 30);
    legal_rate_api.insert_period('NONTAX_CHILDCARE_MONTHLY_LIMIT', DATE '2004-01-01', DATE '2024-01-01', 100000, 'WON',
        '구 소득세법 제12조제4호더목, 법률 제7006호 부칙 제1조·제2조 | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=001565', 'codex-source-check-20261224');
    legal_rate_api.insert_period('NONTAX_CHILDCARE_MONTHLY_LIMIT', DATE '2024-01-01', DATE '2026-01-01', 200000, 'WON',
        '구 소득세법 제12조제3호머목, 법률 제19933호 부칙 제1조·제2조제3항(지급일 기준) | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=001565', 'codex-source-check-20261224');
    legal_rate_api.insert_period('NONTAX_CHILDCARE_MONTHLY_LIMIT', DATE '2026-01-01', NULL, 200000, 'WON',
        '소득세법 제12조제3호머목2), 법률 제21221호 부칙 제1조·제3조(지급일 기준, 해당 자녀 1명당) | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=001565', 'codex-source-check-20261224');

    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NONTAX_PRODUCTION_OVERTIME_ANNUAL_LIMIT', '생산직 연장·야간·휴일근로수당(광산·일용 제외) 연 한도', 'WON',
            '소득세법 제12조제3호더목·소득세법 시행령 제17조제1항·제2항제1호(요건 충족 시 통상임금에 더하여 받는 급여, 광산·일용근로자 제외) | https://www.law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1031479889 | 확인 2026-12-24');
    INSERT INTO payroll_nontax_kind (kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order)
    VALUES ('PRODUCTION_OVERTIME', '생산직 연장·야간·휴일근로수당(광산·일용 제외)', '소득세법 제12조제3호더목·소득세법 시행령 제17조제1항·제2항제1호(요건 충족 시 통상임금에 더하여 받는 급여, 광산·일용근로자 제외) | https://www.law.go.kr/lsLinkCommonInfo.do?lsJoLnkSeq=1031479889 | 확인 2026-12-24',
            'NONTAX_PRODUCTION_OVERTIME_ANNUAL_LIMIT', 'YEAR', 40);
    legal_rate_api.insert_period('NONTAX_PRODUCTION_OVERTIME_ANNUAL_LIMIT', DATE '1990-01-01', DATE '1994-01-01', 1800000, 'WON',
        '구 소득세법 시행령 제12조의3제2항, 대통령령 제12877호 부칙 제1조·제2조 | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=003956', 'codex-source-check-20261224');
    legal_rate_api.insert_period('NONTAX_PRODUCTION_OVERTIME_ANNUAL_LIMIT', DATE '1994-01-01', NULL, 2400000, 'WON',
        '구 소득세법 시행령 제12조의3제2항, 대통령령 제14083호 부칙 제1조·제2조 | 확인 2026-12-24',
        'https://www.law.go.kr/lsRvsDocListP.do?lsId=003956', 'codex-source-check-20261224');

    INSERT INTO payroll_nontax_kind (kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order)
    VALUES ('SELF_TUITION', '본인 학자금', '소득세법 제12조제3호아목·소득세법 시행령 제11조제1호~제3호(요건 충족 시 해당 과세기간 납입할 금액 한도) | https://www.law.go.kr/LSW/lsSideInfoP.do?docCls=jo&joBrNo=00&joNo=0011&lsiSeq=290841&urlMode=lsScJoRltInfoR | 확인 2026-12-24',
            NULL, NULL, 50);

    INSERT INTO payroll_nontax_kind (kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order)
    VALUES ('BIRTH_SUPPORT', '출산지원금', '소득세법 제12조제3호머목1)(특수관계인 제외, 출생 후 2년 이내 최대 두 차례 등 요건 충족 시 전액), 법률 제20615호 부칙 제1조·제3조 | https://www.law.go.kr/lsLinkCommonInfo.do?chrClsCd=010202&lsJoLnkSeq=1033237287 | 확인 2026-12-24',
            NULL, NULL, 60);
END;
/
COMMIT;
