package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 월 근태 마감 확정 DDL(V083, #39) 정적 검사. DB 없이 돈다. */
class AttendanceMonthCloseSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V083__attendance_month_close.sql")
                .getContentAsString(StandardCharsets.UTF_8)
                .lines().map(l -> l.replaceFirst("--.*$", "")).collect(Collectors.joining("\n"));
    }

    @Test
    void DDL에_중괄호가_없다() throws IOException {
        assertThat(sql()).doesNotContain("{").doesNotContain("}");
    }

    @Test
    void 법인_사원_참조와_마감_번호_키_합계_검사가_있다() throws IOException {
        assertThat(sql()).contains("PRIMARY KEY (enter_cd, period_month, close_seq)")
                .contains("PRIMARY KEY (enter_cd, period_month, close_seq, emp_id)")
                .contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("REFERENCES enter_company (enter_cd)")
                .contains("recognized_minutes = regular_minutes + extra_minutes + overtime_minutes")
                .doesNotContain("attendance_daily_summary (");
    }
}
