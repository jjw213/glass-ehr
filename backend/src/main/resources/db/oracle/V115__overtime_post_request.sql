-- V115 (#372): 연장·휴일근로 사후 신청 구분.
--
--   overtime_request.post_yn       Y = 근로를 시작한 뒤에 낸 사후 신청, N = 사전 신청(기존 신청 모두 N).
--   overtime_request.no_record_yn  Y = 사후 신청인데 그 날 출퇴근 기록이 없어 기록 범위를 확인하지 못함.
--                                  법인 설정이 '허용하되 경고'일 때만 Y 로 저장되고 결재 화면에 "기록 없음" 경고를 띄운다.
-- 사후 신청 허용 여부·기한·기록 없는 날 처리·사후 결재선은 enter_setting 키(OVERTIME_REQUEST_TIMING 등)라
-- 테이블을 만들지 않는다. 법령 수치 없음(회사 운영 설정).

ALTER TABLE overtime_request ADD (
    post_yn       CHAR(1) DEFAULT 'N' NOT NULL,
    no_record_yn  CHAR(1) DEFAULT 'N' NOT NULL
);
ALTER TABLE overtime_request ADD CONSTRAINT ck_overtime_request_post CHECK (post_yn IN ('Y', 'N'));
ALTER TABLE overtime_request ADD CONSTRAINT ck_overtime_request_norec
    CHECK (no_record_yn IN ('Y', 'N') AND (no_record_yn = 'N' OR post_yn = 'Y'));
