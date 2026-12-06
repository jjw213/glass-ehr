package com.glassehr.formula;

import com.glassehr.formula.FormulaException.Code;
import com.glassehr.formula.FormulaNode.Binary;
import com.glassehr.formula.FormulaNode.Call;
import com.glassehr.formula.FormulaNode.Compare;
import com.glassehr.formula.FormulaNode.Cond;
import com.glassehr.formula.FormulaNode.Literal;
import com.glassehr.formula.FormulaNode.Logic;
import com.glassehr.formula.FormulaNode.Negate;
import com.glassehr.formula.FormulaNode.Num;
import com.glassehr.formula.FormulaNode.Variable;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 검증을 통과한 계산식(설계 docs/common-parts-design.md 2장).
 * {@link #compile} 이 문법·변수·상수 0 나누기·길이·깊이·원 단위 처리를 검사하고, {@link #evaluate} 가 값과 계산 근거를 낸다.
 */
public final class Formula {

    private final String source;
    private final Num root;
    private final FormulaVariable.Unit resultUnit;
    private final Set<String> variables;

    private Formula(String source, Num root, FormulaVariable.Unit resultUnit, Set<String> variables) {
        this.source = source;
        this.root = root;
        this.resultUnit = resultUnit;
        this.variables = variables;
    }

    /**
     * 저장 전 검증. 실패하면 {@link FormulaException}(파싱 오류는 줄·칸 포함).
     *
     * @param resultUnit 결과 단위. WON 이면 소수가 나올 수 있는 식은 끝에 round·floor·ceil(자리 0 이하)이 있어야 한다(설계 2.3).
     */
    public static Formula compile(String source, FormulaVariable.Unit resultUnit) {
        Num root = FormulaParser.parse(source);
        Set<String> vars = new LinkedHashSet<>();
        walk(source, root, vars);
        if (resultUnit == FormulaVariable.Unit.WON && mayBeFractional(root)) {
            throw new FormulaException(Code.ROUNDING_REQUIRED, "원 단위 처리를 식에 적어 주세요 (예: round(식, 0))");
        }
        return new Formula(source, root, resultUnit, Collections.unmodifiableSet(vars));
    }

    /**
     * 계산. 변수 값을 못 구하거나 실행 중 0으로 나누면 {@link FormulaException} — 호출한 쪽이 그 사원의 그 항목을 실패로 남긴다.
     */
    public FormulaResult evaluate(FormulaVariables values) {
        FormulaResult result = FormulaEvaluator.evaluate(source, root, values);
        if (resultUnit == FormulaVariable.Unit.WON && result.value().scale() > 0) {
            throw new FormulaException(Code.NOT_WHOLE_NUMBER,
                    "결과 " + result.value().toPlainString() + "에 소수가 있습니다. 원 단위 처리를 식에 적어 주세요");
        }
        return result;
    }

    public String source() {
        return source;
    }

    public FormulaVariable.Unit resultUnit() {
        return resultUnit;
    }

    /** 식이 참조하는 변수 이름(나온 순서). */
    public Set<String> variables() {
        return variables;
    }

    /** 식이 참조하는 다른 항목 코드({@code ITEM_<코드>} 의 코드). 항목 계산 순서·순환 검사에 쓴다. */
    public Set<String> itemRefs() {
        Set<String> refs = new LinkedHashSet<>();
        for (String v : variables) {
            if (v.startsWith(FormulaVariable.ITEM_PREFIX)) {
                refs.add(v.substring(FormulaVariable.ITEM_PREFIX.length()));
            }
        }
        return refs;
    }

    /** 변수를 모으고, 변수 없는 나누는 수가 0이면 거부한다(설계 2.4 — 상수 0 나누기는 저장 거부). */
    private static boolean walk(String source, FormulaNode node, Set<String> vars) {
        return switch (node) {
            case Literal l -> true;
            case Variable v -> {
                vars.add(v.name());
                yield false;
            }
            case Negate n -> walk(source, n.operand(), vars);
            case Binary b -> {
                boolean left = walk(source, b.left(), vars);
                boolean right = walk(source, b.right(), vars);
                if (b.op() == '/' && right && FormulaEvaluator.constant(source, b.right()).signum() == 0) {
                    throw FormulaException.at(Code.CONSTANT_DIVISION_BY_ZERO,
                            "0으로 나누는 식은 저장할 수 없습니다", source, b.right().start());
                }
                yield left && right;
            }
            case Call c -> {
                boolean constant = c.condition() == null || walk(source, c.condition(), vars);
                for (Num arg : c.args()) {
                    constant &= walk(source, arg, vars);
                }
                yield constant;
            }
            case Compare cmp -> walk(source, cmp.left(), vars) & walk(source, cmp.right(), vars);
            case Logic logic -> {
                boolean constant = true;
                for (Cond operand : logic.operands()) {
                    constant &= walk(source, operand, vars);
                }
                yield constant;
            }
        };
    }

    /** 소수 결과가 나올 수 있는 식인지(나눗셈, 소수 상수, 양수 자리 반올림). 원 단위 변수는 정수로 본다. */
    private static boolean mayBeFractional(Num node) {
        return switch (node) {
            case Literal l -> l.value().stripTrailingZeros().scale() > 0;
            case Variable v -> false;
            case Negate n -> mayBeFractional(n.operand());
            case Binary b -> b.op() == '/' || mayBeFractional(b.left()) || mayBeFractional(b.right());
            case Call c -> switch (c.function()) {
                case ROUND, FLOOR, CEIL -> c.digits() > 0;
                default -> c.args().stream().anyMatch(Formula::mayBeFractional);
            };
        };
    }

    @Override
    public String toString() {
        return source;
    }
}
