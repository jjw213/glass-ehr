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

    @Test
    void 학자금_시드의_한도는_칸과_맞고_승인자_확인_칸이_있다() throws Exception {
        String sql = new ClassPathResource("db/oracle/seed/employee_demo_seed.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("SELECT 'C001', form_id, 1, (TO_CLOB\\('\\[\\{\"key\":\"childName\".+?),\\s*'PAYROLL'",
                Pattern.DOTALL).matcher(sql);
        assertThat(m.find()).isTrue();
        StringBuilder json = new StringBuilder();
        Matcher part = Pattern.compile("'([^']*)'").matcher(m.group(1));
        while (part.find()) {
            json.append(part.group(1));
        }
        List<Field> fields = FormSchema.fieldsFromJson(json.toString());
        FormSchema.validateDefinition(fields, g -> false);
        assertThat(fields).extracting(Field::type).contains(FormSchema.FieldType.APPROVER_CHECK);
        Matcher limit = Pattern.compile("'(\\{\"period\".+?\\})'").matcher(sql);
        assertThat(limit.find()).isTrue();
        FormLimit.Rule rule = FormLimit.fromJson(limit.group(1));
        FormLimit.validate(rule);
        FormLimit.checkFields(rule, fields);
        assertThat(sql).contains("VALUES ('C001', 'CUSTOM:SCHOOL_AID'");
        // #298: 급여 연계 설정이 칸과 맞고, 가리키는 급여항목이 시드에 지급 항목으로 있다.
        Matcher link = Pattern.compile("'PAYROLL', '(\\{\"direction\".+?\\})'").matcher(sql);
        assertThat(link.find()).isTrue();
        FormPayrollLink.Rule linkRule = FormPayrollLink.fromJson(link.group(1));
        FormPayrollLink.validate(linkRule, fields);
        assertThat(FormPayrollLink.itemCodes(linkRule)).containsExactly("SCHOOL_AID");
        assertThat(sql).contains("VALUES ('C001', 'SCHOOL_AID', '자녀 학자금', 'PAY', 'TAXABLE'");
    }
}
