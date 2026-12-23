package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 연차 반영 결과 DDL(V112, #346) 정적 검사. DB 없이 돈다. */
class AnnualLeaveSyncResultSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V112__annual_leave_sync_result.sql")
                .getContentAsString(StandardCharsets.UTF_8)
                .lines().map(l -> l.replaceFirst("--.*$", "")).collect(Collectors.joining("\n"));
    }

    @Test
    void 사원별_한_행이고_법인_사원에_묶인다() throws IOException {
        assertThat(sql()).doesNotContain("{").doesNotContain("}")
                .contains("PRIMARY KEY (enter_cd, emp_id)")
                .contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("REFERENCES enter_company (enter_cd)");
    }

    @Test
    void 상태는_서비스가_남기는_값을_모두_받는다() throws IOException {
        assertThat(sql()).contains("status IN ('DONE', 'UNRESOLVED', 'FAILED', 'SKIPPED')");
    }

    @Test
    void 개인정보_열이_없다() throws IOException {
        assertThat(sql().toLowerCase()).doesNotContain("emp_name").doesNotContain("rrn").doesNotContain("resident");
    }
}
