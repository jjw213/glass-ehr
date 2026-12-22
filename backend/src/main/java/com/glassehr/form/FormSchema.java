package com.glassehr.form;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 신청서 칸 정의와 입력값 검증(docs/common-parts-design.md 4.1·4.2). DB·스프링에 기대지 않는 순수 로직이다.
 * 서버는 제출 때 신청서가 가리킬 버전의 칸 정의로 다시 검증한다(화면 검증만 믿지 않음).
 */
public final class FormSchema {

    private FormSchema() {
    }

    static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    static final int MAX_FIELDS = 50;
    static final int TEXT_DEFAULT = 200;
    static final int TEXT_LIMIT = 1000;
    static final int TEXTAREA_DEFAULT = 2000;
    static final int TEXTAREA_LIMIT = 4000;
    private static final Pattern KEY = Pattern.compile("^[a-z][A-Za-z0-9_]{0,29}$");

    /**
     * 고유식별정보 칸 금지(4.1, 개인정보 보호법 제24조 고유식별정보 처리 제한). 이런 값은 사원 정보에서 읽고
     * 암호화·마스킹 규칙을 유지한다. 칸 키·이름에 아래 낱말이 들어가면 만들 수 없다.
     */
    private static final List<String> FORBIDDEN_WORDS = List.of("주민등록", "주민번호", "외국인등록", "여권", "운전면허",
            "계좌", "rrn", "passport", "account");

    /**
     * 칸 종류(4.1). FILE 은 파일 저장 기능이 생긴 뒤 받는다.
     * APPROVER_CHECK 는 신청자가 아니라 지금 차례 결재자만 체크하는 확인 칸이다(#294, 예: 비과세 요건 확인).
     * 신청 값으로는 받지 않고 결재 중 {@code PUT /api/form-requests/{id}/checks}로 남긴다.
     */
    public enum FieldType {
        TEXT, TEXTAREA, NUMBER, MONEY, DATE, DATE_RANGE, TIME_RANGE, SELECT, CHECKBOX, FILE, EMPLOYEE, APPROVER_CHECK
    }

    /** 조건 연산. 같은 양식 앞쪽 칸 값 비교(4.2). */
    public enum Op {
        IN, NOT_IN
    }

    public record Option(String value, String label) {
    }

    public record Condition(String field, Op op, List<String> values) {
    }

    /**
     * 칸 하나. min·max 는 NUMBER·MONEY(원 정수), maxLength 는 TEXT·TEXTAREA, options 또는 codeGroup 은 SELECT.
     * showIf·requiredIf 는 조건 목록(AND).
     */
    public record Field(String key, String label, FieldType type, boolean required, Long min, Long max,
            Integer maxLength, List<Option> options, String codeGroup, List<Condition> showIf,
            List<Condition> requiredIf) {
    }

    /** 입력값 검증에 필요한 법인 데이터 조회. */
    public interface Lookup {
        /** 법인 공통코드(사용 중)인지. */
        boolean codeExists(String group, String code);

        /** 같은 법인 사원인지. */
        boolean employeeExists(long empId);
    }

    /** 칸 정의·입력값 오류(400). */
    public static class InvalidException extends RuntimeException {
        public InvalidException(String message) {
            super(message);
        }
    }

    // ---------------------------------------------------------------- 저장 형식

    public static String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("신청서 JSON 변환 실패", e);
        }
    }

    public static List<Field> fieldsFromJson(String json) {
        try {
            return JSON.readValue(json, new TypeReference<List<Field>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("저장된 칸 정의를 읽지 못했어요", e);
        }
    }

    public static Map<String, Object> valuesFromJson(String json) {
        try {
            return JSON.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("저장된 신청 값을 읽지 못했어요", e);
        }
    }

    // ---------------------------------------------------------------- 칸 정의 검증

    /** 칸 정의를 검증한다. 코드 그룹은 법인에 있는지 {@code codeGroupExists}로 본다. */
    public static void validateDefinition(List<Field> fields, Predicate<String> codeGroupExists) {
        if (fields == null || fields.isEmpty()) {
            throw new InvalidException("칸을 하나 이상 넣어 주세요");
        }
        if (fields.size() > MAX_FIELDS) {
            throw new InvalidException("칸은 " + MAX_FIELDS + "개까지 넣을 수 있어요");
        }
        Map<String, Field> before = new LinkedHashMap<>();
        for (Field f : fields) {
            if (f == null) {
                throw new InvalidException("빈 칸 정의가 있어요");
            }
            String key = f.key();
            if (key == null || !KEY.matcher(key).matches()) {
                throw new InvalidException("칸 키는 영문 소문자로 시작하는 영문·숫자·밑줄 30자 이내로 정해 주세요: " + key);
            }
            if (before.containsKey(key)) {
                throw new InvalidException("칸 키가 겹쳐요: " + key);
            }
            String label = f.label() == null ? "" : f.label().strip();
            if (label.isEmpty() || label.length() > 100) {
                throw new InvalidException(key + ": 칸 이름을 100자 이내로 적어 주세요");
            }
            if (f.type() == null) {
                throw new InvalidException(label + ": 칸 종류를 골라 주세요");
            }
            String probe = (key + " " + label).toLowerCase(Locale.ROOT);
            for (String w : FORBIDDEN_WORDS) {
                if (probe.contains(w)) {
                    throw new InvalidException(label + ": 주민등록번호·계좌번호 같은 고유식별정보 칸은 만들 수 없어요."
                            + " 필요하면 사원 정보에서 읽어 주세요");
                }
            }
            validateType(f, label, codeGroupExists);
            validateConditions(f, label, f.showIf(), before, "표시 조건");
            validateConditions(f, label, f.requiredIf(), before, "필수 조건");
            if (f.required() && f.requiredIf() != null && !f.requiredIf().isEmpty()) {
                throw new InvalidException(label + ": 항상 필수인 칸에는 필수 조건을 둘 수 없어요");
            }
            before.put(key, f);
        }
    }

    private static void validateType(Field f, String label, Predicate<String> codeGroupExists) {
        FieldType t = f.type();
        boolean numeric = t == FieldType.NUMBER || t == FieldType.MONEY;
        boolean text = t == FieldType.TEXT || t == FieldType.TEXTAREA;
        boolean select = t == FieldType.SELECT;
        if (t == FieldType.FILE) {
            throw new InvalidException(label + ": 첨부 파일 칸은 파일 저장 기능이 생긴 뒤 쓸 수 있어요");
        }
        if (t == FieldType.APPROVER_CHECK && (hasAny(f.showIf()) || hasAny(f.requiredIf()))) {
            throw new InvalidException(label + ": 승인자 확인 칸에는 표시·필수 조건을 둘 수 없어요");
        }
        if (!numeric && (f.min() != null || f.max() != null)) {
            throw new InvalidException(label + ": 최소·최대는 숫자·금액 칸에만 둘 수 있어요");
        }
        if (!text && f.maxLength() != null) {
            throw new InvalidException(label + ": 글자 수 상한은 글 칸에만 둘 수 있어요");
        }
        if (!select && (f.options() != null || f.codeGroup() != null)) {
            throw new InvalidException(label + ": 선택지는 선택 칸에만 둘 수 있어요");
        }
        if (numeric && f.min() != null && f.max() != null && f.min() > f.max()) {
            throw new InvalidException(label + ": 최소가 최대보다 커요");
        }
        if (t == FieldType.MONEY && f.min() != null && f.min() < 0) {
            throw new InvalidException(label + ": 금액 최소는 0 이상이어야 해요");
        }
        if (text && f.maxLength() != null) {
            int limit = t == FieldType.TEXT ? TEXT_LIMIT : TEXTAREA_LIMIT;
            if (f.maxLength() < 1 || f.maxLength() > limit) {
                throw new InvalidException(label + ": 글자 수 상한은 1~" + limit + "이에요");
            }
        }
        if (select) {
            boolean hasOptions = f.options() != null && !f.options().isEmpty();
            boolean hasGroup = f.codeGroup() != null && !f.codeGroup().isBlank();
            if (hasOptions == hasGroup) {
                throw new InvalidException(label + ": 선택 칸은 고정 선택지와 공통코드 그룹 중 하나만 정해 주세요");
            }
            if (hasGroup && !codeGroupExists.test(f.codeGroup())) {
                throw new InvalidException(label + ": 공통코드 그룹을 찾을 수 없어요: " + f.codeGroup());
            }
            if (hasOptions) {
                Set<String> seen = new HashSet<>();
                for (Option o : f.options()) {
                    if (o == null || o.value() == null || o.value().isBlank() || o.label() == null
                            || o.label().isBlank()) {
                        throw new InvalidException(label + ": 선택지 값과 이름을 모두 적어 주세요");
                    }
                    if (!seen.add(o.value())) {
                        throw new InvalidException(label + ": 선택지 값이 겹쳐요: " + o.value());
                    }
                }
            }
        }
    }

    private static void validateConditions(Field f, String label, List<Condition> conds, Map<String, Field> before,
            String what) {
        if (conds == null) {
            return;
        }
        for (Condition c : conds) {
            if (c == null || c.field() == null || c.op() == null || c.values() == null || c.values().isEmpty()) {
                throw new InvalidException(label + ": " + what + "에 칸·비교·값을 모두 적어 주세요");
            }
            // 앞쪽 칸만 참조한다 → 자기 참조·순환이 생기지 않는다.
            Field ref = before.get(c.field());
            if (ref == null) {
                throw new InvalidException(label + ": " + what + "은 이 칸보다 앞에 있는 칸만 볼 수 있어요: " + c.field());
            }
            if (ref.type() == FieldType.CHECKBOX) {
                for (String v : c.values()) {
                    if (!"true".equals(v) && !"false".equals(v)) {
                        throw new InvalidException(label + ": 체크 칸 조건 값은 true·false 예요");
                    }
                }
            } else if (ref.type() == FieldType.SELECT) {
                if (ref.options() != null && !ref.options().isEmpty()) {
                    Set<String> allowed = new HashSet<>();
                    ref.options().forEach(o -> allowed.add(o.value()));
                    for (String v : c.values()) {
                        if (!allowed.contains(v)) {
                            throw new InvalidException(label + ": " + what + " 값이 '" + ref.label() + "' 선택지에 없어요: "
                                    + v);
                        }
                    }
                }
            } else {
                throw new InvalidException(label + ": " + what + "은 선택·체크 칸 값만 볼 수 있어요");
            }
        }
    }

    // ---------------------------------------------------------------- 입력값 검증

    /**
     * 입력값을 칸 정의로 검증하고 저장할 값(칸 순서, 보이지 않는 칸 값은 버림)을 돌려준다.
     * 표시 조건이 맞지 않는 칸은 숨은 칸이라 값을 저장하지 않고, 필수 검사도 하지 않는다.
     */
    public static Map<String, Object> validateValues(List<Field> fields, Map<String, JsonNode> input, Lookup lookup) {
        Map<String, JsonNode> in = input == null ? Map.of() : input;
        Set<String> keys = new HashSet<>();
        fields.forEach(f -> keys.add(f.key()));
        for (String k : in.keySet()) {
            if (!keys.contains(k)) {
                throw new InvalidException("양식에 없는 칸이에요: " + k);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Field f : fields) {
            if (f.type() == FieldType.APPROVER_CHECK) {
                if (in.containsKey(f.key())) {
                    throw new InvalidException("'" + f.label() + "' 칸은 결재자만 체크할 수 있어요");
                }
                continue;
            }
            if (!matchesAll(f.showIf(), out)) {
                continue;
            }
            Object v = parse(f, in.get(f.key()), lookup);
            boolean required = f.required() || (f.requiredIf() != null && !f.requiredIf().isEmpty()
                    && matchesAll(f.requiredIf(), out));
            if (v == null || (required && f.type() == FieldType.CHECKBOX && Boolean.FALSE.equals(v))) {
                if (required) {
                    throw new InvalidException("'" + f.label() + "' 칸을 입력해 주세요");
                }
                continue;
            }
            out.put(f.key(), v);
        }
        return out;
    }

    private static boolean hasAny(List<?> list) {
        return list != null && !list.isEmpty();
    }

    static boolean matchesAll(List<Condition> conds, Map<String, Object> values) {
        if (conds == null) {
            return true;
        }
        for (Condition c : conds) {
            Object v = values.get(c.field());
            boolean in = v != null && c.values().contains(String.valueOf(v));
            if (c.op() == Op.IN ? !in : in) {
                return false;
            }
        }
        return true;
    }

    /** 값 하나를 읽는다. 비었으면 null(체크 칸의 false 는 조건 평가를 위해 보존). */
    private static Object parse(Field f, JsonNode n, Lookup lookup) {
        if (n == null || n.isNull() || (n.isTextual() && n.asText().isBlank())) {
            return null;
        }
        String label = "'" + f.label() + "' ";
        switch (f.type()) {
            case TEXT, TEXTAREA -> {
                if (!n.isTextual()) {
                    throw new InvalidException(label + "칸은 글로 적어 주세요");
                }
                String s = n.asText().strip();
                if (f.type() == FieldType.TEXT && (s.contains("\n") || s.contains("\r"))) {
                    throw new InvalidException(label + "칸은 한 줄로 적어 주세요");
                }
                int max = f.maxLength() != null ? f.maxLength()
                        : f.type() == FieldType.TEXT ? TEXT_DEFAULT : TEXTAREA_DEFAULT;
                if (s.length() > max) {
                    throw new InvalidException(label + "칸은 " + max + "자까지 적을 수 있어요");
                }
                return s;
            }
            case NUMBER, MONEY -> {
                // 금액은 원 단위 정수만 받는다(부동소수점 금액 금지).
                if (!n.isIntegralNumber() || !n.canConvertToLong()) {
                    throw new InvalidException(label + "칸은 정수로 적어 주세요");
                }
                long x = n.asLong();
                Long min = f.min() != null ? f.min() : f.type() == FieldType.MONEY ? Long.valueOf(0) : null;
                if (min != null && x < min) {
                    throw new InvalidException(label + "칸은 " + min + " 이상이어야 해요");
                }
                if (f.max() != null && x > f.max()) {
                    throw new InvalidException(label + "칸은 " + f.max() + " 이하여야 해요");
                }
                return x;
            }
            case DATE -> {
                return date(label, n).toString();
            }
            case DATE_RANGE -> {
                LocalDate from = date(label, n.get("from"));
                LocalDate to = date(label, n.get("to"));
                if (to.isBefore(from) || n.size() != 2) {
                    throw new InvalidException(label + "칸의 기간(from ≤ to)을 확인해 주세요");
                }
                return range(from.toString(), to.toString());
            }
            case TIME_RANGE -> {
                LocalTime from = time(label, n.get("from"));
                LocalTime to = time(label, n.get("to"));
                if (!from.isBefore(to) || n.size() != 2) {
                    throw new InvalidException(label + "칸의 시작 시각은 끝 시각보다 빨라야 해요");
                }
                return range(from.toString(), to.toString());
            }
            case SELECT -> {
                if (!n.isTextual()) {
                    throw new InvalidException(label + "칸의 선택값이 올바르지 않아요");
                }
                String s = n.asText();
                boolean ok = f.options() != null && !f.options().isEmpty()
                        ? f.options().stream().anyMatch(o -> o.value().equals(s))
                        : lookup.codeExists(f.codeGroup(), s);
                if (!ok) {
                    throw new InvalidException(label + "칸에 없는 선택값이에요: " + s);
                }
                return s;
            }
            case CHECKBOX -> {
                if (!n.isBoolean()) {
                    throw new InvalidException(label + "칸은 true·false 로 보내 주세요");
                }
                return n.asBoolean();
            }
            case EMPLOYEE -> {
                if (!n.isIntegralNumber() || !n.canConvertToLong() || !lookup.employeeExists(n.asLong())) {
                    throw new InvalidException(label + "칸의 사원을 찾을 수 없어요");
                }
                return n.asLong();
            }
            default -> throw new InvalidException(label + "칸 종류는 아직 받을 수 없어요");
        }
    }

    private static Map<String, String> range(String from, String to) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        return m;
    }

    private static LocalDate date(String label, JsonNode n) {
        if (n == null || !n.isTextual()) {
            throw new InvalidException(label + "칸의 날짜(YYYY-MM-DD)를 적어 주세요");
        }
        try {
            return LocalDate.parse(n.asText());
        } catch (DateTimeParseException e) {
            throw new InvalidException(label + "칸의 날짜(YYYY-MM-DD)가 올바르지 않아요");
        }
    }

    private static LocalTime time(String label, JsonNode n) {
        if (n == null || !n.isTextual() || !n.asText().matches("\\d{2}:\\d{2}")) {
            throw new InvalidException(label + "칸의 시각(HH:mm)을 적어 주세요");
        }
        try {
            return LocalTime.parse(n.asText());
        } catch (DateTimeParseException e) {
            throw new InvalidException(label + "칸의 시각(HH:mm)이 올바르지 않아요");
        }
    }
}
