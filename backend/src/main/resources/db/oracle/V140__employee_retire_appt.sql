-- V140 (2026-12-26): 근로자 명부 퇴직 기록을 만든 퇴직 발령.
--
-- 퇴직 발령 확정이 근로자 명부 퇴직일·사유·보존기한을 채운다(AppointmentService#confirm). 퇴직 처리 화면·퇴직 API 로 먼저 기록돼 있던
-- 퇴직을 발령이 재사용했을 때 발령 취소가 그 기록까지 지우지 않도록, 발령이 직접 채운 경우에만 그 발령 ID 를 남긴다.
-- 이 값이 있으면 퇴직 처리(체크리스트) 등록이 같은 퇴직일 기록을 그대로 두고 체크리스트만 더한다(RetirementService#register).
-- 법정 수치 없음.

ALTER TABLE employee ADD (retire_appt_id NUMBER(10));

ALTER TABLE employee ADD CONSTRAINT ck_employee_retire_appt
    CHECK (retire_appt_id IS NULL OR retire_date IS NOT NULL);
