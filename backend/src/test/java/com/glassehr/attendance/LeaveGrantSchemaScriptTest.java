package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.attendance.LeaveGrantRules.Cycle;
import com.glassehr.attendance.LeaveGrantRules.Validity;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 휴가 발생 규칙·원장 DDL(V084, #160) 정적 검사. DB 없이 돈다. */
class LeaveGrantSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V084__leave_grant_rule.sql").getContentAsString(StandardCharsets.UTF_8)
                .lines().map(l -> l.replaceFirst("--.*$", "")).collect(Collectors.joining("\n"));
    }

    private static String quotedList(Enum<?>[] values) {
        return Arrays.stream(values).map(v -> "'" + v.name() + "'").collect(Collectors.joining(", "));
    }

    @Test
    void DDL에_중괄호가_없다() throws IOException {
        assertThat(sql()).doesNotContain("{").doesNotContain("}");
    }

    @Test
    void 발생_주기와_유효기간은_DB와_enum이_같다() throws IOException {
        assertThat(sql()).contains("grant_cycle IN (" + quotedList(Cycle.values()) + ")");
        for (Validity v : Validity.values()) {
            assertThat(sql()).contains("'" + v.name() + "'");
        }
    }

    @Test
    void 모든_테이블이_법인_키를_갖고_원장은_발생키와_소멸이_한_번뿐이다() throws IOException {
        String s = sql();
        assertThat(s).contains("PRIMARY KEY (enter_cd, rule_id)")
                .contains("PRIMARY KEY (enter_cd, rule_id, min_service_months)")
                .contains("PRIMARY KEY (enter_cd, entry_id)")
                .contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("CREATE UNIQUE INDEX uq_leave_ledger_grant_key")
                .contains("CREATE UNIQUE INDEX uq_leave_ledger_expire")
                .contains("entry_type IN ('GRANT', 'USE', 'EXPIRE', 'ADJUST')");
    }

    @Test
    void 권한은_기본_역할과_기존_고객사_역할에_함께_준다() throws IOException {
        assertThat(sql()).contains("VALUES ('ADMIN', 'LEAVE_GRANT_MANAGE')")
                .contains("VALUES ('HR', 'LEAVE_GRANT_MANAGE')")
                .contains("INSERT INTO tenant_role_permission");
    }
}
