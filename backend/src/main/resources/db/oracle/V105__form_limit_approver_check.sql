-- #294 신청서 양식 한도·횟수·대상자 조건, 승인자 전용 확인 칸
-- form_def.limit_rule: 양식별 신청 한도(JSON). 기간(YEAR·HALF·MONTH·TENURE), 횟수·금액 한도, 금액 칸, 기준 칸.
--   사내 복리후생 규정 값이며 법정 기준값이 아니다. NULL = 한도 없음.
-- form_request.checks_json: 결재자만 체크하는 확인 칸(APPROVER_CHECK) 기록(JSON). 칸 키 → 체크 여부·결재자 사원 ID·시각.

ALTER TABLE form_def ADD (limit_rule VARCHAR2(1000 CHAR));
ALTER TABLE form_request ADD (checks_json CLOB);

COMMENT ON COLUMN form_def.limit_rule IS '신청 한도 JSON(#294): period, maxCount, maxAmount, amountField, perField';
COMMENT ON COLUMN form_request.checks_json IS '결재자 확인 칸 기록 JSON(#294): {칸키: {checked, empId, at}}';

-- 한도 계산(사원·양식별 진행 중·승인 건 조회)용
CREATE INDEX ix_form_req_limit ON form_request (enter_cd, form_id, emp_id, status, submitted_at);
