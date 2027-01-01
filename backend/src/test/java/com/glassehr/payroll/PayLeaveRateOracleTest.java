package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayLeaveRateStore.Rule;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 휴직 지급률(V172, #571) 저장, 기간 조회(시작·종료일 포함), 법인 격리. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayLeaveRateOracleTest {

    @Autowired
    private PayLeaveRateStore store;

    @Test
    void 기간_조회와_법인_격리() {
        LocalDate from = LocalDate.of(2031, 3, 1);
        LocalDate to = LocalDate.of(2031, 3, 31);
        long id = store.insert("C001", new Rule(0, "IT_SICK", "IT_SICK", "IT_BASE", new BigDecimal("33.33"), from, to,
                "IT"), "it-pay");

        assertThat(store.find("C001", id)).get().satisfies(r -> {
            assertThat(r.ratePct()).isEqualByComparingTo("33.33");
            assertThat(r.effectiveTo()).isEqualTo(to);
        });
        assertThat(store.rulesOverlapping("C001", to, to.plusDays(5))).extracting(Rule::ruleId).contains(id);
        assertThat(store.rulesOverlapping("C001", from.minusDays(5), from)).extracting(Rule::ruleId).contains(id);
        assertThat(store.rulesOverlapping("C001", to.plusDays(1), to.plusDays(30))).extracting(Rule::ruleId)
                .doesNotContain(id);
        assertThat(store.forPair("C001", "IT_SICK", "IT_BASE")).extracting(Rule::ruleId).containsExactly(id);

        // 다른 법인에서는 보이지도 지워지지도 않는다
        assertThat(store.find("C002", id)).isEmpty();
        assertThat(store.list("C002")).noneMatch(r -> r.ruleId() == id);
        assertThat(store.rulesOverlapping("C002", from, to)).noneMatch(r -> r.ruleId() == id);
        assertThat(store.delete("C002", id)).isZero();

        assertThat(store.delete("C001", id)).isEqualTo(1);
    }
}
