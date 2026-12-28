-- 고용·산재보험 월별보험료 끝수와 상실월 부과(2026-12-28). legal_rate_social_insurance.sql 에 없던 세 항목만 넣는다
-- (그 파일은 이미 적용돼 다시 실행되지 않으므로 새 파일). 시작일 포함, 종료일 제외. 근거는 docs/legal-rate-seed-sources.md 참조.
--   EMPLOYMENT_PREMIUM_TRUNC_UNIT / INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT: 근로복지공단은 근로자·사업주 부담 보험료를
--     월평균보수 × 보험료율로 산정한 뒤 각각 원단위(10원 미만) 절사한다.
--   EMPLOYMENT_LOSS_LOOKBACK_DAYS: 2024-01-01 부터 그 달에 퇴직(전근)한 경우 그 달 보험료를 월단위로 부과한다.
--     상실일은 이직한 날의 다음 날이라, 상실일에서 1일 뺀 날(퇴직일)이 속한 달까지 부과한다(국민연금·건강보험 키와 같은 의미).
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_PREMIUM_TRUNC_UNIT', '고용보험료 끝수 버림 단위', 'WON',
            '근로복지공단 부과고지사업장 정산보험료 산정방식 개선 공지(사업주·근로자 부담 보험료 각각 원단위 절사) https://kawf.kr/aei/empNoticeView.do?selIdx=18596 | 근로복지공단 보수총액 신고 안내책자(2025) 월보험료 원단위 절사 | 고용보험 및 산업재해보상보험의 보험료징수 등에 관한 법률 제16조의3제1항 | 확인 2026-12-28');
    legal_rate_api.insert_period('EMPLOYMENT_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '근로복지공단 월별보험료 각각 원단위 절사(정산보험료 산정방식 개선 공지, 2024-04) | 고용산재보험료징수법 제16조의3제1항 | 확인 2026-12-28',
        'https://kawf.kr/aei/empNoticeView.do?selIdx=18596', 'claude-source-check-20261228');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT', '산재보험료 끝수 버림 단위', 'WON',
            '근로복지공단 보수총액 신고 안내책자(2025): 월보험료 원단위 절사, 정산방식 개선으로 개인별 산재보험료 최대 110원 감소 | 근로복지공단 정산보험료 산정방식 개선 공지 https://kawf.kr/aei/empNoticeView.do?selIdx=18596 | 고용산재보험료징수법 제16조의3제1항 | 확인 2026-12-28');
    legal_rate_api.insert_period('INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT', DATE '2024-01-01', NULL, 10, 'WON',
        '근로복지공단 월보험료 원단위 절사(보수총액 신고 안내책자 2025) | 고용산재보험료징수법 제16조의3제1항 | 확인 2026-12-28',
        'https://kawf.kr/aei/empNoticeView.do?selIdx=18596', 'claude-source-check-20261228');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_LOSS_LOOKBACK_DAYS', '마지막 부과월 산정 시 상실일에서 뺄 일수', 'DAYS',
            '근로복지공단 월별보험료의 산정(24.1.1~ 해당 월에 퇴직·전근한 경우 그달 보험료를 월단위로 산정·부과) https://www.comwel.or.kr/comwel/paym/empl/noti/mont.jsp | 고용산재보험료징수법 제16조의4 | 고용보험법 제14조제1항(이직한 날의 다음 날 상실) | 확인 2026-12-28');
    legal_rate_api.insert_period('EMPLOYMENT_LOSS_LOOKBACK_DAYS', DATE '2024-01-01', NULL, 1, 'DAYS',
        '근로복지공단 월별보험료의 산정(24.1.1~ 퇴직한 달 월단위 부과) | 고용산재보험료징수법 제16조의4 | 고용보험법 제14조제1항 | 확인 2026-12-28',
        'https://www.comwel.or.kr/comwel/paym/empl/noti/mont.jsp', 'claude-source-check-20261228');
END;
/
COMMIT;
