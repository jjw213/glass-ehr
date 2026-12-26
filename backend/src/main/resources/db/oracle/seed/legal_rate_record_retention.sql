-- 근로자 명부·근로계약 서류 보존 기간(V010 항목 EMPLOYEE_RECORD_RETENTION_YEARS). 확인일: 2026-12-27. 사람 승인 전 운영 적용 금지.
-- 선행: V010(항목 등록), legal_rate_api. 이 파일은 항목·테이블을 만들지 않는다.
-- 근로기준법 제42조(계약 서류의 보존): 사용자는 근로자 명부와 대통령령으로 정하는 근로계약에 관한 중요한 서류를 3년간 보존.
-- 적용 시작: 법률 제8372호(2007-04-11 전부개정) 부칙 제1조 공포일 시행. 그 이전은 이 시드의 지원 범위 밖이다(그 전에 의무가 없었다는 뜻이 아님).
-- 기산점(퇴직일 등)은 근로기준법 시행령 제22조제2항을 따르며 RecordRetentionCalculator 가 계산한다. 값은 연 수만 넣는다.
-- 현행 원문: https://www.law.go.kr/법령/근로기준법/제42조
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
DECLARE
    v_count NUMBER;
BEGIN
    SELECT COUNT(*) INTO v_count FROM legal_rate_item
     WHERE item_code = 'EMPLOYEE_RECORD_RETENTION_YEARS' AND unit = 'YEARS';
    IF v_count <> 1 THEN
        RAISE_APPLICATION_ERROR(-20200, 'V010 legal_rate_item EMPLOYEE_RECORD_RETENTION_YEARS missing');
    END IF;
    SELECT COUNT(*) INTO v_count FROM legal_rate WHERE item_code = 'EMPLOYEE_RECORD_RETENTION_YEARS';
    IF v_count <> 0 THEN
        RAISE_APPLICATION_ERROR(-20201, 'record retention data exists; inspect before importing');
    END IF;
    legal_rate_api.insert_period(
        'EMPLOYEE_RECORD_RETENTION_YEARS', DATE '2007-04-11', NULL, 3, 'YEARS',
        '근로기준법 제42조; 법률 제8372호 부칙 제1조; 확인 2026-12-27',
        'https://www.law.go.kr/법령/근로기준법/제42조', 'claude-source-check-20261227');
END;
/
COMMIT;
