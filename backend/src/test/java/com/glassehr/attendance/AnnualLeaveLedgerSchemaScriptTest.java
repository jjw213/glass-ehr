package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 연차 원장 DDL(V079, #33) 정적 검사. DB 없이 돈다. */
class AnnualLeaveLedgerSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V079__annual_leave_ledger.sql")
                .getContentAsString(StandardCharsets.UTF_8)
                .lines().map(l -> l.replaceFirst("--.*$", "")).collect(Collectors.joining("\n"));
    }

    @Test
    void DDL에_중괄호가_없다() throws IOException {
        assertThat(sql()).doesNotContain("{").doesNotContain("}");
    }

    @Test
    void 발생_종류는_두_계산기의_종류를_모두_받는다() throws IOException {
        String s = sql();
        for (AnnualLeaveRules.Kind k : AnnualLeaveRules.Kind.values()) {
            assertThat(s).contains("'" + k.name() + "'");
        }
        for (AnnualLeaveFiscalYear.Kind k : AnnualLeaveFiscalYear.Kind.values()) {
            assertThat(s).contains("'" + k.name() + "'");
        }
    }

    @Test
    void 법인_사원_참조와_한_번만_넣는_색인() throws IOException {
        assertThat(sql()).contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("CREATE UNIQUE INDEX uq_al_ledger_once")
                .contains("'" + AnnualLeaveLedgerService.HIRE_DATE + "', '" + AnnualLeaveLedgerService.FISCAL_YEAR + "'")
                .contains("fiscal_year_start_mmdd <> '0229'");
    }
}
