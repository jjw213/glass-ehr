-- V082 (#36): 법정 모성보호·가족돌봄 휴가 신청. 설계: docs/leave-request-design.md '법정휴가(#36)'
--
-- 1. legal_rate 항목: 배우자 출산휴가를 출산 전에 쓸 수 있는 시작일(출산예정일 N일 전). 값은 시드
--    seed/legal_rate_spouse_leave_prenatal.sql(남녀고용평등법 제18조의2제3항, 법률 제21476호 부칙 제1조).
--    코드 목록은 com.glassehr.legalrate.LegalRateItem 과 같아야 한다(LegalRateItemRegistrationTest).
-- 2. leave_request 가 법정휴가(처리방식 STATUTORY: 출산전후휴가·배우자 출산휴가·생리휴가·가족돌봄휴가)를 받는다.
--    출산 정보(임신·출산 민감정보)는 신청자·결재자·전체 조회 권한자만 본다(LeaveService). 팀 현황에는 나오지 않는다.
--      due_date              출산예정일(출산전후휴가 필수, 배우자 출산휴가는 출산일과 둘 중 하나 이상)
--      birth_date            실제 출산일
--      multiple_birth_yn     다태아(출산전후휴가만)
--      premature_yn          미숙아 요건 충족(출산전후휴가만, 출산일 필요)
--      prenatal_split_reason 출산전후휴가 산전 분할 사유(근로기준법 시행령 제43조제1항제1호~제3호, NONE = 법정 사유 없음)
-- 3. leave_request_day.paid_yn: 휴가일별 유급 여부. 법정휴가는 유급 일수(legal_rate)를 넘는 날이 무급이라 신청 단위가
--    아니라 날마다 둔다(근로기준법 제74조제4항 최초 60일·다태아 75일, 남녀고용평등법 제18조의2제1항).
--    기존 행은 신청의 paid_yn 을 복사한다.
-- 정규식에 중괄호를 쓰지 않는다(V006). 값이 넷인 IN 목록은 항목 등록 형식과 헷갈리므로 나눠 쓴다
-- (LegalRateItemRegistrationTest 가 이 파일의 ('코드', '이름', '단위', '근거')를 항목으로 읽는다).
-- JPA 엔티티: com.glassehr.attendance.LeaveRequest, LeaveRequestDay (ddl-auto: validate)

INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis) VALUES
    ('SPOUSE_MATERNITY_LEAVE_PRENATAL_START_DAYS', '배우자 출산휴가 출산 전 사용 시작(출산예정일 전 일수)', 'DAYS',
     '남녀고용평등과 일ㆍ가정 양립 지원에 관한 법률 제18조의2 제3항');

ALTER TABLE leave_request DROP CONSTRAINT ck_leave_request_process;
ALTER TABLE leave_request ADD CONSTRAINT ck_leave_request_process
    CHECK (process_type = 'STATUTORY' OR process_type IN ('ANNUAL', 'COMPANY', 'UNPAID'));

ALTER TABLE leave_request ADD (
    due_date               DATE,
    birth_date             DATE,
    multiple_birth_yn      VARCHAR2(1 CHAR),
    premature_yn           VARCHAR2(1 CHAR),
    prenatal_split_reason  VARCHAR2(30 CHAR)
);
ALTER TABLE leave_request ADD CONSTRAINT ck_leave_request_birth_dates
    CHECK ((due_date IS NULL OR due_date = TRUNC(due_date)) AND (birth_date IS NULL OR birth_date = TRUNC(birth_date)));
ALTER TABLE leave_request ADD CONSTRAINT ck_leave_request_birth_info
    CHECK ((due_date IS NULL AND birth_date IS NULL AND multiple_birth_yn IS NULL AND premature_yn IS NULL
            AND prenatal_split_reason IS NULL)
        OR process_type = 'STATUTORY');
ALTER TABLE leave_request ADD CONSTRAINT ck_leave_request_birth_yn
    CHECK ((multiple_birth_yn IS NULL OR multiple_birth_yn IN ('Y', 'N'))
        AND (premature_yn IS NULL OR premature_yn IN ('Y', 'N'))
        AND (premature_yn IS NULL OR premature_yn = 'N' OR birth_date IS NOT NULL));
ALTER TABLE leave_request ADD CONSTRAINT ck_leave_request_split_reason
    CHECK (prenatal_split_reason IS NULL OR prenatal_split_reason = 'NONE' OR prenatal_split_reason IN
        ('MISCARRIAGE_HISTORY', 'AGE_40_OR_OVER', 'MISCARRIAGE_RISK_DIAGNOSIS'));
COMMENT ON COLUMN leave_request.due_date IS '출산예정일(법정휴가, 민감정보)';
COMMENT ON COLUMN leave_request.birth_date IS '실제 출산일(법정휴가, 민감정보)';

ALTER TABLE leave_request_day ADD (paid_yn VARCHAR2(1 CHAR) DEFAULT 'N' NOT NULL);
UPDATE leave_request_day d SET paid_yn = (SELECT r.paid_yn FROM leave_request r
    WHERE r.enter_cd = d.enter_cd AND r.request_id = d.request_id);
ALTER TABLE leave_request_day ADD CONSTRAINT ck_leave_request_day_paid CHECK (paid_yn IN ('Y', 'N'));
COMMENT ON COLUMN leave_request_day.paid_yn IS '그날 유급 여부(법정휴가는 legal_rate 유급 일수까지)';
