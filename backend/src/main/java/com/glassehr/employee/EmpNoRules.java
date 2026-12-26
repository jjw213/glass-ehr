package com.glassehr.employee;

/** 법인별 사번 규칙 읽기(V143). 구현: {@link EmpNoRuleService}. */
public interface EmpNoRules {

    /** 규칙이 없는 구현(시험용). */
    EmpNoRules DEFAULT_ONLY = new EmpNoRules() {
        @Override
        public EmpNoRule find(String enterCd) {
            return EmpNoRule.DEFAULT;
        }

        @Override
        public void lockEnter(String enterCd) {
            // 시험용: 잠그지 않는다
        }
    };

    /** 법인의 사번 규칙. 없으면 {@link EmpNoRule#DEFAULT}. */
    EmpNoRule find(String enterCd);

    /** 법인 행 잠금(SELECT ... FOR UPDATE). 형식에 사업장이 없을 때 채번 전에 잡는다. */
    void lockEnter(String enterCd);
}
