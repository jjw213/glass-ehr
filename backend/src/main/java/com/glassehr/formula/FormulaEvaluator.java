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
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 구문 트리 평가기(설계 2.3·2.5). 변수 조회와 정해진 함수 외에는 아무 동작도 하지 않는다.
 * 내부 계산은 BigDecimal(34자리), 나눗셈 중간값은 소수 10자리(HALF_EVEN) 보존. double 을 쓰지 않는다.
 */
final class FormulaEvaluator {

    static final MathContext CONTEXT = MathContext.DECIMAL128;
    static final int DIVISION_SCALE = 10;

    private final String source;
    private final FormulaVariables variables;
    private final Map<String, BigDecimal> used = new LinkedHashMap<>();
    private final List<FormulaResult.Step> steps = new ArrayList<>();

    private FormulaEvaluator(String source, FormulaVariables variables) {
        this.source = source;
        this.variables = variables;
    }

    static FormulaResult evaluate(String source, Num root, FormulaVariables variables) {
        FormulaEvaluator e = new FormulaEvaluator(source, variables);
        BigDecimal value = normalize(e.num(root));
        return new FormulaResult(value, Collections.unmodifiableMap(e.used), List.copyOf(e.steps));
    }

    /** 변수 없는 부분식의 값(저장 시 상수 0 나누기 검사용). */
    static BigDecimal constant(String source, Num node) {
        return new FormulaEvaluator(source, FormulaVariables.of(List.of())).num(node);
    }

    static BigDecimal normalize(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private BigDecimal num(Num node) {
        BigDecimal value = switch (node) {
            case Literal l -> l.value();
            case Variable v -> {
                BigDecimal x = variables.get(v.name());
                used.put(v.name(), x);
                yield x;
            }
            case Negate n -> num(n.operand()).negate(CONTEXT);
            case Binary b -> binary(b);
            case Call c -> call(c);
        };
        if (!(node instanceof Literal) && !(node instanceof Variable)) {
            record(node, normalize(value).toPlainString());
        }
        return value;
    }

    private BigDecimal binary(Binary b) {
        BigDecimal left = num(b.left());
        BigDecimal right = num(b.right());
        return switch (b.op()) {
            case '+' -> left.add(right, CONTEXT);
            case '-' -> left.subtract(right, CONTEXT);
            case '*' -> left.multiply(right, CONTEXT);
            case '/' -> {
                if (right.signum() == 0) {
                    throw FormulaException.at(Code.DIVISION_BY_ZERO,
                            "0으로 나눌 수 없습니다: " + text(b.right()), source, b.right().start());
                }
                yield left.divide(right, DIVISION_SCALE, RoundingMode.HALF_EVEN);
            }
            default -> throw new IllegalStateException("연산자 " + b.op());
        };
    }

    private BigDecimal call(Call c) {
        return switch (c.function()) {
            // 고르지 않은 쪽은 계산하지 않는다 — if(X = 0, 0, Y / X) 로 0 나누기를 피할 수 있다(설계 2.4).
            case IF -> num(cond(c.condition()) ? c.args().get(0) : c.args().get(1));
            case MIN, MAX -> {
                BigDecimal best = null;
                for (Num arg : c.args()) {
                    BigDecimal v = num(arg);
                    if (best == null || (c.function() == FormulaNode.Function.MIN ? v.compareTo(best) < 0
                            : v.compareTo(best) > 0)) {
                        best = v;
                    }
                }
                yield best;
            }
            // 자리: 0 = 원 단위, 음수 = 그 단위 미만 처리(설계 2.1). round 는 사사오입, floor·ceil 은 수직선 아래·위 방향.
            case ROUND -> num(c.args().get(0)).setScale(c.digits(), RoundingMode.HALF_UP);
            case FLOOR -> num(c.args().get(0)).setScale(c.digits(), RoundingMode.FLOOR);
            case CEIL -> num(c.args().get(0)).setScale(c.digits(), RoundingMode.CEILING);
        };
    }

    private boolean cond(Cond node) {
        boolean result = switch (node) {
            case Compare cmp -> {
                int r = num(cmp.left()).compareTo(num(cmp.right()));
                yield switch (cmp.op()) {
                    case "=" -> r == 0;
                    case "<>" -> r != 0;
                    case "<" -> r < 0;
                    case "<=" -> r <= 0;
                    case ">" -> r > 0;
                    case ">=" -> r >= 0;
                    default -> throw new IllegalStateException("비교 " + cmp.op());
                };
            }
            case Logic logic -> {
                boolean acc = logic.and();
                for (Cond operand : logic.operands()) {
                    boolean v = cond(operand);
                    if (logic.and() && !v) {
                        acc = false;
                        break;
                    }
                    if (!logic.and() && v) {
                        acc = true;
                        break;
                    }
                }
                yield acc;
            }
        };
        record(node, result ? "참" : "거짓");
        return result;
    }

    private void record(FormulaNode node, String value) {
        steps.add(new FormulaResult.Step(text(node), value));
    }

    private String text(FormulaNode node) {
        return source.substring(node.start(), node.end());
    }
}
