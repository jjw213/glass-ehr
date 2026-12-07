package com.glassehr.target;

/** 잘못된 대상자 조건(400). 다른 법인 사원·부서·코드도 "없는 값"으로 같은 400 을 낸다(1.4). */
public class TargetRuleException extends RuntimeException {

    public TargetRuleException(String message) {
        super(message);
    }
}
