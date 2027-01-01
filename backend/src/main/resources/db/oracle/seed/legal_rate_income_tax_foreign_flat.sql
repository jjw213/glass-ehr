-- #570 원문 확인 2027-01-01. 종료일 제외. 소득 발생일·경과조치와 개시 시한의 해석은 docs/legal-rate-seed-sources.md 참조.
SET DEFINE OFF
WHENEVER OSERROR EXIT FAILURE ROLLBACK
WHENEVER SQLERROR EXIT FAILURE ROLLBACK
BEGIN
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_FOREIGN_FLAT_FILE_DAY', '외국인 단일세율 원천징수 신청 기한(근로 제공월 다음 달 일자)', 'COUNT', '조세특례제한법 시행령 제16조의2제6항 | 확인 2027-01-02');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_FILE_DAY', DATE '2011-04-01', NULL, 10, 'COUNT',
        '조세특례제한법 시행령 제16조의2제6항(신설 당시 제2항) | 법률 제10406호 부칙 제1조 단서·제10조 | 확인 2027-01-02', 'https://www.law.go.kr/LSW/lsLinkProc.do?joNo=001602&lsClsCd=L&lsNm=조세특례제한법시행령&mode=11', 'codex-source-check-20270102');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_FOREIGN_FLAT_MAX_YEARS', '외국인근로자 단일세율 적용기간', 'YEARS', '조세특례제한법 제18조의2제2항 | https://www.law.go.kr/lsLawLinkInfo.do?chrClsCd=010202&lsJoLnkSeq=1001022467 | 확인 2027-01-01');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_MAX_YEARS', DATE '2014-01-01', DATE '2023-01-01', 5, 'YEARS',
        '조세특례제한법 제18조의2제2항 | 법률 제12173호 부칙 제1조·제59조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_MAX_YEARS', DATE '2023-01-01', NULL, 20, 'YEARS',
        '조세특례제한법 제18조의2제2항 | 법률 제19199호 부칙 제1조·제10조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_FOREIGN_FLAT_RATE', '외국인근로자 단일세율', 'PERCENT', '조세특례제한법 제18조의2제2항·제4항 | https://www.law.go.kr/lsLawLinkInfo.do?chrClsCd=010202&lsJoLnkSeq=1001022467 | 확인 2027-01-01');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_RATE', DATE '2011-04-01', DATE '2013-01-01', 15, 'PERCENT',
        '조세특례제한법 제18조의2제2항·제4항 | 법률 제10406호 부칙 제1조 단서·제10조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_RATE', DATE '2013-01-01', DATE '2017-01-01', 17, 'PERCENT',
        '조세특례제한법 제18조의2제2항·제4항 | 법률 제11614호 부칙 제1조·제2조제1항 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_RATE', DATE '2017-01-01', DATE '2027-01-01', 19, 'PERCENT',
        '조세특례제한법 제18조의2제2항·제4항 | 법률 제14390호 부칙 제1조·제10조제1항~제3항 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_RATE', DATE '2027-01-01', NULL, 21, 'PERCENT',
        '조세특례제한법 제18조의2제2항·제4항 | 법률 제22152호 부칙 제1조·제43조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis)
    VALUES ('INCOME_TAX_FOREIGN_FLAT_START_DEADLINE', '외국인근로자 국내 최초 근로 개시 시한(YYYYMMDD)', 'COUNT', '조세특례제한법 제18조의2제2항 본문 | https://www.law.go.kr/lsLawLinkInfo.do?chrClsCd=010202&lsJoLnkSeq=1001022467 | 확인 2027-01-01');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_START_DEADLINE', DATE '2017-01-01', DATE '2019-01-01', 20181231, 'COUNT',
        '조세특례제한법 제18조의2제2항 본문 | 법률 제14390호 부칙 제1조·제10조제2항 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_START_DEADLINE', DATE '2019-01-01', DATE '2022-01-01', 20211231, 'COUNT',
        '조세특례제한법 제18조의2제2항 본문 | 법률 제16009호 부칙 제1조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_START_DEADLINE', DATE '2022-01-01', DATE '2024-01-01', 20231231, 'COUNT',
        '조세특례제한법 제18조의2제2항 본문 | 법률 제18634호 부칙 제1조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_START_DEADLINE', DATE '2024-01-01', DATE '2027-01-01', 20261231, 'COUNT',
        '조세특례제한법 제18조의2제2항 본문 | 법률 제19936호 부칙 제1조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
    legal_rate_api.insert_period('INCOME_TAX_FOREIGN_FLAT_START_DEADLINE', DATE '2027-01-01', NULL, 20291231, 'COUNT',
        '조세특례제한법 제18조의2제2항 본문 | 법률 제22152호 부칙 제1조·제43조 | 확인 2027-01-01', 'https://www.law.go.kr/LSW/lsRvsDocListP.do?chrClsCd=010102&lsId=001584', 'codex-source-check-20270101');
END;
/
COMMIT;
