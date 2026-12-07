package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.glassehr.form.FormSchema.Condition;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.InvalidException;
import com.glassehr.form.FormSchema.Op;
import com.glassehr.form.FormSchema.Option;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 칸 정의·필수·조건부 칸 검증(#217, common-parts-design 4.1·4.2). */
class FormSchemaTest {

    static Field field(String key, String label, FieldType type, boolean required) {
        return new Field(key, label, type, required, null, null, null, null, null, null, null);
    }

    static final Field KIND = new Field("kind", "구분", FieldType.SELECT, true, null, null, null,
            List.of(new Option("WEDDING", "결혼"), new Option("SICK", "병가")), null, null, null);
    /** 구분이 병가일 때만 보이는 칸. */
    static final Field HOSPITAL = new Field("hospital", "병원", FieldType.TEXT, false, null, null, null, null, null,
            List.of(new Condition("kind", Op.IN, List.of("SICK"))), null);
    /** 구분이 결혼이면 필수. */
    static final Field AMOUNT = new Field("amount", "금액", FieldType.MONEY, false, null, 1_000_000L, null, null,
            null, null, List.of(new Condition("kind", Op.IN, List.of("WEDDING"))));
    static final Field PERIOD = field("period", "기간", FieldType.DATE_RANGE, false);
    static final List<Field> FORM = List.of(KIND, HOSPITAL, AMOUNT, PERIOD);

    static final FormSchema.Lookup LOOKUP = new FormSchema.Lookup() {
        public boolean codeExists(String group, String code) {
            return "REL".equals(group) && "PARENT".equals(code);
        }

        public boolean employeeExists(long empId) {
            return empId == 7;
        }
    };

    static Map<String, JsonNode> values(String json) throws Exception {
        return FormSchema.JSON.readValue(json, new TypeReference<Map<String, JsonNode>>() { });
    }

    static Map<String, Object> check(String json) throws Exception {
        return FormSchema.validateValues(FORM, values(json), LOOKUP);
    }

    // ---------------------------------------------------------------- 칸 정의

    @Test
    void 올바른_정의는_통과한다() {
        FormSchema.validateDefinition(FORM, g -> false);
    }

    @Test
    void 고유식별정보_칸은_만들_수_없다() {
        assertThatThrownBy(() -> FormSchema.validateDefinition(
                List.of(field("rrn", "주민등록번호", FieldType.TEXT, true)), g -> true))
                .isInstanceOf(InvalidException.class).hasMessageContaining("고유식별정보");
        assertThatThrownBy(() -> FormSchema.validateDefinition(
                List.of(field("bank", "입금 계좌", FieldType.TEXT, true)), g -> true))
                .isInstanceOf(InvalidException.class).hasMessageContaining("고유식별정보");
    }

    @Test
    void 조건은_앞쪽_선택_칸만_볼_수_있다() {
        assertThatThrownBy(() -> FormSchema.validateDefinition(List.of(HOSPITAL, KIND), g -> true))
                .isInstanceOf(InvalidException.class).hasMessageContaining("앞에 있는 칸");
        Field badValue = new Field("x", "엑스", FieldType.TEXT, false, null, null, null, null, null,
                List.of(new Condition("kind", Op.IN, List.of("NOPE"))), null);
        assertThatThrownBy(() -> FormSchema.validateDefinition(List.of(KIND, badValue), g -> true))
                .isInstanceOf(InvalidException.class).hasMessageContaining("선택지에 없어요");
    }

    @Test
    void 빈_선택지의_공통코드_값을_조건에_사용할_수_있다() {
        Field relation = new Field("relation", "관계", FieldType.SELECT, true, null, null, null, List.of(), "REL",
                null, null);
        Field detail = new Field("detail", "상세", FieldType.TEXT, false, null, null, null, null, null,
                List.of(new Condition("relation", Op.IN, List.of("PARENT"))), null);

        FormSchema.validateDefinition(List.of(relation, detail), "REL"::equals);
    }

    @Test
    void 선택_칸은_고정_선택지와_코드_그룹_중_하나만() {
        Field both = new Field("k", "가", FieldType.SELECT, false, null, null, null,
                List.of(new Option("A", "에이")), "REL", null, null);
        assertThatThrownBy(() -> FormSchema.validateDefinition(List.of(both), g -> true))
                .isInstanceOf(InvalidException.class);
        Field unknownGroup = new Field("k", "가", FieldType.SELECT, false, null, null, null, null, "NOPE", null,
                null);
        assertThatThrownBy(() -> FormSchema.validateDefinition(List.of(unknownGroup), "REL"::equals))
                .isInstanceOf(InvalidException.class).hasMessageContaining("공통코드 그룹");
    }

    @Test
    void 키가_겹치거나_첨부_칸이면_거부한다() {
        assertThatThrownBy(() -> FormSchema.validateDefinition(List.of(PERIOD, PERIOD), g -> true))
                .isInstanceOf(InvalidException.class).hasMessageContaining("겹쳐요");
        assertThatThrownBy(() -> FormSchema.validateDefinition(
                List.of(field("doc", "증빙", FieldType.FILE, false)), g -> true))
                .isInstanceOf(InvalidException.class).hasMessageContaining("파일");
    }

    // ---------------------------------------------------------------- 입력값

    @Test
    void 필수_칸이_비면_거부한다() {
        assertThatThrownBy(() -> check("{}")).isInstanceOf(InvalidException.class).hasMessageContaining("구분");
        assertThatThrownBy(() -> check("{\"kind\":\"  \"}")).isInstanceOf(InvalidException.class);
    }

    @Test
    void 조건부_필수는_조건이_맞을_때만_필수다() throws Exception {
        assertThatThrownBy(() -> check("{\"kind\":\"WEDDING\"}"))
                .isInstanceOf(InvalidException.class).hasMessageContaining("금액");
        assertThat(check("{\"kind\":\"WEDDING\",\"amount\":500000}")).containsEntry("amount", 500000L);
        assertThat(check("{\"kind\":\"SICK\"}")).containsOnlyKeys("kind");
    }

    @Test
    void 숨은_칸_값은_저장하지_않는다() throws Exception {
        assertThat(check("{\"kind\":\"WEDDING\",\"amount\":1,\"hospital\":\"서울\"}")).doesNotContainKey("hospital");
        assertThat(check("{\"kind\":\"SICK\",\"hospital\":\" 서울 \"}")).containsEntry("hospital", "서울");
    }

    @Test
    void 금액은_원_정수만_받고_범위를_본다() {
        assertThatThrownBy(() -> check("{\"kind\":\"WEDDING\",\"amount\":1000.5}"))
                .isInstanceOf(InvalidException.class).hasMessageContaining("정수");
        assertThatThrownBy(() -> check("{\"kind\":\"WEDDING\",\"amount\":-1}"))
                .isInstanceOf(InvalidException.class).hasMessageContaining("0 이상");
        assertThatThrownBy(() -> check("{\"kind\":\"WEDDING\",\"amount\":1000001}"))
                .isInstanceOf(InvalidException.class).hasMessageContaining("이하");
    }

    @Test
    void 선택값_기간_모르는_칸을_검사한다() {
        assertThatThrownBy(() -> check("{\"kind\":\"OTHER\"}")).isInstanceOf(InvalidException.class);
        assertThatThrownBy(() -> check("{\"kind\":\"SICK\",\"period\":{\"from\":\"2026-03-02\",\"to\":\"2026-03-01\"}}"))
                .isInstanceOf(InvalidException.class).hasMessageContaining("기간");
        assertThatThrownBy(() -> check("{\"kind\":\"SICK\",\"extra\":1}"))
                .isInstanceOf(InvalidException.class).hasMessageContaining("양식에 없는 칸");
    }

    @Test
    void 공통코드_사원_체크_칸() throws Exception {
        Field rel = new Field("rel", "관계", FieldType.SELECT, true, null, null, null, List.of(), "REL", null, null);
        Field who = field("who", "대상자", FieldType.EMPLOYEE, false);
        Field agree = field("agree", "동의", FieldType.CHECKBOX, true);
        List<Field> f = List.of(rel, who, agree);
        assertThat(FormSchema.validateValues(f, values("{\"rel\":\"PARENT\",\"who\":7,\"agree\":true}"), LOOKUP))
                .containsEntry("who", 7L).containsEntry("agree", true);
        assertThatThrownBy(() -> FormSchema.validateValues(f, values("{\"rel\":\"CHILD\",\"agree\":true}"), LOOKUP))
                .isInstanceOf(InvalidException.class);
        assertThatThrownBy(() -> FormSchema.validateValues(f, values("{\"rel\":\"PARENT\",\"who\":8,\"agree\":true}"),
                LOOKUP)).isInstanceOf(InvalidException.class).hasMessageContaining("사원");
        // 필수 체크 칸은 체크해야 한다.
        assertThatThrownBy(() -> FormSchema.validateValues(f, values("{\"rel\":\"PARENT\",\"agree\":false}"), LOOKUP))
                .isInstanceOf(InvalidException.class).hasMessageContaining("동의");
    }

    @Test
    void 체크하지_않은_값도_조건에서_평가한다() throws Exception {
        Field agree = field("agree", "동의", FieldType.CHECKBOX, false);
        Field reason = new Field("reason", "미동의 사유", FieldType.TEXT, false, null, null, null, null, null,
                List.of(new Condition("agree", Op.IN, List.of("false"))),
                List.of(new Condition("agree", Op.IN, List.of("false"))));
        List<Field> f = List.of(agree, reason);

        assertThatThrownBy(() -> FormSchema.validateValues(f, values("{\"agree\":false}"), LOOKUP))
                .isInstanceOf(InvalidException.class).hasMessageContaining("미동의 사유");
        assertThat(FormSchema.validateValues(f, values("{\"agree\":false,\"reason\":\"동의하지 않음\"}"), LOOKUP))
                .containsEntry("agree", false).containsEntry("reason", "동의하지 않음");
    }
}
