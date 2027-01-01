package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PaySalaryTableStore.Cell;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 급여표(V170, #513) 버전·칸 저장, 기준일 금액(시작·종료일 포함), 법인 격리. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PaySalaryTableOracleTest {

    @Autowired
    private PaySalaryTableStore store;

    @Test
    void 버전_기준일_금액과_법인_격리() {
        String grade = store.grades("C001").get(0).code();
        LocalDate jan = LocalDate.of(2031, 1, 1);
        LocalDate mar = LocalDate.of(2031, 3, 1);
        long v1 = store.insertVersion("C001", jan, "IT 1", "it-pay");
        store.insertCells("C001", v1, jan, List.of(new Cell(grade, 1, 2_000_000L)));
        store.updateTo("C001", v1, mar.minusDays(1), "it-pay");
        long v2 = store.insertVersion("C001", mar, "IT 2", "it-pay");
        store.insertCells("C001", v2, mar, List.of(new Cell(grade, 1, 2_100_000L)));

        assertThat(store.amountOn("C001", grade, 1, LocalDate.of(2031, 2, 28))).contains(2_000_000L);
        assertThat(store.amountOn("C001", grade, 1, mar)).contains(2_100_000L);
        assertThat(store.amountOn("C001", grade, 1, LocalDate.of(2030, 12, 31))).isEmpty();
        assertThat(store.amountOn("C001", grade, 2, mar)).isEmpty();
        assertThat(store.version("C001", v2)).get().satisfies(v -> assertThat(v.cellCount()).isEqualTo(1));

        // 다른 법인에서는 보이지 않는다
        assertThat(store.version("C002", v1)).isEmpty();
        assertThat(store.cells("C002", v1)).isEmpty();
        assertThat(store.amountOn("C002", grade, 1, mar)).isEmpty();
        assertThat(store.versions("C002")).noneMatch(v -> v.id() == v1 || v.id() == v2);
        assertThat(store.updateTo("C002", v1, null, "x")).isZero();
        assertThat(store.delete("C002", v2)).isZero();

        assertThat(store.delete("C001", v2)).isEqualTo(1);
        assertThat(store.cells("C001", v2)).isEmpty();
    }
}
