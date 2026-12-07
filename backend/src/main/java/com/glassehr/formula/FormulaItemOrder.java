package com.glassehr.formula;

import com.glassehr.formula.FormulaException.Code;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 항목 식의 {@code ITEM_*} 참조로 의존 그래프를 만들어 계산 순서(위상 정렬)를 정한다.
 * 순환이 있으면 순환 경로와 함께 거부한다(설계 2.4).
 */
public final class FormulaItemOrder {

    private FormulaItemOrder() {}

    /**
     * @param formulas 항목코드 → 식. 식 없이 값만 있는 항목은 넣지 않는다.
     * @return 계산 순서(참조되는 항목이 먼저). 같은 단계는 항목코드 순.
     */
    public static List<String> order(Map<String, Formula> formulas) {
        Map<String, Formula> sorted = new TreeMap<>(formulas);
        for (Map.Entry<String, Formula> e : sorted.entrySet()) {
            for (String ref : e.getValue().itemRefs()) {
                if (!sorted.containsKey(ref)) {
                    throw new FormulaException(Code.UNKNOWN_ITEM,
                            e.getKey() + " 의 식이 없는 항목을 참조합니다: " + FormulaVariable.ITEM_PREFIX + ref);
                }
            }
        }
        List<String> out = new ArrayList<>();
        Map<String, Integer> state = new HashMap<>(); // 1 = 방문 중, 2 = 끝
        for (String code : sorted.keySet()) {
            visit(code, sorted, state, new ArrayList<>(), out);
        }
        return List.copyOf(out);
    }

    private static void visit(String code, Map<String, Formula> formulas, Map<String, Integer> state,
            List<String> path, List<String> out) {
        Integer s = state.get(code);
        if (s != null && s == 2) {
            return;
        }
        path.add(code);
        if (s != null) {
            List<String> cycle = path.subList(path.indexOf(code), path.size());
            throw new FormulaException(Code.CYCLE, "항목 식이 서로를 참조합니다: " + String.join(" → ", cycle));
        }
        state.put(code, 1);
        for (String ref : formulas.get(code).itemRefs()) {
            visit(ref, formulas, state, path, out);
        }
        state.put(code, 2);
        path.remove(path.size() - 1);
        out.add(code);
    }
}
