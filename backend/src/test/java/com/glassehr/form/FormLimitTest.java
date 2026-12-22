package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.form.FormLimit.Period;
import com.glassehr.form.FormLimit.Rule;
import com.glassehr.form.FormLimit.Usage;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.InvalidException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 양식 한도 순수 로직(#294): 기간 경계, 횟수·금액 경계, 기준 칸별 집계, 설정 검증. */
class FormLimitTest {

    static LocalDateTime at(int y, int m, int d) {
        return LocalDate.of(y, m, d).atStartOfDay();
    }

    @Test
    void 기간은_신청일이_속한_연_반기_월이고_재직중_전체는_제한이_없다() {
        assertThat(FormLimit.range(Period.YEAR, LocalDate.of(2026, 12, 31)))
                .containsExactly(at(2026, 1, 1), at(2027, 1, 1));
        assertThat(FormLimit.range(Period.YEAR, LocalDate.of(2027, 1, 1)))
                .containsExactly(at(2027, 1, 1), at(2028, 1, 1));
        assertThat(FormLimit.range(Period.HALF, LocalDate.of(2026, 6, 30)))
                .containsExactly(at(2026, 1, 1), at(2026, 7, 1));
        assertThat(FormLimit.range(Period.HALF, LocalDate.of(2026, 7, 1)))
                .containsExactly(at(2026, 7, 1), at(2027, 1, 1));
        assertThat(FormLimit.range(Period.MONTH, LocalDate.of(2028, 2, 29)))
                .containsExactly(at(2028, 2, 1), at(2028, 3, 1));
        assertThat(FormLimit.range(Period.TENURE, LocalDate.of(2026, 5, 5))).isNull();
    }

    @Test
    void 횟수_한도는_꽉_찬_다음_신청부터_거부한다() {
        Rule r = new Rule(Period.YEAR, 2, null, null, null);
        assertThat(FormLimit.exceeded(r, FormLimit.usage(r, null, 1, 0), 0)).isNull();
        assertThat(FormLimit.exceeded(r, FormLimit.usage(r, null, 2, 0), 0)).contains("2회까지");
        assertThat(FormLimit.usage(r, null, 1, 0).remainingCount()).isEqualTo(1);
        assertThat(FormLimit.usage(r, null, 3, 0).remainingCount()).isZero();
    }

    @Test
    void 금액_한도는_합계가_한도와_같으면_통과하고_1원이라도_넘으면_거부한다() {
        Rule r = new Rule(Period.YEAR, null, 1_000_000L, "amount", null);
        Usage used = FormLimit.usages(r, List.of(Map.of("amount", 600_000L))).get(0);
        assertThat(used.remainingAmount()).isEqualTo(400_000L);
        assertThat(FormLimit.exceeded(r, used, 400_000L)).isNull();
        assertThat(FormLimit.exceeded(r, used, 400_001L)).contains("남은 금액 400000원");
    }

    @Test
    void 기준_칸이_있으면_칸_값마다_따로_센다() {
        Rule r = new Rule(Period.YEAR, 2, null, null, "child");
        List<Usage> u = FormLimit.usages(r, List.of(Map.of("child", "첫째"), Map.of("child", "첫째"),
                Map.of("child", "둘째")));
        assertThat(u).extracting(Usage::perValue, Usage::count, Usage::remainingCount)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("첫째", 2, 0),
                        org.assertj.core.groups.Tuple.tuple("둘째", 1, 1));
        assertThat(FormLimit.exceeded(r, u.get(0), 0)).contains("'첫째' 기준");
        // 사원별 한도는 쓴 적이 없어도 한 줄(남은 횟수 전부)을 돌려준다.
        Rule perEmp = new Rule(Period.MONTH, 1, null, null, null);
        assertThat(FormLimit.usages(perEmp, List.of())).singleElement()
                .satisfies(x -> assertThat(x.remainingCount()).isEqualTo(1));
    }

    @Test
    void 한도_설정을_검증한다() {
        assertThatThrownBy(() -> FormLimit.validate(new Rule(Period.YEAR, null, null, null, null)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("하나 이상");
        assertThatThrownBy(() -> FormLimit.validate(new Rule(null, 1, null, null, null)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("기간");
        assertThatThrownBy(() -> FormLimit.validate(new Rule(Period.YEAR, 0, null, null, null)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("1회 이상");
        assertThatThrownBy(() -> FormLimit.validate(new Rule(Period.YEAR, null, 100L, null, null)))
                .isInstanceOf(InvalidException.class).hasMessageContaining("금액 칸");
        FormLimit.validate(new Rule(Period.TENURE, 1, 100L, "amount", "child"));

        List<Field> fields = List.of(
                new Field("child", "자녀", FieldType.TEXT, true, null, null, null, null, null, null, null),
                new Field("memo", "비고", FieldType.TEXTAREA, false, null, null, null, null, null, null, null),
                new Field("amount", "금액", FieldType.MONEY, true, null, null, null, null, null, null, null));
        FormLimit.checkFields(new Rule(Period.YEAR, 1, 100L, "amount", "child"), fields);
        assertThatThrownBy(() -> FormLimit.checkFields(new Rule(Period.YEAR, null, 1L, "memo", null), fields))
                .isInstanceOf(InvalidException.class).hasMessageContaining("금액 칸이 아니에요");
        assertThatThrownBy(() -> FormLimit.checkFields(new Rule(Period.YEAR, 1, null, null, "memo"), fields))
                .isInstanceOf(InvalidException.class).hasMessageContaining("기준 칸");
    }

    @Test
    void 저장_형식을_오간다() {
        Rule r = new Rule(Period.HALF, 2, 500_000L, "amount", "child");
        assertThat(FormLimit.fromJson(FormLimit.toJson(r))).isEqualTo(r);
        assertThat(FormLimit.fromJson(null)).isNull();
    }
}
