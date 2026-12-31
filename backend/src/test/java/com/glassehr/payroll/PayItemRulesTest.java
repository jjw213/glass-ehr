package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayItemRules.*;
import com.glassehr.payroll.PayCalcEngine.*;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PayItemRulesTest {
    private final LocalDate day = LocalDate.of(2096, 2, 29);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PayItemStore items = mock(PayItemStore.class);
    private final PayEmpInfoStore employees = mock(PayEmpInfoStore.class);
    private final TargetEvaluator targets = mock(TargetEvaluator.class);
    private final PayItemRules service = new PayItemRules(jdbc, items, employees, targets);
    private final AuthUser user = mock(AuthUser.class);
    private final TargetRule target = new TargetRule(1, List.of(), List.of(), List.of());

    private Match match(Kind kind, long emp) {
        boolean personal = kind == Kind.OMIT || kind == Kind.AMOUNT;
        Rule rule = new Rule(kind, personal ? null : target, personal ? emp : null,
                kind == Kind.AMOUNT ? BigDecimal.valueOf(750) : null, day, day, "테스트");
        return new Match(new Entry(1, 2, rule, null, "TEST", null, null, null), Set.of(emp));
    }

    @Test
    void 포함_제외_예외_겹침과_법인별_우선순위() {
        var include = match(Kind.INCLUDE, 1);
        var exclude = match(Kind.EXCLUDE, 1);
        var amount = match(Kind.AMOUNT, 1);
        var omit = match(Kind.OMIT, 1);
        var rules = Map.of("A", List.of(include, exclude));
        assertThat(PayItemRules.decide(rules, 1, false, false).get("A").basis()).contains("제외 조건");
        assertThat(PayItemRules.decide(rules, 2, false, false).get("A").basis()).contains("미충족");
        assertThat(PayItemRules.decide(rules, 1, true, false)).isEmpty();
        var personal = Map.of("A", List.of(include, exclude, amount));
        assertThat(PayItemRules.decide(personal, 1, false, false).get("A").amount()).isEqualTo(750);
        assertThat(PayItemRules.decide(personal, 1, false, true).get("A").excluded()).isTrue();
        assertThat(PayItemRules.decide(Map.of("A", List.of(omit, amount)), 1, false, false)
                .get("A").basis()).contains("사원 예외");
        assertThat(PayItemRules.decide(Map.of("A", List.of(omit)), 2, false, false)).isEmpty();
    }

    @Test
    void 고정_지급과_공제_덮어쓰기_제외_참조는_영과_경고() {
        var decisions = Map.of("A", new Decision(null, "사원 예외로 제외"), "B", new Decision(750L, "지정"));
        var in = new EmpInput(1, null, null, Map.of("A", 500L, "B", 100L), Map.of(), Proration.full(29), null);
        var a = new Item("A", "수당", CalcMethod.FIXED, null, null, false, "TAXABLE", null, false);
        var b = new Item("B", "지정", CalcMethod.FIXED, null, null, false, "TAXABLE", null, false);
        var c = new Item("C", "계산", CalcMethod.FORMULA, "ITEM_A + ITEM_B", null, false, "TAXABLE", null, false);
        var result = PayCalcEngine.calculate(List.of(c, a, b), in, null, Map.of(), false, Map.of(), decisions);
        assertThat(result.gross()).isEqualTo(1500);
        assertThat(result.warnings()).extracting(Warning::code).containsExactlyInAnyOrder("ITEM_EXCLUDED", "EXCLUDED_REFERENCE");
        var d = new PayItemStore.Row(3, "D", "식", "DEDUCT", "TAXABLE", null, false, false, false, true,
                day, day, "FORMULA", "ITEM_A + 25", null, false);
        List<Warning> warnings = new ArrayList<>();
        var rows = PayCalcService.deductions(1, List.of(d, row("B", false), row("A", false)), Map.of(),
                in.fixedAmounts(), Map.of(), warnings, decisions);
        assertThat(rows).extracting(PayCalcStore.DeductRow::amount).containsExactly(25L, 750L);
        assertThat(warnings).extracting(Warning::code).containsExactly("EXCLUDED_REFERENCE", "ITEM_EXCLUDED");
    }

    private PayItemStore.Row row(String code, boolean ordinary) {
        return new PayItemStore.Row(2, code, "항목", ordinary ? "PAY" : "DEDUCT", "TAXABLE", null,
                false, ordinary, false, true, day, day);
    }

    private void setup(PayItemStore.Row row) {
        when(user.enterCd()).thenReturn("AA");
        when(items.find("AA", 2)).thenReturn(Optional.of(row));
        when(items.lockCode("AA", row.itemCode())).thenReturn(List.of(row));
    }

    @Test
    void 법정공제_최저임금_항목_예외_거부() {
        for (var row : List.of(row("SYS.INCOME_TAX", false), row("SYS.NPS", false), row("BASE", true))) {
            setup(row);
            assertThatThrownBy(() -> service.add(user, 2, match(Kind.OMIT, 1).entry().rule()))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("법정");
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void 최저임금_항목은_그룹_조건만_허용하고_명단으로_예외_우회_불가() {
        setup(row("BASE", true));
        service.add(user, 2, match(Kind.INCLUDE, 1).entry().rule());
        var individual = new TargetRule(1, List.of(), List.of(), List.of(1L));
        assertThatThrownBy(() -> service.add(user, 2, new Rule(Kind.INCLUDE, individual, null, null, day, day, "예시")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("사원 예외");
    }

    @Test
    void 다른_법인의_항목과_사원은_조회_등록_취소_불가() {
        when(user.enterCd()).thenReturn("AA");
        var omit = match(Kind.OMIT, 1).entry().rule();
        assertThatThrownBy(() -> service.history(user, 2)).hasMessageContaining("급여항목");
        assertThatThrownBy(() -> service.add(user, 2, omit)).hasMessageContaining("급여항목");
        setup(row("A", false));
        assertThatThrownBy(() -> service.add(user, 2, omit)).hasMessageContaining("사원");
        verify(employees).employee("AA", 1);
        assertThatThrownBy(() -> service.revoke(user, 2, 9)).hasMessageContaining("찾을 수 없어요");
        verify(jdbc).update(contains("enter_cd=? AND pay_item_id=? AND rule_id=?"), isNull(), eq("AA"), eq(2L), eq(9L));
    }

    @Test
    void 윤년_월말_당일_허용_범위밖과_사유누락_거부() {
        setup(row("A", false));
        service.add(user, 2, match(Kind.INCLUDE, 1).entry().rule());
        verify(targets).toJson("AA", target);
        for (Rule bad : List.of(new Rule(Kind.INCLUDE, target, null, null, day.minusDays(1), day, "전"),
                new Rule(Kind.INCLUDE, target, null, null, day, day.plusDays(1), "후"),
                new Rule(Kind.OMIT, null, 1L, null, day, null, "누락"),
                new Rule(Kind.OMIT, null, 1L, null, day, day, " "))) {
            assertThatThrownBy(() -> service.add(user, 2, bad)).isInstanceOf(PayrollInputException.class);
        }
    }
}
