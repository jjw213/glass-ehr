package com.glassehr.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.formula.FormulaException.Code;
import com.glassehr.formula.FormulaVariable.Unit;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FormulaTest {

    private static final FormulaVariables NONE = FormulaVariables.sample(Map.of());

    private static String calc(String source) {
        return calc(source, NONE);
    }

    private static String calc(String source, FormulaVariables vars) {
        return Formula.compile(source, Unit.ITEM).evaluate(vars).value().toPlainString();
    }

    private static FormulaVariables vars(Object... pairs) {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], new BigDecimal(pairs[i + 1].toString()));
        }
        return FormulaVariables.sample(m);
    }

    private static Code errorOf(String source) {
        try {
            Formula.compile(source, Unit.ITEM);
        } catch (FormulaException e) {
            return e.code();
        }
        throw new AssertionError("오류가 나야 합니다: " + source);
    }

    // ---- 문법·우선순위 ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "1 + 2 * 3            | 7",
        "(1 + 2) * 3          | 9",
        "10 - 4 - 3           | 3",
        "100 / 10 / 2         | 5",
        "2 * 3 + 4 * 5        | 26",
        "-2 * 3               | -6",
        "-(2 + 3) * 2         | -10",
        "- -5                 | 5",
        "10 - -5              | 15",
        "1.5 * 2              | 3",
        "1 / 3                | 0.3333333333",
        "2 / 3                | 0.6666666667",
        "max(1, 5, 3)         | 5",
        "min(4, -2, 3)        | -2",
        "if(3 > 2, 10, 20)    | 10",
        "if(3 <= 2, 10, 20)   | 20",
        "if(2 = 2, 1, 0)      | 1",
        "if(2 <> 2, 1, 0)     | 0",
        "if(1 >= 1 and 2 < 1, 1, 0)          | 0",
        "if(1 > 2 or 2 > 1, 1, 0)            | 1",
        "if(1 > 2 and 1 > 2 or 1 = 1, 1, 0)  | 1",
        "if(1 = 1 or 1 > 2 and 1 > 2, 1, 0)  | 1",
        "round(10 / 4, 0) + 0.5              | 3.5",
    })
    void 문법과_우선순위(String source, String expected) {
        assertThat(calc(source)).isEqualTo(expected);
    }

    @Test
    void 공백과_줄바꿈을_허용한다() {
        assertThat(calc("max(\n  1,\n\t2\n)")).isEqualTo("2");
    }

    // ---- 반올림 경계 ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "round(2.5, 0)      | 3",
        "round(2.4999, 0)   | 2",
        "round(-2.5, 0)     | -3",
        "round(1234.5, 0)   | 1235",
        "round(1234, -1)    | 1230",
        "round(1235, -1)    | 1240",
        "round(1249.99, -2) | 1200",
        "round(1250, -2)    | 1300",
        "round(0.125, 2)    | 0.13",
        "floor(1239.9, -1)  | 1230",
        "floor(-1.1, 0)     | -2",
        "floor(9.99, 0)     | 9",
        "ceil(1230.0001, -1) | 1240",
        "ceil(1230, -1)     | 1230",
        "ceil(-1.9, 0)      | -1",
        "round(10 / 3, 0)   | 3",
        "round(20 / 3, 0)   | 7",
        "round(1 / 3 * 3, 0) | 1",
    })
    void 반올림_경계(String source, String expected) {
        assertThat(calc(source)).isEqualTo(expected);
    }

    @Test
    void 나눗셈_중간값은_소수_10자리_HALF_EVEN() {
        // 1/3 = 0.3333333333(10자리), 다시 3배 하면 0.9999999999 — 반올림 함수로 사람이 정한다.
        assertThat(calc("1 / 3 * 3")).isEqualTo("0.9999999999");
        // 0.00000000005 → 10자리에서 짝수 쪽(0)
        assertThat(calc("1 / 20000000000")).isEqualTo("0");
        assertThat(calc("3 / 20000000000")).isEqualTo("0.0000000002");
    }

    @Test
    void 원_단위_식은_소수가_나올_수_있으면_끝에_반올림이_필요하다() {
        assertThatThrownBy(() -> Formula.compile("ORDINARY_HOURLY_WAGE * 1.5", Unit.WON))
                .isInstanceOfSatisfying(FormulaException.class, e -> assertThat(e.code()).isEqualTo(Code.ROUNDING_REQUIRED));
        assertThatThrownBy(() -> Formula.compile("INPUT_BONUS / 12", Unit.WON))
                .isInstanceOfSatisfying(FormulaException.class, e -> assertThat(e.code()).isEqualTo(Code.ROUNDING_REQUIRED));
        assertThatThrownBy(() -> Formula.compile("round(INPUT_BONUS / 12, 1)", Unit.WON))
                .isInstanceOfSatisfying(FormulaException.class, e -> assertThat(e.code()).isEqualTo(Code.ROUNDING_REQUIRED));

        Formula ok = Formula.compile("floor(ORDINARY_HOURLY_WAGE * 1.5 * OVERTIME_MIN / 60, -1)", Unit.WON);
        FormulaResult r = ok.evaluate(vars("ORDINARY_HOURLY_WAGE", 10031, "OVERTIME_MIN", 95));
        // 10031 × 1.5 × 95 / 60 = 23823.625 → 10원 미만 절사
        assertThat(r.value()).isEqualByComparingTo("23820");
        assertThat(Formula.compile("ITEM_BASE * 2 + 10000", Unit.WON).evaluate(vars("ITEM_BASE", 5)).value())
                .isEqualByComparingTo("10010");
    }

    @Test
    void 원_단위_결과에_소수가_남으면_계산을_실패시킨다() {
        // 변수 값 자체가 소수인 경우는 저장 때 알 수 없어 계산 때 막는다.
        Formula f = Formula.compile("INPUT_X * 2", Unit.WON);
        assertThatThrownBy(() -> f.evaluate(vars("INPUT_X", "1.25")))
                .isInstanceOfSatisfying(FormulaException.class, e -> assertThat(e.code()).isEqualTo(Code.NOT_WHOLE_NUMBER));
    }

    // ---- 변수·계산 근거 ----

    @Test
    void 계산_근거에_쓴_변수와_단계별_값을_남긴다() {
        Formula f = Formula.compile("if(WORK_DAYS >= 15, round(ITEM_BASE * 0.1, -1), 0)", Unit.WON);
        FormulaResult r = f.evaluate(vars("WORK_DAYS", 20, "ITEM_BASE", 123456));

        assertThat(r.value()).isEqualByComparingTo("12350");
        assertThat(r.variables()).containsExactly(
                Map.entry("WORK_DAYS", new BigDecimal("20")), Map.entry("ITEM_BASE", new BigDecimal("123456")));
        assertThat(r.steps()).extracting(FormulaResult.Step::expression, FormulaResult.Step::value).containsExactly(
                org.assertj.core.groups.Tuple.tuple("WORK_DAYS >= 15", "참"),
                org.assertj.core.groups.Tuple.tuple("ITEM_BASE * 0.1", "12345.6"),
                org.assertj.core.groups.Tuple.tuple("round(ITEM_BASE * 0.1, -1)", "12350"),
                org.assertj.core.groups.Tuple.tuple("if(WORK_DAYS >= 15, round(ITEM_BASE * 0.1, -1), 0)", "12350"));
        assertThat(f.variables()).containsExactly("WORK_DAYS", "ITEM_BASE");
        assertThat(f.itemRefs()).containsExactly("BASE");
    }

    @Test
    void 계산_근거의_부분식에_괄호를_포함한_원문_범위를_남긴다() {
        FormulaResult binary = Formula.compile("(1 + 2) * 3", Unit.ITEM).evaluate(NONE);
        assertThat(binary.steps()).extracting(FormulaResult.Step::expression).containsExactly(
                "(1 + 2)", "(1 + 2) * 3");

        FormulaResult negate = Formula.compile("-(1 + 2)", Unit.ITEM).evaluate(NONE);
        assertThat(negate.steps()).extracting(FormulaResult.Step::expression).containsExactly(
                "(1 + 2)", "-(1 + 2)");
    }

    @Test
    void 변수_값을_못_구하면_0으로_대신하지_않고_실패한다() {
        Formula f = Formula.compile("WORKED_MIN / 60", Unit.ITEM);
        assertThatThrownBy(() -> f.evaluate(NONE))
                .isInstanceOfSatisfying(FormulaException.class,
                        e -> assertThat(e.code()).isEqualTo(Code.VARIABLE_UNAVAILABLE));
    }

    @Test
    void 출처별_공급자에게서_값을_받는다() {
        FormulaVariableProvider attendance = new FormulaVariableProvider() {
            @Override
            public FormulaVariable.Source source() {
                return FormulaVariable.Source.ATTENDANCE_SUMMARY;
            }

            @Override
            public Optional<BigDecimal> value(String name) {
                return name.equals("NIGHT_MIN") ? Optional.of(new BigDecimal("90")) : Optional.empty();
            }
        };
        FormulaVariables values = FormulaVariables.of(List.of(attendance));

        assertThat(Formula.compile("NIGHT_MIN / 60", Unit.ITEM).evaluate(values).value()).isEqualByComparingTo("1.5");
        // 근속 공급자가 없으면 실패
        assertThatThrownBy(() -> Formula.compile("TENURE_YEARS", Unit.ITEM).evaluate(values))
                .isInstanceOfSatisfying(FormulaException.class,
                        e -> assertThat(e.code()).isEqualTo(Code.VARIABLE_UNAVAILABLE));
        assertThatThrownBy(() -> FormulaVariables.of(List.of(attendance, attendance)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 변수_등록부의_단위와_출처() {
        assertThat(FormulaVariable.lookup("OVERTIME_MIN")).get()
                .extracting(FormulaVariable.Definition::unit).isEqualTo(Unit.MINUTE);
        assertThat(FormulaVariable.lookup("INPUT_CERT_PAY")).get()
                .extracting(FormulaVariable.Definition::source).isEqualTo(FormulaVariable.Source.PAYROLL_INPUT);
        assertThat(FormulaVariable.lookup("ITEM_BASE")).get()
                .extracting(FormulaVariable.Definition::unit).isEqualTo(Unit.WON);
        assertThat(FormulaVariable.lookup("ITEM_")).isEmpty();
        assertThat(FormulaVariable.lookup("MINIMUM_WAGE")).isEmpty();
        assertThatThrownBy(() -> FormulaVariables.sample(Map.of("MINIMUM_WAGE", BigDecimal.ONE)))
                .isInstanceOf(FormulaException.class);
    }

    // ---- 0 나누기 ----

    @Test
    void 상수_0으로_나누면_저장을_거부한다() {
        assertThat(errorOf("WORKED_MIN / 0")).isEqualTo(Code.CONSTANT_DIVISION_BY_ZERO);
        assertThat(errorOf("WORKED_MIN / (2 - 2)")).isEqualTo(Code.CONSTANT_DIVISION_BY_ZERO);
        assertThat(errorOf("WORKED_MIN / round(0.4, 0)")).isEqualTo(Code.CONSTANT_DIVISION_BY_ZERO);
        assertThat(errorOf("1 / (1 / 0)")).isEqualTo(Code.CONSTANT_DIVISION_BY_ZERO);
    }

    @Test
    void 실행_중_0으로_나누면_실패하고_if로_피할_수_있다() {
        Formula f = Formula.compile("WORKED_MIN / WORK_DAYS", Unit.ITEM);
        assertThatThrownBy(() -> f.evaluate(vars("WORKED_MIN", 100, "WORK_DAYS", 0)))
                .isInstanceOfSatisfying(FormulaException.class,
                        e -> assertThat(e.code()).isEqualTo(Code.DIVISION_BY_ZERO));

        Formula guarded = Formula.compile("if(WORK_DAYS = 0, 0, WORKED_MIN / WORK_DAYS)", Unit.ITEM);
        assertThat(guarded.evaluate(vars("WORKED_MIN", 100, "WORK_DAYS", 0)).value()).isEqualByComparingTo("0");
        assertThat(guarded.evaluate(vars("WORKED_MIN", 100, "WORK_DAYS", 4)).value()).isEqualByComparingTo("25");
    }

    // ---- 문법 오류와 위치 ----

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "1 +                  | SYNTAX",
        "(1 + 2               | SYNTAX",
        "1 + 2)               | SYNTAX",
        "1 2                  | SYNTAX",
        "1 > 2                | SYNTAX",
        "if(1, 2, 3)          | SYNTAX",
        "if(1 > 0, 2)         | SYNTAX",
        "1 and 2              | SYNTAX",
        "1.                   | SYNTAX",
        ".5                   | SYNTAX",
        "10%                  | SYNTAX",
        "10 # 2               | SYNTAX",
        "WORK_DAYS; 1         | SYNTAX",
        "                     | SYNTAX",
        "foo(1)               | UNKNOWN_FUNCTION",
        "ROUND(1, 0)          | UNKNOWN_FUNCTION",
        "MINIMUM_WAGE * 2     | UNKNOWN_VARIABLE",
        "worked_min           | UNKNOWN_VARIABLE",
        "min(1)               | ARGUMENT",
        "round(1)             | SYNTAX",
        "round(1, 0.5)        | ARGUMENT",
        "round(1, WORK_DAYS)  | ARGUMENT",
        "round(1, 11)         | ARGUMENT",
    })
    void 문법_오류(String source, Code expected) {
        assertThat(errorOf(source == null ? "" : source)).isEqualTo(expected);
    }

    @Test
    void 오류_위치를_줄과_칸으로_돌려준다() {
        assertThatThrownBy(() -> Formula.compile("1 +\n  2 * FOO", Unit.ITEM))
                .isInstanceOfSatisfying(FormulaException.class, e -> {
                    assertThat(e.code()).isEqualTo(Code.UNKNOWN_VARIABLE);
                    assertThat(e.line()).isEqualTo(2);
                    assertThat(e.column()).isEqualTo(7);
                });
    }

    // ---- 악의적 입력 ----

    @Test
    void 긴_식을_거부한다() {
        String longFormula = "1" + " + 1".repeat(300);
        assertThat(longFormula.length()).isGreaterThan(FormulaParser.MAX_LENGTH);
        assertThat(errorOf(longFormula)).isEqualTo(Code.TOO_LONG);
        assertThat(errorOf("1".repeat(21))).isEqualTo(Code.TOO_LONG);
        assertThat(errorOf("1." + "1".repeat(11))).isEqualTo(Code.TOO_LONG);
        assertThat(errorOf("INPUT_" + "A".repeat(60))).isEqualTo(Code.TOO_LONG);
        assertThat(errorOf("max(" + "1,".repeat(60) + "1)")).isEqualTo(Code.ARGUMENT);
    }

    @Test
    void 깊은_괄호와_중첩을_거부한다() {
        int over = FormulaParser.MAX_DEPTH + 1;
        assertThat(errorOf("(".repeat(over) + "1" + ")".repeat(over))).isEqualTo(Code.TOO_DEEP);
        assertThat(errorOf("-".repeat(over) + "1")).isEqualTo(Code.TOO_DEEP);
        assertThat(errorOf("max(".repeat(over) + "1" + ", 1)".repeat(over))).isEqualTo(Code.TOO_DEEP);
        // 길이 상한 안에서 아주 깊은 괄호도 스택 넘침 없이 거부
        assertThat(errorOf("(".repeat(499) + "1" + ")".repeat(499))).isEqualTo(Code.TOO_DEEP);

        int ok = FormulaParser.MAX_DEPTH;
        assertThat(calc("(".repeat(ok) + "1" + ")".repeat(ok))).isEqualTo("1");
    }

    @Test
    void 큰_수도_double_없이_정확히_계산한다() {
        assertThat(calc("12345678901234567890 * 3")).isEqualTo("37037036703703703670");
        assertThat(calc("0.1 + 0.2")).isEqualTo("0.3");
    }
}
