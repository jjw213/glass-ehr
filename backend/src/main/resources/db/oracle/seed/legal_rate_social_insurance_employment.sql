-- 고용보험 상실월 부과 기준만 등록한다. 근거는 docs/legal-rate-seed-sources.md 참조.
--   EMPLOYMENT_LOSS_LOOKBACK_DAYS: 2024-01-01 부터 그 달에 퇴직(전근)한 경우 그 달 보험료를 월단위로 부과한다.
--     상실일은 이직한 날의 다음 날이라, 상실일에서 1일 뺀 날(퇴직일)이 속한 달까지 부과한다(국민연금·건강보험 키와 같은 의미).
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_LOSS_LOOKBACK_DAYS', '마지막 부과월 산정 시 상실일에서 뺄 일수', 'DAYS',
            '근로복지공단 월별보험료의 산정(24.1.1~ 해당 월에 퇴직·전근한 경우 그달 보험료를 월단위로 산정·부과) https://www.comwel.or.kr/comwel/paym/empl/noti/mont.jsp | 고용산재보험료징수법 제16조의4 | 고용보험법 제14조제1항(이직한 날의 다음 날 상실) | 확인 2026-12-28');
    legal_rate_api.insert_period('EMPLOYMENT_LOSS_LOOKBACK_DAYS', DATE '2024-01-01', NULL, 1, 'DAYS',
        '근로복지공단 월별보험료의 산정(24.1.1~ 퇴직한 달 월단위 부과) | 고용산재보험료징수법 제16조의4 | 고용보험법 제14조제1항 | 확인 2026-12-28',
        'https://www.comwel.or.kr/comwel/paym/empl/noti/mont.jsp', 'claude-source-check-20261228');
END;
/
COMMIT;
