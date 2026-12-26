-- #298 신청서 양식 급여 연계 (승인 시 급여 입력 원장에 지급·공제 줄, 승인 후 취소 정산)
-- 설계: docs/common-parts-design.md 4.4(승인 후 연계)·4.5(버전은 연계 설정까지 불변)
--
-- 이 마이그레이션이 하는 일
--   1. form_def_version.link_rule: 연계 종류 PAYROLL 의 설정 JSON(지급/공제, 급여항목 고정 또는 칸 값별 매핑,
--      금액 출처 칸/고정값/계산식, 반영 월 규칙). 버전과 함께 넣기만 하고 고치지 않는다.
--   2. link_type 에 'PAYROLL' 을 더한다. PAYROLL 이면 설정이 있어야 하고 NONE 이면 없어야 한다.
--   3. form_request: 승인 후 취소 상태(CANCELLED)와 누가·언제·사유. 원장 줄 취소·정산은 서비스가 같은 트랜잭션에서 한다.
-- 원장 줄은 payroll_input(source_type 'REQUEST', source_ref 'FORM:<신청서 ID>')에 쌓인다(V085, 새 열 없음).
-- 법령 수치 없음. 과세 처리는 급여항목(pay_item, V124)을 따른다. *_code 열을 만들지 않는다.

ALTER TABLE form_def_version ADD (link_rule VARCHAR2(2000 CHAR));
ALTER TABLE form_def_version DROP CONSTRAINT ck_form_ver_link;
ALTER TABLE form_def_version ADD CONSTRAINT ck_form_ver_link CHECK (link_type IN ('NONE', 'PAYROLL'));
ALTER TABLE form_def_version ADD CONSTRAINT ck_form_ver_link_rule CHECK ((link_type = 'NONE' AND link_rule IS NULL)
    OR (link_type = 'PAYROLL' AND link_rule IS NOT NULL));

COMMENT ON COLUMN form_def_version.link_rule IS '급여 연계 설정 JSON(#298): direction, itemCode|itemField+itemMap, amountSource, monthRule';

ALTER TABLE form_request ADD (
    cancelled_by  VARCHAR2(50 CHAR),
    cancelled_at  TIMESTAMP(6),
    cancel_reason VARCHAR2(500 CHAR)
);
ALTER TABLE form_request DROP CONSTRAINT ck_form_req_status;
ALTER TABLE form_request ADD CONSTRAINT ck_form_req_status
    CHECK (status IN ('IN_PROGRESS', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'CANCELLED'));
ALTER TABLE form_request ADD CONSTRAINT ck_form_req_cancel CHECK ((status = 'CANCELLED' AND cancelled_by IS NOT NULL
        AND cancelled_at IS NOT NULL AND cancel_reason IS NOT NULL)
    OR (status <> 'CANCELLED' AND cancelled_by IS NULL AND cancelled_at IS NULL AND cancel_reason IS NULL));
