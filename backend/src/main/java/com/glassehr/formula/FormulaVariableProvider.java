package com.glassehr.formula;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * 한 출처(급여·근태 집계·근속 등)의 변수 값을 주는 공급자. 계산 대상(사원·귀속월)에 묶인 상태로 만든다.
 * 값을 구할 수 없으면 빈 값을 돌려준다 — 0으로 대신하지 않는다(설계 2.2).
 */
public interface FormulaVariableProvider {

    FormulaVariable.Source source();

    Optional<BigDecimal> value(String name);
}
