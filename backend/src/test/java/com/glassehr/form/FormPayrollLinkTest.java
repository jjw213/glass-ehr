package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.form.FormPayrollLink.AmountSource;
import com.glassehr.form.FormPayrollLink.Direction;
import com.glassehr.form.FormPayrollLink.MonthRule;
import com.glassehr.form.FormPayrollLink.Rule;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.InvalidException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 신청서 양식 급여 연계 설정 검증과 승인 시 항목·금액·반영 월 계산(#298). */
class FormPayrollLinkTest {

    static Field f(String key, FieldType type, boolean required) {
        return new Field(key, key, type, required, null, null, null, null, null, null, null);
    }

    static final List<Field> FIELDS = List.of(f("target", FieldType.SELECT, true), f("amount", FieldType.MONEY, true),
            f("count", FieldType.NUMBER, false), f("payDate", FieldType.DATE, true),
            f("taxFree", FieldType.APPROVER_CHECK, true));

    static Rule mapped(Map<String, String> map) {
        return new Rule(Direction.PAY, null, "target", map, AmountSource.FIELD, "amount", null, null,
                MonthRule.APPROVAL_MONTH, null);
    }

    @Test
    void 칸_값별로_다른_급여항목을_고른다() {
        Rule r = mapped(Map.of("SELF", "SCHOOL_AID_SELF", "CHILD", "SCHOOL_AID_CHILD"));
        FormPayrollLink.validate(r, FIELDS);
        assertThat(FormPayrollLink.item(r, Map.of("target", "SELF"))).isEqualTo("SCHOOL_AID_SELF");
        assertThat(FormPayrollLink.item(r, Map.of("target", "CHILD"))).isEqualTo("SCHOOL_AID_CHILD");
        assertThat(FormPayrollLink.itemCodes(r)).containsExactlyInAnyOrder("SCHOOL_AID_SELF", "SCHOOL_AID_CHILD");
        assertThatThrownBy(() -> FormPayrollLink.item(r, Map.of("target", "SPOUSE")))
                .isInstanceOf(InvalidException.class).hasMessageContaining("SPOUSE");
    }

    @Test
    void 금액은_칸_고정값_계산식에서_원_정수로_낸다() {
        Map<String, Object> values = Map.of("amount", 300000, "count", 3);
        assertThat(FormPayrollLink.amount(mapped(Map.of("SELF", "A")), FIELDS, values)).isEqualTo(300000);
        Rule fixed = new Rule(Direction.PAY, "GIFT", null, null, AmountSource.FIXED, null, 50000L, null,
                MonthRule.NEXT_MONTH, null);
        FormPayrollLink.validate(fixed, FIELDS);
        assertThat(FormPayrollLink.amount(fixed, FIELDS, values)).isEqualTo(50000);
        Rule formula = new Rule(Direction.DEDUCT, "CLUB_FEE", null, null, AmountSource.FORMULA, null, null,
                "FORM_COUNT * 10000", MonthRule.APPROVAL_MONTH, null);
        FormPayrollLink.validate(formula, FIELDS);
        assertThat(FormPayrollLink.amount(formula, FIELDS, values)).isEqualTo(30000);
        // 계산식은 이 양식의 숫자·금액 칸만 변수로 쓴다.
        Rule bad = new Rule(Direction.PAY, "GIFT", null, null, AmountSource.FORMULA, null, null, "BASE_PAY * 2",
                MonthRule.APPROVAL_MONTH, null);
        assertThatThrownBy(() -> FormPayrollLink.validate(bad, FIELDS)).isInstanceOf(InvalidException.class);
    }

    @Test
    void 반영_월은_승인월_다음_달_날짜_칸으로_정한다() {
        LocalDate approved = LocalDate.of(2026, 12, 31);
        Map<String, Object> values = Map.of("payDate", "2027-02-28");
        assertThat(FormPayrollLink.month(mapped(Map.of("SELF", "A")), values, approved))
                .isEqualTo(YearMonth.of(2026, 12));
        Rule next = new Rule(Direction.PAY, "GIFT", null, null, AmountSource.FIXED, null, 1L, null,
                MonthRule.NEXT_MONTH, null);
        assertThat(FormPayrollLink.month(next, values, approved)).isEqualTo(YearMonth.of(2027, 1));
        Rule byField = new Rule(Direction.PAY, "GIFT", null, null, AmountSource.FIXED, null, 1L, null,
                MonthRule.FIELD, "payDate");
        FormPayrollLink.validate(byField, FIELDS);
        assertThat(FormPayrollLink.month(byField, values, approved)).isEqualTo(YearMonth.of(2027, 2));
    }

    @Test
    void 잘못된_설정은_저장하지_않는다() {
        // 고정 항목과 매핑을 함께 쓰거나 둘 다 없음
        assertThatThrownBy(() -> FormPayrollLink.validate(new Rule(Direction.PAY, "A", "target", Map.of("X", "B"),
                AmountSource.FIXED, null, 1L, null, MonthRule.APPROVAL_MONTH, null), FIELDS))
                .isInstanceOf(InvalidException.class);
        // 금액 칸이 금액·숫자 칸이 아님
        assertThatThrownBy(() -> FormPayrollLink.validate(new Rule(Direction.PAY, "A", null, null,
                AmountSource.FIELD, "target", null, null, MonthRule.APPROVAL_MONTH, null), FIELDS))
                .isInstanceOf(InvalidException.class);
        // 반영 월 칸이 필수 날짜 칸이 아님
        assertThatThrownBy(() -> FormPayrollLink.validate(new Rule(Direction.PAY, "A", null, null,
                AmountSource.FIXED, null, 1L, null, MonthRule.FIELD, "amount"), FIELDS))
                .isInstanceOf(InvalidException.class);
        // 고정 금액 0원
        assertThatThrownBy(() -> FormPayrollLink.validate(new Rule(Direction.PAY, "A", null, null,
                AmountSource.FIXED, null, 0L, null, MonthRule.APPROVAL_MONTH, null), FIELDS))
                .isInstanceOf(InvalidException.class);
    }

    @Test
    void 설정은_JSON으로_저장하고_그대로_읽는다() {
        Rule r = mapped(Map.of("SELF", "SCHOOL_AID_SELF"));
        assertThat(FormPayrollLink.fromJson(FormPayrollLink.toJson(r))).isEqualTo(r);
        assertThat(FormPayrollLink.hasRequiredApproverCheck(FIELDS)).isTrue();
        assertThat(FormPayrollLink.hasRequiredApproverCheck(FIELDS.subList(0, 4))).isFalse();
    }
}
