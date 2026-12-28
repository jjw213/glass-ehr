-- #493 휴직 신청·신고 기한. 확인일 2026-12-28. 사람 승인 전 운영 적용 금지.
-- NEXT_MONTH_DAY는 다음 달 1일을 1로 센 순번이다. 발생일에 더하지 않는다.
-- 건강보험은 대조한 2022-07-01 시행본부터 수록. 경감 산식은 docs/legal-rate-seed-sources.md 참고.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    -- 수록 시작일 근거: https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=82470
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NPS_PAYMENT_EXCEPTION_REPORT_NEXT_MONTH_DAY', '국민연금 사업장가입자 납부예외 신청 기한(다음 달 첫날부터 센 순번)', 'COUNT',
        '보건복지부 국민연금법 제91조제1항제1호·시행령 제61조제1항·시행규칙 제41조제1항 | https://www.law.go.kr/법령/국민연금법시행규칙/제41조 | 확인 2026-12-28');
    legal_rate_api.insert_period('NPS_PAYMENT_EXCEPTION_REPORT_NEXT_MONTH_DAY', DATE '2007-12-31', NULL, 15, 'COUNT',
        '보건복지부 국민연금법 제91조제1항제1호·시행령 제61조제1항·시행규칙 제41조제1항 | 확인 2026-12-28',
        'https://www.law.go.kr/법령/국민연금법시행규칙/제41조', 'codex-source-check-20261228');
    -- 수록 시작일 근거: https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=243717
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('NHI_LEAVE_DEFERMENT_REPORT_DAYS', '건강보험 휴직자 보수월액보험료 납입고지 유예 신청 기한(사유 발생일부터)', 'DAYS',
        '보건복지부 국민건강보험법 제79조제5항·시행규칙 제50조제1항 | https://www.law.go.kr/법령/국민건강보험법시행규칙/제50조 | 확인 2026-12-28');
    legal_rate_api.insert_period('NHI_LEAVE_DEFERMENT_REPORT_DAYS', DATE '2022-07-01', NULL, 14, 'DAYS',
        '보건복지부 국민건강보험법 제79조제5항·시행규칙 제50조제1항 | 확인 2026-12-28',
        'https://www.law.go.kr/법령/국민건강보험법시행규칙/제50조', 'codex-source-check-20261228');
    -- 수록 시작일 근거: https://www.law.go.kr/lsInfoP.do?efYd=20110101&lsiSeq=103790
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EI_IA_LEAVE_REPORT_DAYS', '고용·산재 근로자 휴직 등 신고 기한(사유 발생일부터)', 'DAYS',
        '고용노동부 고용산재보험료징수법 제16조의10제5항·시행령 제19조의7제7항제1호~제3호·시행규칙 제16조의9제1항 | https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10 | 확인 2026-12-28');
    legal_rate_api.insert_period('EI_IA_LEAVE_REPORT_DAYS', DATE '2011-01-01', NULL, 14, 'DAYS',
        '고용노동부 고용산재보험료징수법 제16조의10제5항·시행령 제19조의7제7항제1호~제3호·시행규칙 제16조의9제1항 | 확인 2026-12-28',
        'https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의10', 'codex-source-check-20261228');
END;
/
COMMIT;
