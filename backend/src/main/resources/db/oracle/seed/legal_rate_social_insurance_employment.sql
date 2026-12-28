-- 고용·산재보험 월별보험료 (2026-12-28 확인). 기존 사회보험 시드 적용 후 실행한다.
-- 끝수 10원은 근로복지공단 실무 기준이다. 징수법 제16조의3제1항은 월별보험료 산정 근거다.
-- https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/제16조의3
-- 법률 제19209호 부칙 제1조제2호·제2조에 따라 2024년 1월분부터 퇴직월까지 월단위 부과.
-- https://www.law.go.kr/법령/고용보험법/제14조 (제1항제3호 이직일 다음 날 상실)
-- 법률 제21472호 제16조의4 시행일은 두 월단위 기준의 종료일(미포함)이다.
-- https://www.law.go.kr/법령/고용보험및산업재해보상보험의보험료징수등에관한법률/(21472,20270101)/제16조의4
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    legal_rate_api.set_end('EMPLOYMENT_ACQUIRE_MONTH_DAY', DATE '2024-01-01', DATE '2027-01-01');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_PREMIUM_TRUNC_UNIT', '고용보험료 끝수 버림 단위', 'WON',
            '근로복지공단 실무 기준 | 부과고지사업장 정산보험료 산정방식 개선 공지(사업주·근로자 부담 보험료 각각 원단위 절사) https://kawf.kr/aei/empNoticeView.do?selIdx=18596 | 근로복지공단 보수총액 신고 안내책자(2025) 월보험료 원단위 절사 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의3제1항 | 확인 2026-12-28');
    legal_rate_api.insert_period('EMPLOYMENT_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '근로복지공단 실무 기준 | 월별보험료 각각 원단위 절사(정산보험료 산정방식 개선 공지, 2024-04) | 고용산재보험료징수법 제16조의3제1항 | 확인 2026-12-28',
        'https://kawf.kr/aei/empNoticeView.do?selIdx=18596', 'claude-source-check-20261228');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT', '산재보험료 끝수 버림 단위', 'WON',
            '근로복지공단 실무 기준 | 보수총액 신고 안내책자(2025): 월보험료 원단위 절사, 정산방식 개선으로 개인별 산재보험료 최대 110원 감소 | 근로복지공단 정산보험료 산정방식 개선 공지 https://kawf.kr/aei/empNoticeView.do?selIdx=18596 | 고용산재보험료징수법 제16조의3제1항 | 확인 2026-12-28');
    legal_rate_api.insert_period('INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '근로복지공단 실무 기준 | 월보험료 원단위 절사(보수총액 신고 안내책자 2025) | 고용산재보험료징수법 제16조의3제1항 | 확인 2026-12-28',
        'https://kawf.kr/aei/empNoticeView.do?selIdx=18596', 'claude-source-check-20261228');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_LOSS_LOOKBACK_DAYS', '마지막 부과월 산정 시 상실일에서 뺄 일수', 'DAYS',
            '근로복지공단 실무 기준 | 월별보험료의 산정(24.1.1~ 해당 월에 퇴직·전근한 경우 그달 보험료를 월단위로 산정·부과) https://www.comwel.or.kr/comwel/paym/empl/noti/mont.jsp | 고용산재보험료징수법 제16조의4(법률 제19209호 부칙 제2조) | 고용보험법 제14조제1항제3호(이직한 날의 다음 날 상실) | 확인 2026-12-28');
    legal_rate_api.insert_period('EMPLOYMENT_LOSS_LOOKBACK_DAYS', DATE '2024-01-01', DATE '2027-01-01', 1, 'DAYS',
        '근로복지공단 실무 기준 | 월별보험료의 산정(24.1.1~ 퇴직한 달 월단위 부과) | 고용산재보험료징수법 제16조의4(법률 제19209호 부칙 제2조) | 고용보험법 제14조제1항제3호 | 확인 2026-12-28',
        'https://www.comwel.or.kr/comwel/paym/empl/noti/mont.jsp', 'claude-source-check-20261228');
END;
/
COMMIT;
