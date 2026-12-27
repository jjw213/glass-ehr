package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 상여 지급 규칙(V150) 저장·지급월 문자열·적용 규칙 조회. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class BonusRuleOracleTest {

    @Autowired
    private BonusRuleStore store;

    @Test
    void 저장_조회_적용_규칙_수정_삭제() {
        long id = store.insert("C001", new BonusRuleStore.Row(0L, "IT_BONUS", "IT 정기상여", new BigDecimal("33.3333"),
                List.of(1, 7), LocalDate.of(2026, 1, 1), null, true, "메모"), "it-pay");
        var saved = store.find("C001", id).orElseThrow();
        assertThat(saved.payMonths()).containsExactly(1, 7);
        assertThat(saved.ratePct()).isEqualByComparingTo("33.3333");
        assertThat(store.effective("C001", YearMonth.of(2026, 7))).containsKey("IT_BONUS");
        assertThat(store.effective("C001", YearMonth.of(2026, 8))).doesNotContainKey("IT_BONUS");
        assertThat(store.forItem("C001", "IT_BONUS")).hasSize(1);

        store.update("C001", new BonusRuleStore.Row(id, "IT_BONUS", "IT 정기상여", BigDecimal.TEN, List.of(12),
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), false, null), "it-pay");
        var changed = store.find("C001", id).orElseThrow();
        assertThat(changed.payMonths()).containsExactly(12);
        assertThat(changed.use()).isFalse();
        assertThat(store.effective("C001", YearMonth.of(2026, 12))).doesNotContainKey("IT_BONUS");
        assertThat(store.delete("C001", id)).isEqualTo(1);
    }
}
