package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.form.FormSchema.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** 데모 시드의 첫 양식 "경조사 신청"(#218) 칸 JSON 이 서버 칸 정의 검증을 통과하는지 검사한다. */
class FormSeedScriptTest {

    @Test
    void 경조사_신청_시드_칸은_서버_검증을_통과한다() throws Exception {
        String sql = new ClassPathResource("db/oracle/seed/employee_demo_seed.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("SELECT 'C001', form_id, 1, (.+?),\\s*'NONE'", Pattern.DOTALL).matcher(sql);
        assertThat(m.find()).isTrue();
        StringBuilder json = new StringBuilder();
        Matcher part = Pattern.compile("'([^']*)'").matcher(m.group(1));
        while (part.find()) {
            json.append(part.group(1));
        }
        List<Field> fields = FormSchema.fieldsFromJson(json.toString());
        FormSchema.validateDefinition(fields, g -> false);
        assertThat(fields).extracting(Field::key)
                .containsExactly("kind", "eventDate", "deceasedName", "leavePeriod", "memo");
        assertThat(sql).contains("VALUES ('C001', 'CUSTOM:CONDOLENCE'")
                .contains("'DEPT_HEAD', NULL, 'Y' FROM approval_template");
    }
}
