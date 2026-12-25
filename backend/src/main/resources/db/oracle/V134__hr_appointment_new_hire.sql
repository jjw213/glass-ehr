-- #446 입사 발령으로 신규 사원 등록(채용 → 발령 흐름).
-- 인사발령 화면에서 신규 입사자 정보와 함께 저장한 입사 발령은 사원 행을 같이 만들었다는 표시를 남긴다.
-- 확정 전에 이 발령을 지우면 함께 만든 사원도 지운다(다른 데이터가 붙었으면 FK 가 막아 409).
-- 이미 등록한 사원에게 낸 입사 발령(N)은 지워도 사원을 지우지 않는다.
ALTER TABLE hr_appointment ADD (
    new_hire_yn VARCHAR2(1 CHAR) DEFAULT 'N' NOT NULL
        CONSTRAINT ck_hr_appt_new_hire CHECK (new_hire_yn IN ('Y', 'N'))
);

COMMENT ON COLUMN hr_appointment.new_hire_yn IS '신규 입사자 정보와 함께 사원을 만든 입사 발령이면 Y(#446)';
