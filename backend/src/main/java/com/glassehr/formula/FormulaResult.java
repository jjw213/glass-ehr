package com.glassehr.formula;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 계산 결과와 계산 근거.
 *
 * @param value     최종 값(뒤쪽 0 제거)
 * @param variables 계산에 실제로 쓴 변수와 그 값(if 에서 고르지 않은 쪽의 변수는 없다)
 * @param steps     부분식별 값, 계산한 순서대로
 */
public record FormulaResult(BigDecimal value, Map<String, BigDecimal> variables, List<Step> steps) {

    /** 부분식 원문과 그 값(숫자 또는 조건의 참·거짓). */
    public record Step(String expression, String value) {}
}
