-- 데이터 가져오기: 발령 이력·근로계약 대상과 사원 화면 "가져온 기록" (#207). 설계: docs/saas-design.md 2장(고객사·법인은 세션에서만)
--
-- 이 마이그레이션이 하는 일
--   1. import_batch_item.emp_id: 가져온 건의 사원. 사원 화면에서 그 사원에 대해 가져온 사원·발령·근로계약 기록을 찾는다.
--      되돌리면 사원 행이 지워질 수 있으므로(사원 가져오기 되돌리기) ref_id 처럼 employee 로 FK 를 걸지 않는다.
--   2. 이미 있는 사원(EMPLOYEE) 묶음 행은 ref_id 가 사원 id 라 그대로 채운다.
--   3. (법인, 사원) 조회 인덱스.
-- 법령 수치 계산 없음. *_code 열을 만들지 않는다(CodeReferencesSchemaScriptTest).

ALTER TABLE import_batch_item ADD (emp_id NUMBER(19));

UPDATE import_batch_item i SET emp_id = ref_id
 WHERE EXISTS (SELECT 1 FROM import_batch b
                WHERE b.enter_cd = i.enter_cd AND b.batch_id = i.batch_id AND b.target = 'EMPLOYEE');

CREATE INDEX ix_import_batch_item_emp ON import_batch_item (enter_cd, emp_id);
