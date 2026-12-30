-- #494 건강보험 휴직 경감·분납 기준. 확인일 2026-12-29·30. 사람 승인 전 운영 적용 금지.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    -- 수록 하한은 대조한 시행본 기준. 분납 상한은 휴직 귀속월이 아닌 분할납부 신청일로 조회한다.
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_LEAVE_REDUCTION_MIN_MONTHS', '건강보험 휴직 경감 최소 기간', 'MONTHS',
        '보건복지부 국민건강보험법 시행규칙 제46조제5호 | https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=280189 | 확인 2026-12-29');
    legal_rate_api.insert_period('NHI_LEAVE_REDUCTION_MIN_MONTHS', DATE '2025-12-01', NULL, 1, 'MONTHS',
        '보건복지부 국민건강보험법 시행규칙 제46조제5호 | 확인 2026-12-29',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=280189', 'codex-source-check-20261229');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_GENERAL_LEAVE_REDUCTION_RATE', '건강보험 일반 휴직 보험료 차액 경감률(육아휴직 제외)', 'PERCENT',
        '보건복지부 보험료 경감고시 제8조 본문 | https://www.law.go.kr/LSW/flDownload.do?flSeq=160161447 | 확인 2026-12-29');
    legal_rate_api.insert_period('NHI_GENERAL_LEAVE_REDUCTION_RATE', DATE '2026-01-01', NULL, 50, 'PERCENT',
        '보건복지부 보험료 경감고시 제8조 본문 | 확인 2026-12-29',
        'https://www.law.go.kr/LSW/flDownload.do?flSeq=160161447', 'codex-source-check-20261229');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_LEAVE_INSTALLMENT_MIN_MULTIPLE', '건강보험 유예분 분납 신청 최소 월 보험료 배수', 'COUNT',
        '보건복지부 국민건강보험법 시행규칙 제50조제6항 단서 | https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=280189 | 확인 2026-12-29');
    legal_rate_api.insert_period('NHI_LEAVE_INSTALLMENT_MIN_MULTIPLE', DATE '2025-12-01', NULL, 3, 'COUNT',
        '보건복지부 국민건강보험법 시행규칙 제50조제6항 단서 | 확인 2026-12-29',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=280189', 'codex-source-check-20261229');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_LEAVE_INSTALLMENT_MAX_COUNT', '건강보험 유예분 분납 최대 횟수(신청일 기준)', 'COUNT',
        '보건복지부 국민건강보험법 시행규칙 제50조제7항 전단·보건복지부령 제1202호 부칙 제1조·제2조 | https://www.law.go.kr/lsInfoP.do?lsiSeq=290599&viewCls=lsRvsDocInfoR | 확인 2026-12-29');
    legal_rate_api.insert_period('NHI_LEAVE_INSTALLMENT_MAX_COUNT', DATE '2025-12-01', DATE '2026-09-28', 10, 'COUNT',
        '보건복지부 국민건강보험법 시행규칙 제50조제7항 전단(개정 전) | 확인 2026-12-29',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=280189', 'codex-source-check-20261229');
    legal_rate_api.insert_period('NHI_LEAVE_INSTALLMENT_MAX_COUNT', DATE '2026-09-28', NULL, 12, 'COUNT',
        '보건복지부 국민건강보험법 시행규칙 제50조제7항 전단·보건복지부령 제1202호 부칙 제1조·제2조 | 확인 2026-12-29',
        'https://www.law.go.kr/lsInfoP.do?lsiSeq=290599&viewCls=lsRvsDocInfoR', 'codex-source-check-20261229');
    -- 시행일이 속하는 달부터 적용. 비율의 소수 자릿수이며 분납 끝수와 별개다.
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('LONG_TERM_CARE_RATIO_SCALE', '장기요양보험료율 대비율 반올림 후 소수 자릿수', 'COUNT',
        '보건복지부 노인장기요양보험법 제9조제1항·법률 제21690호 부칙 제1조·제3조 | https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=286217&viewCls=lsRvsDocInfoR | 확인 2026-12-30');
    legal_rate_api.insert_period('LONG_TERM_CARE_RATIO_SCALE', DATE '2026-11-01', NULL, 4, 'COUNT',
        '보건복지부 노인장기요양보험법 제9조제1항·법률 제21690호 부칙 제1조·제3조 | 확인 2026-12-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=286217&viewCls=lsRvsDocInfoR', 'codex-source-check-20261230');
END;
/
COMMIT;
