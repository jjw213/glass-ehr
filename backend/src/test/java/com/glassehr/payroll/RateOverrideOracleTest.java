package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 회사 임시 기준값(V152) 저장·기준일 조회(시작·종료일 포함)·삭제. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class RateOverrideOracleTest {

    @Autowired
    private RateOverrideStore store;

    @Test
    void 저장_기준일_조회_삭제() {
        long id = store.insert("C001", new RateOverrideStore.Row(0L, "LONG_TERM_CARE_IT_RATE", new BigDecimal("0.9994"),
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), "IT 메모", "it-pay"), "it-pay");
        assertThat(store.effective("C001", "LONG_TERM_CARE_IT_RATE", LocalDate.of(2027, 12, 31))).get()
                .satisfies(v -> assertThat(v).isEqualByComparingTo("0.9994"));
        assertThat(store.effective("C001", "LONG_TERM_CARE_IT_RATE", LocalDate.of(2026, 12, 31))).isEmpty();
        assertThat(store.forItem("C001", "LONG_TERM_CARE_IT_RATE")).hasSize(1);
        assertThat(store.delete("C001", id)).isEqualTo(1);
    }
}
