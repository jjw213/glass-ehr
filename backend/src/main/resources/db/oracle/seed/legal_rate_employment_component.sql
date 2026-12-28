-- 근로복지공단 실무(2019 귀속분부터). 이 시드의 적용 범위는 2024년 1월 귀속분부터다.
-- 이미 같은 항목이 등록되어 있으면 덮어쓰지 않고 중단한다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('EMPLOYMENT_TRUNC_BY_COMPONENT', '고용보험 사업주 부담 항목별 절사 여부', 'COUNT',
            '근로복지공단 2020 보험료 신고 및 납부 안내(공단 실무, 2026-12-28 확인)');
    legal_rate_api.insert_period('EMPLOYMENT_TRUNC_BY_COMPONENT', DATE '2024-01-01', NULL, 1, 'COUNT',
        '공단 실무: 각 사업별로 원단위 이하 절사한 후 합산',
        'https://www.kawf.kr/aei/empNoticeView.do?selIdx=18596',
        'comwel-2020-20261228');
END;
/
COMMIT;
