package com.glassehr.payroll;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.glassehr.payroll.PayCalcStore.DeductRow;
import com.glassehr.payroll.PayItemStore.Row;

/** #507 일반 공제만 조정한다. 세액·보험료와 회사 부담은 그대로 둔다. */
final class DeductionCarry {
    private DeductionCarry() {}

    record Debt(long empId, long sourceRun, String seq, LocalDate start, String code, String name,
            long balance, int number, int count, long scheduled) {}
    record Movement(Debt debt, long principal, long applied, int number) {}
    record Reduction(String code, long amount, int count) {}

    // 근로기준법 제43조 제1항: 법령·단체협약에 공제 근거가 있는 일반 공제만 담당자가 선택한다.
    static List<Reduction> defer(long shortage, List<PayCalcService.DeductView> lines, Map<String, Row> rules) {
        if (shortage <= 0) throw PayrollInputException.conflict("이월할 부족액이 없어요");
        var result = new ArrayList<Reduction>();
        var eligible = lines.stream().filter(d -> d.amount() > 0 && rules.containsKey(d.itemCode()))
                .sorted(Comparator.comparingInt((PayCalcService.DeductView d) -> rules.get(d.itemCode()).carryPriority())
                        .thenComparing(PayCalcService.DeductView::itemCode).reversed()).toList();
        for (var line : eligible) {
            var rule = rules.get(line.itemCode());
            if (rule.carryPriority() == 0) continue;
            long amount = Math.min(shortage, line.amount());
            result.add(new Reduction(line.itemCode(), amount, rule.carryCount()));
            shortage -= amount;
            if (shortage == 0) return result;
        }
        throw PayrollInputException.conflict("이월 가능한 일반 공제가 부족해요. 세금·보험료와 이월 불가 항목을 확인해 주세요");
    }

    // 당월 공제 후 남은 범위에서만 회수한다. 원 미만 끝수는 마지막 회차, 미회수분은 이후 차수로 남긴다.
    static List<DeductRow> recover(long available, List<DeductRow> current, List<Debt> prior,
            Map<String, Row> rules, Consumer<Movement> post) {
        if (prior.isEmpty()) return current;
        var lines = new LinkedHashMap<String, DeductRow>();
        current.forEach(d -> lines.put(d.itemCode(), d));
        var ordered = prior.stream().sorted(Comparator.comparingInt((Debt d) ->
                rules.containsKey(d.code()) ? rules.get(d.code()).carryPriority() : 0)
                .thenComparing(Debt::start).thenComparing(Debt::code)).toList();
        for (var d : ordered) {
            var rule = rules.get(d.code());
            long due = d.number() + 1 >= d.count() ? d.balance() : Math.min(d.scheduled(), d.balance());
            long paid = rule == null || rule.carryPriority() == 0 ? 0 : Math.min(Math.max(0, available), due);
            int number = paid == 0 ? d.number() : Math.min(d.count(), d.number() + 1);
            post.accept(new Movement(d, 0, paid, number));
            if (paid == 0) continue;
            available -= paid;
            var old = lines.getOrDefault(d.code(), new DeductRow(d.empId(), d.code(), d.name(), 0, "", List.of()));
            lines.put(d.code(), new DeductRow(d.empId(), d.code(), old.itemName(), old.amount() + paid,
                    "공제 이월 회수 " + d.start() + " " + number + "/" + d.count() + "회 " + String.format("%,d원 ", paid)
                            + old.basisText(), old.inputIds()));
        }
        return List.copyOf(lines.values());
    }
}
