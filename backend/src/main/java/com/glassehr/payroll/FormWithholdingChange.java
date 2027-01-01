package com.glassehr.payroll;

import com.glassehr.form.FormRequestApprovedEvent;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.Option;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.stereotype.Service;

/**
 * 공통 신청서로 원천징수 비율을 바꾼다(#512). 최종 승인 때 공제대상 가족 수 이력(pay_emp_tax_family)에 새 행을 한 번만 넣는다.
 * 가족 수·자녀 수는 적용 시작일에 유효한 행의 값을 그대로 옮기고 비율만 바꾼다.
 * <ul>
 *   <li>선택지: 적용 시작일의 legal_rate INCOME_TAX_WITHHOLDING_RATIO_* (소득세법 시행령 제194조제1항).</li>
 *   <li>적용: 급여 계산은 지급일에 유효한 행의 비율을 쓴다. 적용 시작일 전 지급분은 종전 비율, 이후 지급분은 신청 비율,
 *       새 신청이 없으면 전년도 비율을 그대로 쓴다(시행령 제194조제3항·제4항, 별지 제24호의2서식).
 *       정답: tests/legal-fixtures/payroll-withholding-change.csv.</li>
 *   <li>재변경: 같은 과세기간(1.1.~12.31., 소득세법 제5조제1항)에 이미 바꾼 적이 있으면 받지 않는다(시행령 제194조제3항).</li>
 *   <li>보류(2026-12-31 저장소 주인 답, PR #543): 신청일 당일 지급·희망월 우선순위·신청 취소는 공식 해석을 확인할 때까지
 *       구현하지 않는다. 그래서 적용 시작일은 신청일 다음 날 이후만 받고, 승인 후 취소는 막는다.</li>
 * </ul>
 */
@Service
public class FormWithholdingChange {
    static final String RATIO = "withholdingRatio";
    static final String FROM = "effectiveFrom";

    private final FormWithholdingStore requests;
    private final PayEmpInfoStore store;
    private final PayEmpInfoService info;
    private final IncomeTaxStore taxes;
    private final LegalRateService legalRates;
    private final FormAccountChange accounts;

    FormWithholdingChange(FormWithholdingStore requests, PayEmpInfoStore store, PayEmpInfoService info,
            IncomeTaxStore taxes, LegalRateService legalRates, FormAccountChange accounts) {
        this.requests = requests;
        this.store = store;
        this.info = info;
        this.taxes = taxes;
        this.legalRates = legalRates;
        this.accounts = accounts;
    }

    /** 기준일에 유효한 원천징수 비율 선택지(%). legal_rate 에 없으면 빈 목록. */
    List<Integer> options(LocalDate on) {
        TreeSet<Integer> out = new TreeSet<>();
        for (String key : taxes.ratioKeys()) {
            legalRates.findEffective(key, on).map(LegalRateRow::rateValue).ifPresent(v -> out.add(v.intValueExact()));
        }
        return List.copyOf(out);
    }

    List<Field> fields(LocalDate on) {
        List<Integer> ratios = options(on);
        if (ratios.isEmpty()) {
            throw PayrollInputException.conflict("양식 적용 시작일(" + on + ")에 유효한 원천징수 비율 법령 기준값이 없어요");
        }
        List<Option> opts = ratios.stream().map(r -> new Option(String.valueOf(r), r + "%")).toList();
        return List.of(
                new Field(RATIO, "원천징수 비율", FieldType.SELECT, true, null, null, null, opts, null, null, null),
                new Field(FROM, "적용 시작일", FieldType.DATE, true, null, null, null, null, null, null, null));
    }

    /** 제출 검사. today = 신청일. */
    void check(String enter, long emp, Map<String, Object> values, LocalDate today) {
        LocalDate from = date(values);
        if (!from.isAfter(today)) {
            throw PayrollInputException.badRequest("적용 시작일은 신청일(" + today + ") 다음 날 이후로 넣어 주세요");
        }
        valid(enter, emp, null, ratio(values), from);
    }

    void apply(FormRequestApprovedEvent event) {
        String enter = event.enterCd();
        long emp = event.empId();
        long id = event.requestId();
        if (requests.lock(enter, emp, id).appliedId() != null) return;
        info.lockForCreate(enter, emp);
        LocalDate requested = date(event.values());
        // 마감된 급여 월은 바꾸지 않는다: 다음 열린 달 1일부터 적용하고 신청서 제목에 안내를 붙인다.
        LocalDate from = accounts.openDate(enter, requested);
        int ratio = ratio(event.values());
        TaxFamily base = valid(enter, emp, id, ratio, from);
        TaxFamily created = info.createTaxFamily(enter, PayrollFormLink.ACTOR, emp,
                new TaxFamilyRequest(base.familyCount(), base.childCount(), ratio, from, null));
        requests.applied(enter, id, created.id(), from, !from.equals(requested));
    }

    void cancel() {
        throw PayrollInputException.conflict("원천징수 비율 변경 신청의 승인 취소는 공식 해석 확인 전이라 지원하지 않아요."
                + " 급여 담당자에게 문의해 주세요");
    }

    private TaxFamily valid(String enter, long emp, Long self, int ratio, LocalDate from) {
        if (!options(from).contains(ratio)) {
            throw PayrollInputException.badRequest("적용 시작일(" + from + ")에 고를 수 없는 원천징수 비율이에요");
        }
        List<LocalDate> changes = requests.appliedFroms(enter, emp, self);
        LocalDate last = changes.stream().filter(d -> !d.isAfter(from)).max(LocalDate::compareTo).orElse(null);
        boolean later = changes.stream().anyMatch(d -> d.isAfter(from));
        List<TaxFamily> history = store.taxFamilies(enter, emp);
        if (later || !changeAllowed(last, from) || ratioChangedInYear(history, from)) {
            throw PayrollInputException.conflict("같은 과세기간(" + from.getYear() + "년)에 이미 원천징수 비율을 바꿨어요."
                    + " 다음 해부터 다시 신청할 수 있어요");
        }
        return PayEmpInfoService.on(history, from).orElseThrow(
                () -> PayrollInputException.conflict("적용 시작일에 공제대상 가족 수 정보가 없어요. 급여 담당자에게 문의해 주세요"));
    }

    // 소득세법 시행령 제194조제3항: 급여 정보 직접 등록·가져오기도 포함한다. 조회 순서는 적용 시작일 오름차순이다.
    private static boolean ratioChangedInYear(List<TaxFamily> history, LocalDate from) {
        for (int i = 1; i < history.size(); i++) {
            TaxFamily row = history.get(i);
            if (!changeAllowed(row.effectiveFrom(), from)
                    && IncomeTaxCalculator.effectiveRatioPct(row.withholdingRatio())
                    != IncomeTaxCalculator.effectiveRatioPct(history.get(i - 1).withholdingRatio())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 소득세법 시행령 제194조제3항: 비율을 바꾼 과세기간에는 다시 바꾸지 못한다. 과세기간은 1.1.~12.31.(소득세법 제5조제1항).
     * lastChange = 직전 변경 적용일(없으면 null), from = 이번 적용 시작일.
     */
    static boolean changeAllowed(LocalDate lastChange, LocalDate from) {
        return lastChange == null || lastChange.getYear() != from.getYear();
    }

    private static int ratio(Map<String, Object> values) {
        try {
            return Integer.parseInt(String.valueOf(values.get(RATIO)));
        } catch (NumberFormatException e) {
            throw PayrollInputException.badRequest("원천징수 비율을 골라 주세요");
        }
    }

    private static LocalDate date(Map<String, Object> values) {
        try {
            return LocalDate.parse(String.valueOf(values.get(FROM)));
        } catch (DateTimeParseException e) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
    }
}
