package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 휴가 신청 DDL(V080, #34) 정적 검사. DB 없이 돈다. */
class LeaveRequestSchemaScriptTest {

    private static final Pattern PROOF_CHECK = Pattern.compile(
            "CONSTRAINT\\s+ck_leave_request_proof\\s+CHECK\\s*\\((.*?)\\)\\s*\\n\\);",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V080__leave_request.sql")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void 증빙_CHECK는_Oracle에서_금지된_BLOB_열을_참조하지_않는다() throws IOException {
        Matcher check = PROOF_CHECK.matcher(sql());

        assertThat(check.find()).isTrue();
        assertThat(check.group(1)).doesNotContain("proof_content IS");
    }
}
