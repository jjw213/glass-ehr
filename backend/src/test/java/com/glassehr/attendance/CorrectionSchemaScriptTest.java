package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 근태 정정 DDL(V076, #32) 정적 검사. DB 없이 돈다. */
class CorrectionSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V076__attendance_correction.sql")
                .getContentAsString(StandardCharsets.UTF_8)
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
    void 상태와_출처는_DB와_enum이_같다() throws IOException {
        assertThat(sql()).contains("origin IN (" + quotedList(AttendanceCorrection.Origin.values()) + ")")
                .contains("status IN (" + quotedList(AttendanceCorrection.Status.values()) + ")");
    }

    @Test
    void 사유_필수_법인_사원_참조_결재_중_하나만() throws IOException {
        assertThat(sql()).contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("TRIM(reason) IS NOT NULL")
                .contains("origin = 'REQUEST' OR status = 'APPROVED'")
                .contains("CREATE UNIQUE INDEX uq_att_corr_pending")
                .doesNotContain("attendance_punch (");
    }
}
