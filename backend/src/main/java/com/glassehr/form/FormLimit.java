package com.glassehr.form;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.InvalidException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 양식별 신청 한도(#294). 복리후생 운영용 사내 규정 값(횟수·금액)으로, 법정 기준값이 아니다.
 * 기간은 신청일(Asia/Seoul) 기준이고, 진행 중·승인 신청서만 센다(반려·회수 제외).
 * DB·스프링에 기대지 않는 순수 로직이다.
 */
public final class FormLimit {

    private FormLimit() {
    }

    /** 한도 기간: 연(1/1~12/31)·반기(1~6월/7~12월)·월·재직 중 전체. */
    public enum Period {
        YEAR, HALF, MONTH, TENURE
    }

    /**
     * 한도 설정. maxCount·maxAmount 중 하나 이상. maxAmount 를 두면 amountField(금액 칸 키)가 있어야 한다.
     * perField 를 두면 사원 + 그 칸 값(예: 자녀 이름)마다 따로 센다. 생략 = 사원별.
     */
    public record Rule(Period period, Integer maxCount, Long maxAmount, String amountField, String perField) {
    }

    /** 사용량 한 묶음. perValue = 기준 칸 값(사원별이면 null). remaining* = 한도가 없으면 null. */
    public record Usage(String perValue, int count, long amount, Integer remainingCount, Long remainingAmount) {
    }

    static final Set<FieldType> PER_FIELD_TYPES = Set.of(FieldType.TEXT, FieldType.SELECT, FieldType.EMPLOYEE);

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
            throw new IllegalStateException("저장된 한도 설정을 읽지 못했어요", e);
        }
    }

    // ---------------------------------------------------------------- 검증

    /** 한도 설정 자체를 검증한다. 칸이 있는지는 {@link #checkFields}로 버전마다 본다. */
    public static void validate(Rule r) {
        if (r == null) {
            return;
        }
        if (r.maxCount() == null && r.maxAmount() == null) {
            throw new InvalidException("한도는 횟수나 금액 중 하나 이상 정해 주세요");
        }
        if (r.period() == null) {
            throw new InvalidException("한도 기간(연·반기·월·재직 중 전체)을 골라 주세요");
        }
        if (r.maxCount() != null && r.maxCount() < 1) {
            throw new InvalidException("횟수 한도는 1회 이상이어야 해요");
        }
        if (r.maxAmount() != null && r.maxAmount() < 1) {
            throw new InvalidException("금액 한도는 1원 이상이어야 해요");
        }
        if ((r.maxAmount() != null) != (r.amountField() != null && !r.amountField().isBlank())) {
            throw new InvalidException("금액 한도와 금액 칸은 함께 정해 주세요");
        }
        if (r.perField() != null && r.perField().isBlank()) {
            throw new InvalidException("기준 칸을 비워 둘 수 없어요. 사원별이면 생략해 주세요");
        }
    }

    /** 이 버전 칸에 한도가 가리키는 금액 칸(MONEY)·기준 칸(글·선택·사원)이 있는지. */
    public static void checkFields(Rule r, List<Field> fields) {
        if (r == null) {
            return;
        }
        if (r.amountField() != null) {
            Field f = find(fields, r.amountField());
            if (f == null || f.type() != FieldType.MONEY) {
                throw new InvalidException("금액 한도 칸(" + r.amountField() + ")이 양식의 금액 칸이 아니에요");
            }
        }
        if (r.perField() != null) {
            Field f = find(fields, r.perField());
            if (f == null || !PER_FIELD_TYPES.contains(f.type())) {
                throw new InvalidException("한도 기준 칸(" + r.perField() + ")은 양식의 한 줄 글·선택·사원 칸이어야 해요");
            }
        }
    }

    private static Field find(List<Field> fields, String key) {
        return fields.stream().filter(f -> f.key().equals(key)).findFirst().orElse(null);
    }

    // ---------------------------------------------------------------- 기간·사용량

    /** 기간 [from, to). TENURE 는 기간 제한이 없어 null 을 돌려준다(그 사원의 모든 신청서). */
    public static LocalDateTime[] range(Period p, LocalDate date) {
        return switch (p) {
            case YEAR -> span(date.withDayOfYear(1), date.withDayOfYear(1).plusYears(1));
            case HALF -> {
                LocalDate start = LocalDate.of(date.getYear(), date.getMonthValue() <= 6 ? 1 : 7, 1);
                yield span(start, start.plusMonths(6));
            }
            case MONTH -> span(date.withDayOfMonth(1), date.withDayOfMonth(1).plusMonths(1));
            case TENURE -> null;
        };
    }

    private static LocalDateTime[] span(LocalDate from, LocalDate to) {
        return new LocalDateTime[] {from.atStartOfDay(), to.atStartOfDay()};
    }

    /** 기준 칸 값(사원별이면 null). 값은 문자열로 맞춘다. */
    public static String perValue(Rule r, Map<String, Object> values) {
        if (r.perField() == null) {
            return null;
        }
        Object v = values.get(r.perField());
        return v == null ? null : String.valueOf(v).strip();
    }

    /** 금액 칸 값(없으면 0). 금액은 원 단위 정수다. */
    public static long amount(Rule r, Map<String, Object> values) {
        if (r.amountField() == null) {
            return 0;
        }
        Object v = values.get(r.amountField());
        return v instanceof Number n ? n.longValue() : 0;
    }

    /** 이미 센 신청서(진행 중·승인) 값들로 기준 칸 값별 사용량을 만든다. */
    public static List<Usage> usages(Rule r, List<Map<String, Object>> counted) {
        Map<String, long[]> sum = new LinkedHashMap<>();
        for (Map<String, Object> values : counted) {
            String key = Objects.toString(perValue(r, values), "");
            long[] s = sum.computeIfAbsent(key, k -> new long[2]);
            s[0]++;
            s[1] = Math.addExact(s[1], amount(r, values));
        }
        List<Usage> out = new ArrayList<>();
        sum.forEach((k, s) -> out.add(usage(r, r.perField() == null ? null : k, (int) s[0], s[1])));
        if (r.perField() == null && out.isEmpty()) {
            out.add(usage(r, null, 0, 0));
        }
        return out;
    }

    static Usage usage(Rule r, String perValue, int count, long amount) {
        Integer rc = r.maxCount() == null ? null : Math.max(0, r.maxCount() - count);
        Long ra = r.maxAmount() == null ? null : Math.max(0, r.maxAmount() - amount);
        return new Usage(perValue, count, amount, rc, ra);
    }

    /** 이번 신청을 더하면 한도를 넘는지. 넘으면 안내 문구, 아니면 null. */
    public static String exceeded(Rule r, Usage used, long thisAmount) {
        String who = r.perField() == null ? "" : "'" + used.perValue() + "' 기준 ";
        if (r.maxCount() != null && used.count() + 1 > r.maxCount()) {
            return who + periodLabel(r.period()) + " " + r.maxCount() + "회까지 신청할 수 있어요(진행 중·승인 "
                    + used.count() + "회)";
        }
        if (r.maxAmount() != null && Math.addExact(used.amount(), thisAmount) > r.maxAmount()) {
            return who + periodLabel(r.period()) + " " + r.maxAmount() + "원까지 신청할 수 있어요(남은 금액 "
                    + used.remainingAmount() + "원)";
        }
        return null;
    }

    static String periodLabel(Period p) {
        return switch (p) {
            case YEAR -> "연";
            case HALF -> "반기";
            case MONTH -> "월";
            case TENURE -> "재직 중";
        };
    }
}
