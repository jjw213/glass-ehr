package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 근태 예외 신청 DDL(V093, #285) 정적 검사. DB 없이 돈다. */
class ExceptionRequestSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V093__attendance_exception_request.sql")
                .getContentAsString(StandardCharsets.UTF_8)
                .lines().map(l -> l.replaceFirst("--.*$", "")).collect(Collectors.joining("\n"));
    }

    private static String quotedList(Enum<?>[] values) {
        return Arrays.stream(values).map(v -> "'" + v.name() + "'").collect(Collectors.joining(", "));
    }

    @Test
    void 구분과_상태는_DB와_enum이_같다() throws IOException {
        assertThat(sql()).doesNotContain("{")
                .contains("exception_kind IN (" + quotedList(AttendanceExceptionRequest.Kind.values()) + ")")
                .contains("status IN (" + quotedList(AttendanceExceptionRequest.Status.values()) + ")")
                .contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("TRIM(reason) IS NOT NULL");
    }
}
