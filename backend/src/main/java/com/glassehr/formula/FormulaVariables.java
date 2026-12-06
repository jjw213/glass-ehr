package com.glassehr.formula;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 변수 이름을 출처별 공급자에게 보내 값을 구한다. 값이 없으면 계산을 실패시킨다. */
public final class FormulaVariables {

    private final Map<FormulaVariable.Source, FormulaVariableProvider> providers;

    private FormulaVariables(Map<FormulaVariable.Source, FormulaVariableProvider> providers) {
        this.providers = providers;
    }

    public static FormulaVariables of(List<FormulaVariableProvider> providers) {
        Map<FormulaVariable.Source, FormulaVariableProvider> bySource = new EnumMap<>(FormulaVariable.Source.class);
        for (FormulaVariableProvider p : providers) {
            if (bySource.put(p.source(), p) != null) {
                throw new IllegalArgumentException("같은 출처의 공급자가 둘입니다: " + p.source());
            }
        }
        return new FormulaVariables(bySource);
    }

    /** 시험 계산용: 이름→값 표본을 모든 출처의 값으로 쓴다. 등록되지 않은 이름이 있으면 거부한다. */
    public static FormulaVariables sample(Map<String, BigDecimal> sample) {
        Map<String, BigDecimal> copy = new HashMap<>();
        sample.forEach((name, value) -> {
            if (FormulaVariable.lookup(name).isEmpty()) {
                throw new FormulaException(FormulaException.Code.UNKNOWN_VARIABLE, "등록되지 않은 변수입니다: " + name);
            }
            if (value == null) {
                throw new FormulaException(FormulaException.Code.VARIABLE_UNAVAILABLE, "변수 값이 비어 있습니다: " + name);
            }
            copy.put(name, value);
        });
        Map<FormulaVariable.Source, FormulaVariableProvider> all = new EnumMap<>(FormulaVariable.Source.class);
        for (FormulaVariable.Source source : FormulaVariable.Source.values()) {
            all.put(source, new FormulaVariableProvider() {
                @Override
                public FormulaVariable.Source source() {
                    return source;
                }

                @Override
                public Optional<BigDecimal> value(String name) {
                    return Optional.ofNullable(copy.get(name));
                }
            });
        }
        return new FormulaVariables(all);
    }

    BigDecimal get(String name) {
        FormulaVariable.Definition def = FormulaVariable.lookup(name)
                .orElseThrow(() -> new FormulaException(FormulaException.Code.UNKNOWN_VARIABLE,
                        "등록되지 않은 변수입니다: " + name));
        FormulaVariableProvider provider = providers.get(def.source());
        Optional<BigDecimal> value = provider == null ? Optional.empty() : provider.value(name);
        return value.orElseThrow(() -> new FormulaException(FormulaException.Code.VARIABLE_UNAVAILABLE,
                "변수 값을 구하지 못했습니다: " + name));
    }
}
