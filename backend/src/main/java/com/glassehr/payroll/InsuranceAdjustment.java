package com.glassehr.payroll;

import com.glassehr.payroll.PayCalcEngine.Warning;
import com.glassehr.payroll.PayCalcStore.InsuranceRow;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 공단이 확정한 금액만 전기한다. 분납 자격·회차·끝수나 퇴직 시 일괄 징수액을 추정하지 않는다. */
record InsuranceAdjustment(long id, long empId, String kind, String insurance, String payer,
        long amount, List<Payment> plan, long applied, int paidCount) {
    record Payment(YearMonth month, long amount, boolean included) {}
    record Posting(InsuranceAdjustment source, Payment payment) {}

    static List<Payment> parse(String text, long amount, YearMonth origin) {
        if (text == null || text.length() > 4000 || amount == 0) throw new IllegalArgumentException();
        List<Payment> result = new ArrayList<>();
        long total = 0;
        for (String part : text.split("[|]", -1)) {
            if (!part.matches("[0-9]{4}-[0-9]{2}:[N]?-?[1-9][0-9]{0,14}")) throw new IllegalArgumentException();
            YearMonth month = YearMonth.parse(part.substring(0, 7));
            boolean included = part.charAt(8) == 'N';
            long value = Long.parseLong(part.substring(included ? 9 : 8));
            if (month.isBefore(origin) || (!result.isEmpty() && !month.isAfter(result.get(result.size()-1).month()))
                    || Long.signum(value) != Long.signum(amount)) throw new IllegalArgumentException();
            total = Math.addExact(total, value);
            result.add(new Payment(month, value, included));
        }
        if (total != amount) throw new IllegalArgumentException();
        return List.copyOf(result);
    }

    static List<Posting> apply(List<InsuranceAdjustment> sources, YearMonth month, boolean retiring,
            boolean noticeMode, Map<String, long[]> notices, List<InsuranceRow> rows, List<Warning> warnings) {
        List<Posting> postings = new ArrayList<>();
        for (var source : sources) {
            var next = source.plan.get(source.paidCount);
            String code = source.insurance;
            boolean employee = source.payer.equals("EMPLOYEE");
            long remaining = source.amount - source.applied;
            if (month.equals(next.month)) {
                boolean inNotice = noticeMode && notices.containsKey(code);
                if (next.included && !inNotice) {
                    throw PayrollInputException.conflict("고지 포함 정산의 공단 고지 적용 여부를 확인해 주세요. 원본 #" + source.id);
                }
                long add = next.included ? 0 : next.amount;
                int index = 0;
                while (index < rows.size() && !rows.get(index).insurance().equals(code)) index++;
                var row = index < rows.size() ? rows.get(index)
                        : new InsuranceRow(source.empId, code, 0, 0, 0, 0, 0, false, "보험 정산");
                long deduction = employee ? add : 0;
                var updated = new InsuranceRow(source.empId, code, row.baseApplied(), row.premium(),
                        row.settleAmount() + deduction, row.employeeAmount() + deduction,
                        row.employerAmount() + (employee ? 0 : add), row.exempt(), row.basisText());
                if (index == rows.size()) rows.add(updated);
                else rows.set(index, updated);
                postings.add(new Posting(source, next));
                remaining -= next.amount;
            }
            if (remaining != 0 && (retiring || month.isAfter(next.month))) {
                warnings.add(new Warning(null, "ADJUST_BALANCE", (retiring ? "퇴직" : "기한 경과")
                        + " 미정산 #" + source.id + " " + code + (employee ? " 근로자 " : " 사업주 ")
                        + String.format(java.util.Locale.KOREA, "%,d원", remaining)));
            }
        }
        return postings;
    }
}
