-- 급여 계산 공제 항목 결과(2026-12-28 저장소 주인 요청): 급여항목 관리의 공제(DEDUCT) 항목을 계산 결과에 남긴다.
--   금액 = 그 달 급여 입력 원장 금액 합(수기·업로드·소급 조정) + 사원 급여 정보의 고정 공제(귀속월 말일 유효분).
--   지급 결과(pay_result_item)와 따로 둔다 — 지급 합계·과세·비과세·평균임금·비과세 한도 합산에 섞이지 않게.
--   실지급액 = 지급 합계 − (소득세 + 지방소득세 + 4대보험 근로자 공제 + 공제 항목 합계)는 화면이 계산해 보인다.
-- 법정 수치 없음.

CREATE TABLE pay_result_deduct (
    enter_cd    VARCHAR2(10 CHAR)   NOT NULL,
    run_id      NUMBER(15)          NOT NULL,
    emp_id      NUMBER(15)          NOT NULL,
    item_code   VARCHAR2(50 CHAR)   NOT NULL,
    item_name   VARCHAR2(100 CHAR)  NOT NULL,
    sort_seq    NUMBER(5)           NOT NULL,
    amount      NUMBER(15)          NOT NULL,
    basis_text  VARCHAR2(1000 CHAR) NOT NULL,
    input_ids   VARCHAR2(4000 CHAR),

    CONSTRAINT pk_pay_result_deduct PRIMARY KEY (enter_cd, run_id, emp_id, item_code),
    CONSTRAINT ck_pay_result_deduct_enter CHECK (REGEXP_LIKE(enter_cd, '^[A-Z0-9]+$', 'c') AND LENGTH(enter_cd) >= 2),
    CONSTRAINT fk_pay_result_deduct_enter FOREIGN KEY (enter_cd) REFERENCES enter_company (enter_cd),
    CONSTRAINT fk_pay_result_deduct_result FOREIGN KEY (enter_cd, run_id, emp_id)
        REFERENCES pay_result (enter_cd, run_id, emp_id) ON DELETE CASCADE
);
