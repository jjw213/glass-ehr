package com.glassehr.payroll;

import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import com.glassehr.payroll.InsuranceReportService.Key;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** #532 승인 서식의 적용기간은 시작 포함·종료 제외. 조건은 docs/legal-rate-seed-sources.md #503 참조. */
@Component
class InsuranceReportRules {
    record Assessment(String target, String required, LocalDate deadline, String note) {}
    record Form(String code, LocalDate from, LocalDate to, String fields) {}
    private final List<Form> forms;
    private final LegalRateService rates;
    private final InsuranceLeaveReportDeadline calendar;

    InsuranceReportRules(LegalRateService rates, InsuranceLeaveReportDeadline calendar) throws IOException {
        this.rates = rates;
        this.calendar = calendar;
        forms = new ClassPathResource("insurance-report-forms.csv").getContentAsString(StandardCharsets.UTF_8)
                .lines().skip(1).map(line -> {
                    String[] c = line.split(",", -1);
                    return new Form(c[0] + "_" + c[1], LocalDate.parse(c[2]),
                            c[3].isEmpty() ? null : LocalDate.parse(c[3]), c[4]);
                }).toList();
    }

    private static String code(Key key) {
        String prefix = switch (key.insurance()) {
            case "NATIONAL_PENSION" -> "NPS";
            case "HEALTH" -> "NHI";
            case "EMPLOYMENT" -> "EI";
            case "INDUSTRIAL_ACCIDENT" -> "IA";
            default -> throw new IllegalArgumentException();
        };
        return prefix + switch (key.kind()) {
            case "HIRE" -> "_ACQUIRE";
            case "RETIREMENT" -> "_LOSS";
            case "RETURN" -> "_RETURN";
            case "WAGE", "BASE" -> "_WAGE_CHANGE";
            default -> throw new IllegalArgumentException();
        };
    }

    // 인사 발령만으로 알 수 없는 사실은 담당자가 선택한다. 신고 여부·기한 자체는 입력받지 않는다.
    static Map<String, String> choices(Key key) {
        if ("LEAVE".equals(key.kind())) return Map.of();
        return switch (code(key)) {
            case "NPS_ACQUIRE" -> Map.of("NORMAL", "당연가입·재입사", "EXEMPT", "당연가입 제외·임의계속가입 없음");
            case "NHI_ACQUIRE" -> Map.of("NORMAL", "지역가입자 취득(근무 중 시작)", "EXEMPT", "적용 제외 일용근로자");
            case "EI_ACQUIRE" -> Map.of("NORMAL", "적용 근로자", "EXEMPT", "단시간 적용 제외", "EARLY", "조기 신고 요구");
            case "IA_ACQUIRE" -> Map.of("NORMAL", "상용근로자 별도 신고", "SHORT", "고용보험 적용 제외 단시간 계약직",
                    "DUPLICATE", "고용보험에 동일 사항 신고 완료");
            case "NPS_LOSS" -> Map.of("NORMAL", "사용관계 종료");
            case "NHI_LOSS" -> Map.of("NORMAL", "일반 퇴직", "DEATH", "사망에 따른 자격 상실");
            case "EI_LOSS" -> Map.of("NORMAL", "일반 이직", "EARLY", "조기 신고 요구");
            case "IA_LOSS" -> Map.of("NORMAL", "별도 신고", "DUPLICATE", "고용보험에 동일 사항 신고 완료");
            case "NPS_RETURN" -> Map.of("NORMAL", "납부예외 종료", "UNCHANGED", "계속 납부");
            case "NHI_RETURN" -> Map.of("NORMAL", "고지유예 해지·계속 근무·분납 신청", "UNCHANGED", "정상 고지 유지");
            case "EI_RETURN", "IA_RETURN" -> Map.of("NORMAL", "조기 복직과 동시에 신고한 종료일 변경(근무 중)",
                    "UNCHANGED", "신고한 종료일 그대로 복직");
            case "NPS_WAGE_CHANGE" -> Map.of("NORMAL", "근로자 동의·표시 금액이 실제 월 소득임을 확인");
            case "NHI_WAGE_CHANGE" -> Map.of("NORMAL", "보수월액 인상·인하 확인");
            default -> Map.of("NORMAL", "월평균보수 산정 후 보수 변경", "CONTRACT", "보수와 근로계약서 모두 변경");
        };
    }

    // 국민연금법 제12조 제1항 제3호, 건강보험법 제10조 제1항, 고용보험법 제14조·시행령 제7조,
    // 징수법 제16조의10 제4항. 고용보험 신고는 서식의 상실일과 달리 이직일 기준.
    static LocalDate occurred(Key key, LocalDate event, String fact) {
        if (!"RETIREMENT".equals(key.kind())) return event;
        return switch (key.insurance()) {
            case "NATIONAL_PENSION", "INDUSTRIAL_ACCIDENT" -> event.plusDays(1);
            case "HEALTH" -> "DEATH".equals(fact) ? event.plusDays(1) : event;
            default -> event;
        };
    }

    private Integer value(String item, LocalDate date, String unit) {
        return rates.findEffective(item, date).map(r -> {
            if (!unit.equals(r.unit())) throw new IllegalStateException("신고 기준 단위 오류 " + item);
            return r.rateValue().intValueExact();
        }).orElse(null);
    }

    private static Assessment unknown(String fields, String note) {
        return new Assessment("확인 필요", fields, null, note);
    }

    Assessment assess(String company, Key key, LocalDate day, String fact, Integer count, Long base, Long income) {
        String code = code(key);
        Form form = forms.stream().filter(f -> f.code.equals(code) && !day.isBefore(f.from)
                && (f.to == null || day.isBefore(f.to))).findFirst().orElse(null);
        if (form == null) return unknown(null, "승인 서식 적용기간 밖");
        String fields = form.fields;
        if (fact == null) return unknown(fields, "대상 조건");
        // 국민연금법 제8조·제91조, 건강보험법 제6조·시행규칙 제50조, 고용보험법 시행령 제3조,
        // 징수법 시행령 제19조의7 제7항 제6호. 종료일 변경이 없는 고용·산재 복직은 별도 신고 없음.
        if ("EXEMPT".equals(fact) || "UNCHANGED".equals(fact)) return new Assessment("비대상", null, null, null);
        if ("EARLY".equals(fact)) return new Assessment("의무", fields, null, "지체 없이 신고");
        if ("SHORT".equals(fact)) fields += "·계약종료연월";
        if ("CONTRACT".equals(fact)) fields += "·변경된 근로계약서 사본";
        if ("NHI_LOSS".equals(code) && !"DEATH".equals(fact)) return unknown(null, "일반 퇴직 사용자 기한 미확인");
        boolean optional = "SHORT".equals(fact) || "DUPLICATE".equals(fact);
        LocalDate end;
        if ("NPS_WAGE_CHANGE".equals(code)) {
            // 국민연금법 시행령 제9조 제5항·보건복지부고시 제2026-32호. 절댓값 비교, 원 단위 반올림 없음.
            var rate = rates.findEffective(code + "_MIN_PERCENT", day);
            if (rate.isEmpty()) return unknown(fields, "변동률 기준 미등록");
            if (base == null || base <= 0 || income == null) return unknown(fields, "기준소득월액·실제 월 소득");
            var threshold = BigDecimal.valueOf(base).multiply(rate.get().toRatio());
            return BigDecimal.valueOf(income).subtract(BigDecimal.valueOf(base)).abs().compareTo(threshold) >= 0
                    ? new Assessment("선택", fields, null, null) : new Assessment("비대상", null, null, null);
        } else if ("NHI_WAGE_CHANGE".equals(code)) {
            // 국민건강보험법 시행령 제36조 제2항·대통령령 제26743호 부칙 제1조. 구 서식 기간은 선택.
            if (form.to != null && form.to.equals(rates.firstEffectiveFrom(code + "_MIN_EMPLOYEES").orElse(null)))
                return new Assessment("선택", fields, null, null);
            Integer min = value(code + "_MIN_EMPLOYEES", day, LegalRateUnit.COUNT);
            if (min == null || count == null) return unknown(fields, min == null ? "인원 기준 미등록" : "상시근로자 수");
            if (count < min) return new Assessment("선택", fields, null, null);
            Integer cut = value(code + "_NEXT_MONTH_FROM_DAY", day, LegalRateUnit.COUNT);
            if (cut == null) return unknown(fields, "기한 기준 미등록");
            boolean next = day.getDayOfMonth() >= cut;
            Integer due = value(code + (next ? "_REPORT_NEXT_MONTH_DAY" : "_REPORT_CURRENT_MONTH_DAY"), day, LegalRateUnit.COUNT);
            if (due == null) return unknown(fields, "기한 기준 미등록");
            end = (next ? day.plusMonths(1) : day).withDayOfMonth(due);
        } else if (code.endsWith("_WAGE_CHANGE")) {
            // 징수법 시행령 제19조의3 제7항·시행규칙 제16조의3
            return new Assessment("선택", fields, null, null);
        } else if (code.startsWith("NHI_") || code.endsWith("_RETURN") && !code.startsWith("NPS_")) {
            // 건강보험법 제9·10조·시행규칙 제50조, 징수법 제16조의10 제5항, 민법 제157조.
            // 사망 다음 날 및 유예 종료 다음 날 0시만 초일 산입. 취득·조기 복직은 근무 중 발생 사례.
            Integer days = value(code + "_REPORT_DAYS", day, LegalRateUnit.DAYS);
            if (days == null) return unknown(fields, "기한 기준 미등록");
            end = day.plusDays(days - (code.equals("NHI_LOSS") || code.equals("NHI_RETURN") ? 1L : 0L));
        } else {
            // 국민연금법 시행규칙 제6·41조, 고용보험법 시행령 제7조, 징수법 제16조의10 제3·4·7항.
            if ("IA_LOSS".equals(code) && day.getDayOfMonth() == 1)
                return unknown(fields, "산재 월말 이직 기한 미확인");
            Integer due = value(code + "_REPORT_NEXT_MONTH_DAY", day, LegalRateUnit.COUNT);
            if (due == null) return unknown(fields, "기한 기준 미등록");
            end = InsuranceLeaveReportDeadline.nextMonthDay(day, due);
        }
        return new Assessment(optional ? "선택" : "의무", fields, calendar.adjust(company, end), null);
    }
}
