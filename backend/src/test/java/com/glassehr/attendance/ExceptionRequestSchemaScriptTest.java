package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.code.AttendanceCodeService;
import com.glassehr.code.CodeGroups;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 근태 예외 신청 DDL(V093 #285, V103 #286) 정적 검사. DB 없이 돈다. */
class ExceptionRequestSchemaScriptTest {

    private static String sql(String path) throws IOException {
        return new ClassPathResource(path)
                .getContentAsString(StandardCharsets.UTF_8)
                .lines().map(l -> l.replaceFirst("--.*$", "")).collect(Collectors.joining("\n"));
    }

    private static String quotedList(Enum<?>[] values) {
        return Arrays.stream(values).map(v -> "'" + v.name() + "'").collect(Collectors.joining(", "));
    }

    @Test
    void V093_사원_참조와_사유_검사() throws IOException {
        assertThat(sql("db/oracle/V093__attendance_exception_request.sql")).doesNotContain("{")
                .contains("REFERENCES employee (enter_cd, emp_id)")
                .contains("TRIM(reason) IS NOT NULL");
    }

    /** V103 이 구분(외출 추가)·상태(취소 추가) CHECK 를 다시 만들고 취소 요청 테이블을 만든다. */
    @Test
    void 구분과_상태는_DB와_enum이_같다() throws IOException {
        String v103 = sql("db/oracle/V103__attendance_exception_code_outing_cancel.sql");
        assertThat(v103).doesNotContain("{")
                .contains("outing_start_min BETWEEN 0 AND 2878", "outing_end_min BETWEEN 1 AND 2879")
                .contains("exception_kind IN (" + quotedList(AttendanceExceptionRequest.Kind.values()) + ")")
                .contains("status IN (" + quotedList(AttendanceExceptionRequest.Status.values()) + ")")
                .contains("status IN (" + quotedList(AttendanceExceptionCancel.Status.values()) + ")")
                .contains("TRIM(reason) IS NOT NULL");
    }

    /** 신청 구분은 근태코드 처리방식이고 법인마다 기본 코드(코드값 = 처리방식)가 있다. */
    @Test
    void 구분마다_근태코드_처리방식과_기본_코드가_있다() throws IOException {
        String v103 = sql("db/oracle/V103__attendance_exception_code_outing_cancel.sql");
        for (AttendanceExceptionRequest.Kind k : AttendanceExceptionRequest.Kind.values()) {
            assertThat(AttendanceCodeService.PROCESS_TYPES.get(CodeGroups.ATTENDANCE_TYPE)).contains(k.name());
            assertThat(v103).contains("'ATTENDANCE_TYPE', '" + k.name() + "'");
        }
    }
}
