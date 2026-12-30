-- #503 일반 근로자 신고. 확인일 2026-12-30. 보험 영역 승인. 원문 미확인 기한은 적용 제외.
-- 수록 시작일·서식·조건은 docs/legal-rate-seed-sources.md #503 참조. 비대상과 선택 여부를 먼저 판정한다.
-- NEXT_MONTH_DAY와 CURRENT_MONTH_DAY는 달력 일자다. DAYS는 초일과 말일을 별도로 판정한다.
-- NHI_LOSS는 법 제10조의 자격 상실에 한정. EI·IA RETURN은 기존 휴직 종료일이 변경된 경우에만 사용한다.
-- 이직 시 EI_LOSS는 이직일 기준. 서식 상실일은 그 다음 날이다. 고용노동부 1350 답변 1. 신고기한 https://1350.moel.go.kr/rtmview.do?id=1000141367
-- IA_LOSS는 이직일과 상실일이 같은 달인 경우에 한정한다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NPS_ACQUIRE_REPORT_NEXT_MONTH_DAY', '국민연금 취득 기한(다음 달 일자)', 'COUNT',
        '보건복지부 국민연금법 제8조제1항·제11조제1항제1호·제21조제1항·시행규칙 제6조제1항제1호 | https://www.law.go.kr/법령/국민연금법시행규칙/제6조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NPS_ACQUIRE_REPORT_NEXT_MONTH_DAY', DATE '2026-02-13', NULL, 15, 'COUNT',
        '보건복지부 국민연금법 제8조제1항·제11조제1항제1호·제21조제1항·시행규칙 제6조제1항제1호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민연금법시행규칙/제6조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NPS_LOSS_REPORT_NEXT_MONTH_DAY', '국민연금 상실 기한(다음 달 일자)', 'COUNT',
        '보건복지부 국민연금법 제12조제1항제3호·제21조제1항·시행규칙 제6조제1항제2호 | https://www.law.go.kr/법령/국민연금법시행규칙/제6조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NPS_LOSS_REPORT_NEXT_MONTH_DAY', DATE '2026-02-13', NULL, 15, 'COUNT',
        '보건복지부 국민연금법 제12조제1항제3호·제21조제1항·시행규칙 제6조제1항제2호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민연금법시행규칙/제6조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NPS_RETURN_REPORT_NEXT_MONTH_DAY', '국민연금 복직 기한(다음 달 일자)', 'COUNT',
        '보건복지부 국민연금법 제21조제1항·제91조제1항제1호·시행규칙 제41조제2항 | https://www.law.go.kr/법령/국민연금법시행규칙/제41조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NPS_RETURN_REPORT_NEXT_MONTH_DAY', DATE '2026-02-13', NULL, 15, 'COUNT',
        '보건복지부 국민연금법 제21조제1항·제91조제1항제1호·시행규칙 제41조제2항 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민연금법시행규칙/제41조', 'codex-source-check-20261230');
    -- 사업장가입자의 기준소득월액 변경신청 기준 고시 보건복지부고시 제2026-32호 본문·부칙 제1조 (발령일 시행)
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NPS_WAGE_CHANGE_MIN_PERCENT', '국민연금 보수 변경 신청 최소 소득 변동률(절댓값)', 'PERCENT',
        '보건복지부 국민연금법 시행령 제9조제5항·시행규칙 제2조제1항제3호·보건복지부고시 제2026-32호 본문·부칙 제1조 | https://www.law.go.kr/법령/국민연금법시행령/제9조 | https://www.law.go.kr/행정규칙/사업장가입자의%20기준소득월액%20변경신청%20기준%20고시 | 확인 2026-12-30');
    legal_rate_api.insert_period('NPS_WAGE_CHANGE_MIN_PERCENT', DATE '2026-02-02', NULL, 20, 'PERCENT',
        '보건복지부 국민연금법 시행령 제9조제5항·시행규칙 제2조제1항제3호·보건복지부고시 제2026-32호 본문·부칙 제1조 | https://www.law.go.kr/법령/국민연금법시행령/제9조 | 확인 2026-12-30',
        'https://www.law.go.kr/행정규칙/사업장가입자의%20기준소득월액%20변경신청%20기준%20고시', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_ACQUIRE_REPORT_DAYS', '건강보험 취득 기한(사유 발생일부터)', 'DAYS',
        '보건복지부 국민건강보험법 제9조제1항제1호·제2항제1호·시행규칙 제4조제2항제1호 | https://www.law.go.kr/법령/국민건강보험법/제9조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_ACQUIRE_REPORT_DAYS', DATE '2026-12-24', NULL, 14, 'DAYS',
        '보건복지부 국민건강보험법 제9조제1항제1호·제2항제1호·시행규칙 제4조제2항제1호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법/제9조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_LOSS_REPORT_DAYS', '건강보험 상실 기한(사유 발생일부터)', 'DAYS',
        '보건복지부 국민건강보험법 제10조제1항제1호·제2항·시행규칙 제4조제4항제2호 | https://www.law.go.kr/법령/국민건강보험법/제10조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_LOSS_REPORT_DAYS', DATE '2026-12-24', NULL, 14, 'DAYS',
        '보건복지부 국민건강보험법 제10조제1항제1호·제2항·시행규칙 제4조제4항제2호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법/제10조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_RETURN_REPORT_DAYS', '건강보험 복직 기한(사유 발생일부터)', 'DAYS',
        '보건복지부 국민건강보험법 시행규칙 제50조제1항·제3항·제4항 | https://www.law.go.kr/법령/국민건강보험법시행규칙/제50조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_RETURN_REPORT_DAYS', DATE '2026-09-28', NULL, 14, 'DAYS',
        '보건복지부 국민건강보험법 시행규칙 제50조제1항·제3항·제4항 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법시행규칙/제50조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_WAGE_CHANGE_MIN_EMPLOYEES', '건강보험 보수 변경 의무 사업장 최소 상시근로자 수', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | https://www.law.go.kr/법령/국민건강보험법시행령/제36조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_WAGE_CHANGE_MIN_EMPLOYEES', DATE '2016-01-01', NULL, 100, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법시행령/제36조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_WAGE_CHANGE_NEXT_MONTH_FROM_DAY', '건강보험 보수 변경 다음 달 기한 적용 시작 일자', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | https://www.law.go.kr/법령/국민건강보험법시행령/제36조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_WAGE_CHANGE_NEXT_MONTH_FROM_DAY', DATE '2016-01-01', NULL, 15, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법시행령/제36조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_WAGE_CHANGE_REPORT_CURRENT_MONTH_DAY', '건강보험 보수 변경 1~14일 변경 기한(당월 일자)', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | https://www.law.go.kr/법령/국민건강보험법시행령/제36조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_WAGE_CHANGE_REPORT_CURRENT_MONTH_DAY', DATE '2016-01-01', NULL, 15, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법시행령/제36조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_WAGE_CHANGE_REPORT_NEXT_MONTH_DAY', '건강보험 보수 변경 15일 이후 변경 기한(다음 달 일자)', 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | https://www.law.go.kr/법령/국민건강보험법시행령/제36조 | 확인 2026-12-30');
    legal_rate_api.insert_period('NHI_WAGE_CHANGE_REPORT_NEXT_MONTH_DAY', DATE '2016-01-01', NULL, 15, 'COUNT',
        '보건복지부 국민건강보험법 시행령 제36조제2항 본문·단서 제1호·제2호·시행규칙 제41조·대통령령 제26743호 부칙 제1조 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/국민건강보험법시행령/제36조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EI_ACQUIRE_REPORT_NEXT_MONTH_DAY', '고용보험 취득 기한(다음 달 일자)', 'COUNT',
        '고용노동부 고용보험법 제13조제1항 본문·제15조제1항·시행령 제7조제1항·시행규칙 제5조제1항제1호 | https://www.law.go.kr/법령/고용보험법시행령/제7조 | 확인 2026-12-30');
    legal_rate_api.insert_period('EI_ACQUIRE_REPORT_NEXT_MONTH_DAY', DATE '2026-11-27', NULL, 15, 'COUNT',
        '고용노동부 고용보험법 제13조제1항 본문·제15조제1항·시행령 제7조제1항·시행규칙 제5조제1항제1호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/고용보험법시행령/제7조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EI_LOSS_REPORT_NEXT_MONTH_DAY', '고용보험 상실 기한(다음 달 일자)', 'COUNT',
        '고용노동부 고용보험법 제14조제1항제3호·제15조제1항·시행령 제7조제1항·시행규칙 제5조제1항제2호 | https://www.law.go.kr/법령/고용보험법시행령/제7조 | 확인 2026-12-30');
    legal_rate_api.insert_period('EI_LOSS_REPORT_NEXT_MONTH_DAY', DATE '2026-11-27', NULL, 15, 'COUNT',
        '고용노동부 고용보험법 제14조제1항제3호·제15조제1항·시행령 제7조제1항·시행규칙 제5조제1항제2호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/고용보험법시행령/제7조', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('IA_ACQUIRE_REPORT_NEXT_MONTH_DAY', '산재보험 취득 기한(다음 달 일자)', 'COUNT',
        '고용노동부 고용산재보험료징수법 제16조의10제3항제1호·제7항·시행령 제19조의7제3항제1호~제3호·제4항·시행규칙 제16조의7제1항제1호 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10 | 확인 2026-12-30');
    legal_rate_api.insert_period('IA_ACQUIRE_REPORT_NEXT_MONTH_DAY', DATE '2026-10-08', NULL, 15, 'COUNT',
        '고용노동부 고용산재보험료징수법 제16조의10제3항제1호·제7항·시행령 제19조의7제3항제1호~제3호·제4항·시행규칙 제16조의7제1항제1호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('IA_LOSS_REPORT_NEXT_MONTH_DAY', '산재보험 상실 기한(다음 달 일자)', 'COUNT',
        '고용노동부 고용산재보험료징수법 제16조의10제4항제1호·제7항·시행령 제19조의7제6항제1호~제3호·시행규칙 제16조의7제1항제1호 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10 | 확인 2026-12-30');
    legal_rate_api.insert_period('IA_LOSS_REPORT_NEXT_MONTH_DAY', DATE '2026-10-08', NULL, 15, 'COUNT',
        '고용노동부 고용산재보험료징수법 제16조의10제4항제1호·제7항·시행령 제19조의7제6항제1호~제3호·시행규칙 제16조의7제1항제1호 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EI_RETURN_REPORT_DAYS', '고용보험 복직 기한(사유 발생일부터)', 'DAYS',
        '고용노동부 고용산재보험료징수법 제16조의10제5항·제7항·시행령 제19조의7제7항제6호·제8항제1호가~다목·시행규칙 제16조의9제3항 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10 | 확인 2026-12-30');
    legal_rate_api.insert_period('EI_RETURN_REPORT_DAYS', DATE '2026-10-08', NULL, 14, 'DAYS',
        '고용노동부 고용산재보험료징수법 제16조의10제5항·제7항·시행령 제19조의7제7항제6호·제8항제1호가~다목·시행규칙 제16조의9제3항 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10', 'codex-source-check-20261230');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('IA_RETURN_REPORT_DAYS', '산재보험 복직 기한(사유 발생일부터)', 'DAYS',
        '고용노동부 고용산재보험료징수법 제16조의10제5항·제7항·시행령 제19조의7제7항제6호·제8항제1호가~다목·시행규칙 제16조의9제3항 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10 | 확인 2026-12-30');
    legal_rate_api.insert_period('IA_RETURN_REPORT_DAYS', DATE '2026-10-08', NULL, 14, 'DAYS',
        '고용노동부 고용산재보험료징수법 제16조의10제5항·제7항·시행령 제19조의7제7항제6호·제8항제1호가~다목·시행규칙 제16조의9제3항 | 확인 2026-12-30',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10', 'codex-source-check-20261230');
END;
/
COMMIT;
