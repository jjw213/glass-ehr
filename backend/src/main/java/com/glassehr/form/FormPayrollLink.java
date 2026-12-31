package com.glassehr.form;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.InvalidException;
import com.glassehr.formula.Formula;
import com.glassehr.formula.FormulaException;
import com.glassehr.formula.FormulaVariable;
import com.glassehr.formula.FormulaVariables;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 신청서 양식 급여 연계 설정(#298, docs/common-parts-design.md 4.4). 연계 종류 PAYROLL 버전의 불변 설정이다.
 * 최종 승인되면 급여 입력 원장(payroll_input)에 출처 = 신청서 ID 로 지급 또는 공제 한 줄을 쌓는다.
 * 과세 처리는 급여항목(pay_item)의 과세 구분을 따르고 여기서 정하지 않는다. 금액은 원 정수만 다룬다.
 * 사내 복리후생 운영 설정이며 법정 수치가 아니다. DB·스프링에 기대지 않는 순수 로직이다.
 */
public final class FormPayrollLink {

    private FormPayrollLink() {
    }

    public static final String LINK_TYPE = "PAYROLL";
    public static final String ACCOUNT = "PAY_ACCOUNT";
    /** 원천징수 비율 변경(#512). 칸은 PayrollFormLink.withholdingFields 가 정한다. */
    public static final String WITHHOLDING = "PAY_WITHHOLDING";
    // 일반 양식의 계좌 칸 금지는 유지한다. 전용 버전은 서버에서 칸 전체를 결정한다.
    static final List<Field> ACCOUNT_FIELDS = List.of(
            new Field("bankCode", "은행", FieldType.SELECT, true, null, null, null, null, "PAY_BANK", null, null),
            new Field("accountNo", "계좌번호", FieldType.TEXT, true, null, null, 60, null, null, null, null),
            new Field("holderName", "예금주", FieldType.TEXT, true, null, null, 100, null, null, null, null),
            new Field("effectiveFrom", "적용 시작일", FieldType.DATE, true, null, null, null, null, null, null, null));

    /** 계산식에서 양식 숫자·금액 칸을 부르는 변수 접두사. 칸 키를 대문자로 바꿔 붙인다(예: amount → FORM_AMOUNT). */
    public static final String FORMULA_PREFIX = FormulaVariable.FORM_PREFIX;
    static final int JSON_MAX = 2000;
    static final int MAP_MAX = 30;
    private static final Pattern ITEM_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,49}$");
    private static final Set<FieldType> ITEM_FIELD_TYPES = Set.of(FieldType.SELECT, FieldType.TEXT);
    private static final Set<FieldType> NUMBER_TYPES = Set.of(FieldType.MONEY, FieldType.NUMBER);

    /** 지급(PAY) 또는 공제(DEDUCT). 고른 급여항목의 지급/공제 구분과 같아야 한다. */
    public enum Direction { PAY, DEDUCT }

    /** 금액 출처: 양식 금액 칸 / 고정 금액 / 계산식(양식 숫자·금액 칸을 변수로). */
    public enum AmountSource { FIELD, FIXED, FORMULA }

    /** 반영 월: 승인한 달 급여 / 승인한 다음 달 급여 / 양식 날짜 칸이 가리키는 달 급여. */
    public enum MonthRule { APPROVAL_MONTH, NEXT_MONTH, FIELD }

    /**
     * 연계 설정. 급여항목은 itemCode(고정 1개) 또는 itemField + itemMap(칸 값 → 항목 코드) 중 하나.
     * amountField = FIELD 일 때 금액 칸, fixedAmount = FIXED 일 때 금액, formula = FORMULA 일 때 식.
     * monthField = monthRule FIELD 일 때 날짜 칸.
     */
    public record Rule(Direction direction, String itemCode, String itemField, Map<String, String> itemMap,
            AmountSource amountSource, String amountField, Long fixedAmount, String formula, MonthRule monthRule,
            String monthField) {
    }

    // ---------------------------------------------------------------- 저장 형식

    public static String toJson(Rule rule) {
        return rule == null ? null : FormSchema.toJson(rule);
    }

    public static Rule fromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return FormSchema.JSON.readValue(json, Rule.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("저장된 급여 연계 설정을 읽지 못했어요", e);
        }
    }

    // ---------------------------------------------------------------- 검증

    /** 설정과 이 버전 칸이 맞는지 본다. 급여항목이 있는지·지급/공제가 맞는지는 부르는 쪽이 {@link #itemCodes}로 본다. */
    public static void validate(Rule r, List<Field> fields) {
        if (r == null) {
            throw new InvalidException("급여 연계 설정을 보내 주세요");
        }
        if (r.direction() == null) {
            throw new InvalidException("지급인지 공제인지 골라 주세요");
        }
        boolean fixed = r.itemCode() != null && !r.itemCode().isBlank();
        boolean mapped = r.itemField() != null && !r.itemField().isBlank();
        if (fixed == mapped) {
            throw new InvalidException("급여항목은 고정 항목 하나나 칸 값별 매핑 중 하나로 정해 주세요");
        }
        if (fixed) {
            checkCode(r.itemCode());
        } else {
            Field f = find(fields, r.itemField());
            if (f == null || !ITEM_FIELD_TYPES.contains(f.type())) {
                throw new InvalidException("급여항목을 가를 칸(" + r.itemField() + ")은 양식의 선택·한 줄 글 칸이어야 해요");
            }
            if (r.itemMap() == null || r.itemMap().isEmpty()) {
                throw new InvalidException("칸 값별 급여항목을 하나 이상 정해 주세요");
            }
            if (r.itemMap().size() > MAP_MAX) {
                throw new InvalidException("칸 값별 급여항목은 " + MAP_MAX + "개까지 정할 수 있어요");
            }
            r.itemMap().forEach((value, code) -> {
                if (value == null || value.isBlank()) {
                    throw new InvalidException("매핑할 칸 값을 비워 둘 수 없어요");
                }
                checkCode(code);
            });
        }
        if (r.amountSource() == null) {
            throw new InvalidException("금액 출처(금액 칸·고정값·계산식)를 골라 주세요");
        }
        switch (r.amountSource()) {
            case FIELD -> {
                Field f = find(fields, r.amountField());
                if (f == null || !NUMBER_TYPES.contains(f.type())) {
                    throw new InvalidException("금액 칸(" + r.amountField() + ")은 양식의 금액·숫자 칸이어야 해요");
                }
            }
            case FIXED -> {
                if (r.fixedAmount() == null || r.fixedAmount() < 1) {
                    throw new InvalidException("고정 금액은 1원 이상이어야 해요");
                }
            }
            case FORMULA -> compile(r.formula(), fields);
            default -> throw new IllegalStateException();
        }
        if (r.monthRule() == null) {
            throw new InvalidException("반영 월 규칙(승인월·다음 달·날짜 칸)을 골라 주세요");
        }
        if (r.monthRule() == MonthRule.FIELD) {
            Field f = find(fields, r.monthField());
            if (f == null || f.type() != FieldType.DATE || !f.required() || hasCondition(f)) {
                throw new InvalidException("반영 월 칸(" + r.monthField() + ")은 조건 없이 늘 필수인 날짜 칸이어야 해요");
            }
        }
        if (toJson(r).length() > JSON_MAX) {
            throw new InvalidException("급여 연계 설정이 너무 길어요");
        }
    }

    /** 설정이 쓰는 급여항목 코드(고정 또는 매핑 값). */
    public static Set<String> itemCodes(Rule r) {
        Set<String> out = new LinkedHashSet<>();
        if (r.itemCode() != null && !r.itemCode().isBlank()) {
            out.add(r.itemCode().strip());
        }
        if (r.itemMap() != null) {
            r.itemMap().values().forEach(c -> out.add(c.strip()));
        }
        return out;
    }

    /** 비과세 항목 연계 경고 조건(#298): 필수 결재자 확인 칸(APPROVER_CHECK, #294)이 있는지. */
    public static boolean hasRequiredApproverCheck(List<Field> fields) {
        return fields.stream().anyMatch(f -> f.type() == FieldType.APPROVER_CHECK && f.required());
    }

    // ---------------------------------------------------------------- 승인 시 계산

    /** 신청 값으로 급여항목 코드를 고른다. 매핑에 없는 값이면 사유와 함께 실패. */
    public static String item(Rule r, Map<String, Object> values) {
        if (r.itemCode() != null && !r.itemCode().isBlank()) {
            return r.itemCode().strip();
        }
        Object v = values.get(r.itemField());
        String key = v == null ? null : String.valueOf(v);
        String code = key == null ? null : r.itemMap().get(key);
        if (code == null) {
            throw new InvalidException("'" + (key == null ? "(비어 있음)" : key)
                    + "' 값에 정한 급여항목이 없어요. 양식 급여 연계 설정을 확인해 주세요");
        }
        return code.strip();
    }

    /** 원장에 넣을 금액(원 정수). 0 이면 줄을 만들지 않는다. 음수면 실패. */
    public static long amount(Rule r, List<Field> fields, Map<String, Object> values) {
        long amount = switch (r.amountSource()) {
            case FIELD -> number(values.get(r.amountField()));
            case FIXED -> r.fixedAmount();
            case FORMULA -> {
                Formula formula = compile(r.formula(), fields);
                Map<String, BigDecimal> sample = new HashMap<>();
                for (Field f : fields) {
                    if (NUMBER_TYPES.contains(f.type())) {
                        sample.put(variable(f.key()), BigDecimal.valueOf(number(values.get(f.key()))));
                    }
                }
                try {
                    yield formula.evaluate(FormulaVariables.sample(sample)).value().longValueExact();
                } catch (FormulaException | ArithmeticException e) {
                    throw new InvalidException("급여 연계 계산식을 계산하지 못했어요: " + e.getMessage());
                }
            }
        };
        if (amount < 0) {
            throw new InvalidException("급여 연계 금액이 음수예요: " + amount);
        }
        return amount;
    }

    /** 반영 월(귀속 급여 월). 마감된 달이면 부르는 쪽이 다음 열린 달로 넘긴다. */
    public static YearMonth month(Rule r, Map<String, Object> values, LocalDate approvedOn) {
        return switch (r.monthRule()) {
            case APPROVAL_MONTH -> YearMonth.from(approvedOn);
            case NEXT_MONTH -> YearMonth.from(approvedOn).plusMonths(1);
            case FIELD -> {
                Object v = values.get(r.monthField());
                try {
                    yield YearMonth.from(LocalDate.parse(String.valueOf(v)));
                } catch (DateTimeParseException e) {
                    throw new InvalidException("반영 월 칸(" + r.monthField() + ") 값이 날짜가 아니에요");
                }
            }
        };
    }

    /** 칸 키 → 계산식 변수 이름. */
    public static String variable(String fieldKey) {
        return FORMULA_PREFIX + fieldKey.toUpperCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- 내부

    /** 원 단위 식으로 컴파일하고, 변수가 모두 이 버전의 숫자·금액 칸인지 본다. 대문자로 같아지는 칸 키 둘은 거부. */
    private static Formula compile(String source, List<Field> fields) {
        if (source == null || source.isBlank()) {
            throw new InvalidException("계산식을 적어 주세요");
        }
        Map<String, Field> vars = new HashMap<>();
        for (Field f : fields) {
            if (NUMBER_TYPES.contains(f.type()) && vars.put(variable(f.key()), f) != null) {
                throw new InvalidException("계산식에서 대문자로 같아지는 칸 키가 둘 있어요: " + f.key());
            }
        }
        Formula formula;
        try {
            formula = Formula.compile(source, FormulaVariable.Unit.WON);
        } catch (FormulaException e) {
            throw new InvalidException("계산식 오류: " + e.getMessage());
        }
        for (String name : formula.variables()) {
            if (!vars.containsKey(name)) {
                throw new InvalidException("급여 연계 계산식에는 이 양식의 금액·숫자 칸(" + FORMULA_PREFIX
                        + "칸키)만 쓸 수 있어요: " + name);
            }
        }
        return formula;
    }

    private static long number(Object v) {
        if (v == null) {
            return 0;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw new InvalidException("금액 칸 값이 정수가 아니에요: " + v);
        }
    }

    private static void checkCode(String code) {
        if (code == null || !ITEM_CODE.matcher(code.strip()).matches()) {
            throw new InvalidException("급여항목 코드가 올바르지 않아요: " + code);
        }
    }

    private static boolean hasCondition(Field f) {
        return (f.showIf() != null && !f.showIf().isEmpty()) || (f.requiredIf() != null && !f.requiredIf().isEmpty());
    }

    private static Field find(List<Field> fields, String key) {
        if (key == null) {
            return null;
        }
        return fields.stream().filter(f -> f.key().equals(key)).findFirst().orElse(null);
    }
}
