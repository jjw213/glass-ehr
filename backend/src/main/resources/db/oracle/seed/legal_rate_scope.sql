-- #170 규모별 법령 적용 기준. 국가법령정보센터 원문 확인일: 2026-11-30.
-- 선행: V055의 legal_scope_item 및 legal_scope. 이 파일은 테이블이나 키를 만들지 않는다.
-- 각 키의 첫 행 effective_from 전 날짜는 의무 부존재가 아니라 이 시드의 지원 범위 밖이다.
-- effective_to는 배타적이다. 같은 scope_key의 기간은 서로 겹치지 않는다.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
DECLARE
    v_count NUMBER;
BEGIN
    SELECT COUNT(*) INTO v_count
      FROM legal_scope_item
     WHERE scope_key IN (
        'OVERTIME_PREMIUM', 'ANNUAL_LEAVE', 'DISMISSAL_JUSTIFICATION',
        'DISMISSAL_WRITTEN_NOTICE', 'PUBLIC_HOLIDAY_PAID',
        'WEEKLY_OVERTIME_LIMIT', 'RECRUITMENT_PROCEDURE'
     );
    IF v_count <> 7 THEN
        RAISE_APPLICATION_ERROR(-20550, '#170 V055 legal_scope_item prerequisites missing');
    END IF;

    SELECT COUNT(*) INTO v_count
      FROM legal_scope
     WHERE scope_key IN (
        'OVERTIME_PREMIUM', 'ANNUAL_LEAVE', 'DISMISSAL_JUSTIFICATION',
        'DISMISSAL_WRITTEN_NOTICE', 'PUBLIC_HOLIDAY_PAID',
        'WEEKLY_OVERTIME_LIMIT', 'RECRUITMENT_PROCEDURE'
     );
    IF v_count <> 0 THEN
        RAISE_APPLICATION_ERROR(-20551, '#170 legal scope data exists; inspect before importing');
    END IF;

    SELECT COUNT(*) INTO v_count
      FROM legal_rate_item
     WHERE (item_code = 'REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS' AND unit = 'MONTHS')
        OR (item_code = 'REGULAR_HEADCOUNT_UNDER_DAYS_RATIO' AND unit = 'RATIO');
    IF v_count <> 2 THEN
        RAISE_APPLICATION_ERROR(-20552, '#173 V059 legal_rate_item prerequisites missing');
    END IF;

    SELECT COUNT(*) INTO v_count
      FROM legal_rate
     WHERE item_code IN (
        'REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS',
        'REGULAR_HEADCOUNT_UNDER_DAYS_RATIO'
     );
    IF v_count <> 0 THEN
        RAISE_APPLICATION_ERROR(-20553, '#173 regular headcount data exists; inspect before importing');
    END IF;

    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('OVERTIME_PREMIUM', DATE '2007-07-01', NULL, 5, '근로기준법', '제56조',
        '근로기준법 제11조제1항·제2항, 시행령 제7조·별표 1(제56조 제외), 법률 제8372호 부칙 제1조; 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsId=001872', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('ANNUAL_LEAVE', DATE '2007-07-01', NULL, 5, '근로기준법', '제60조',
        '근로기준법 제11조제1항·제2항, 시행령 제7조·별표 1(제60조 제외), 법률 제8372호 부칙 제1조; 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsId=001872', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('DISMISSAL_JUSTIFICATION', DATE '2007-07-01', NULL, 5, '근로기준법', '제23조제1항',
        '근로기준법 제11조제1항·제2항, 시행령 제7조·별표 1(제23조제2항만 포함), 법률 제8372호 부칙 제1조; 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsId=001872', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('DISMISSAL_WRITTEN_NOTICE', DATE '2007-07-01', NULL, 5, '근로기준법', '제27조',
        '근로기준법 제11조제1항·제2항, 시행령 제7조·별표 1(제27조 제외), 법률 제8372호 부칙 제1조; 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsId=001872', 'codex-source-check-20261130');

    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('PUBLIC_HOLIDAY_PAID', DATE '2020-01-01', DATE '2021-01-01', 300, '근로기준법', '제55조제2항',
        '근로기준법 제55조제2항, 법률 제15513호 부칙 제1조제4항제1호(상시 300명 이상); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=202870', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('PUBLIC_HOLIDAY_PAID', DATE '2021-01-01', DATE '2022-01-01', 30, '근로기준법', '제55조제2항',
        '근로기준법 제55조제2항, 법률 제15513호 부칙 제1조제4항제2호(상시 30명 이상 300명 미만); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=202870', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('PUBLIC_HOLIDAY_PAID', DATE '2022-01-01', NULL, 5, '근로기준법', '제55조제2항',
        '근로기준법 제55조제2항, 법률 제15513호 부칙 제1조제4항제3호(상시 5명 이상 30명 미만); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=202870', 'codex-source-check-20261130');

    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('WEEKLY_OVERTIME_LIMIT', DATE '2018-07-01', DATE '2020-01-01', 300, '근로기준법', '제53조제1항',
        '근로기준법 제53조제1항, 법률 제15513호 부칙 제1조제2항제1호(상시 300명 이상); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=202870', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('WEEKLY_OVERTIME_LIMIT', DATE '2020-01-01', DATE '2021-07-01', 50, '근로기준법', '제53조제1항',
        '근로기준법 제53조제1항, 법률 제15513호 부칙 제1조제2항제2호(상시 50명 이상 300명 미만); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=202870', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('WEEKLY_OVERTIME_LIMIT', DATE '2021-07-01', NULL, 5, '근로기준법', '제53조제1항',
        '근로기준법 제53조제1항, 법률 제15513호 부칙 제1조제2항제3호(상시 5명 이상 50명 미만); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=202870', 'codex-source-check-20261130');

    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('RECRUITMENT_PROCEDURE', DATE '2015-01-01', DATE '2016-01-01', 300, '채용절차의 공정화에 관한 법률', '제3조',
        '채용절차법 제3조, 법률 제12326호 부칙 제1조제1호·제2조(시행 후 최초 개시 채용절차); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=150453', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('RECRUITMENT_PROCEDURE', DATE '2016-01-01', DATE '2017-01-01', 100, '채용절차의 공정화에 관한 법률', '제3조',
        '채용절차법 제3조, 법률 제12326호 부칙 제1조제2호·제2조(시행 후 최초 개시 채용절차); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=150453', 'codex-source-check-20261130');
    INSERT INTO legal_scope (scope_key, effective_from, effective_to, min_headcount, law_name, law_article, legal_basis, source_url, created_by)
    VALUES ('RECRUITMENT_PROCEDURE', DATE '2017-01-01', NULL, 30, '채용절차의 공정화에 관한 법률', '제3조',
        '채용절차법 제3조, 법률 제12326호 부칙 제1조제3호·제2조(시행 후 최초 개시 채용절차); 확인 2026-11-30',
        'https://www.law.go.kr/LSW/lsInfoP.do?lsiSeq=150453', 'codex-source-check-20261130');

    legal_rate_api.insert_period('REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS', DATE '2008-07-01', NULL, 1, 'MONTHS',
        '근로기준법 제11조제3항, 시행령 제7조의2제1항; 사유 발생일 전 1개월; 법률 제8960호·대통령령 제20873호 부칙 제1조; 확인 2026-12-01',
        'https://www.law.go.kr/lsLinkProc.do?joNo=000702&lsClsCd=L&lsNm=%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95+%EC%8B%9C%ED%96%89%EB%A0%B9&mode=11',
        'codex-source-check-20261201');
    legal_rate_api.insert_period('REGULAR_HEADCOUNT_UNDER_DAYS_RATIO', DATE '2008-07-01', NULL, 0.5, 'RATIO',
        '근로기준법 시행령 제7조의2제2항제1호·제2호; 법 적용 기준 미달 일수의 가동 일수 2분의 1 경계; 대통령령 제20873호 부칙 제1조; 확인 2026-12-01',
        'https://www.law.go.kr/lsLinkProc.do?joNo=000702&lsClsCd=L&lsNm=%EA%B7%BC%EB%A1%9C%EA%B8%B0%EC%A4%80%EB%B2%95+%EC%8B%9C%ED%96%89%EB%A0%B9&mode=11',
        'codex-source-check-20261201');
END;
/
COMMIT;
