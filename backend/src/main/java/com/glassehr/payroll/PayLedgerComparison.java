package com.glassehr.payroll;

import com.glassehr.payroll.PayLedgerService.Snapshot;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 현재 차수 − 비교 차수. 없는 쪽은 계산할 때만 0으로 보고 실제 0원과 구별한다. */
public record PayLedgerComparison(List<EmployeeDiff> rows, Amounts current, Amounts base, Amounts delta,
        boolean reconciled) {
    public record Amounts(long gross, long deduction, long net) {
        Amounts minus(Amounts other) {
            return new Amounts(gross - other.gross, deduction - other.deduction, net - other.net);
        }

        static Amounts sum(List<Amounts> values) {
            return new Amounts(values.stream().mapToLong(Amounts::gross).sum(),
                    values.stream().mapToLong(Amounts::deduction).sum(), values.stream().mapToLong(Amounts::net).sum());
        }
    }

    public record Person(String empNo, String empName, String deptName, Amounts amounts) {}
    public record ItemDiff(String kind, String itemCode, String currentName, String baseName, Long current,
            Long base, long delta) {}
    public record EmployeeDiff(long empId, Person current, Person base, Amounts delta, List<ItemDiff> items) {}
    private record Key(String kind, String code) {}

    private static Person person(Emp e) {
        return e == null ? null : new Person(e.empNo(), e.empName(), e.deptName(),
                new Amounts(e.gross(), e.deductionTotal(), e.net()));
    }

    private static Amounts amounts(Person p) {
        return p == null ? new Amounts(0, 0, 0) : p.amounts;
    }

    private static Map<Long, Person> people(Snapshot book) {
        return book.emps().stream().collect(Collectors.toMap(Emp::empId, PayLedgerComparison::person,
                (a, b) -> { throw new IllegalStateException("대장 사원 중복"); }, LinkedHashMap::new));
    }

    private static Map<Long, Map<Key, Line>> items(Snapshot book) {
        return book.lines().stream().filter(l -> !PayLedgerService.EMPLOYER.equals(l.kind()))
                .collect(Collectors.groupingBy(Line::empId, Collectors.toMap(l -> new Key(l.kind(), l.itemCode()),
                        Function.identity(), (a, b) -> new Line(a.empId(), a.kind(), a.itemCode(), a.itemName(),
                                a.amount() + b.amount(), null, null), LinkedHashMap::new)));
    }

    private static <K, V> LinkedHashSet<K> keys(Map<K, V> current, Map<K, V> base) {
        var keys = new LinkedHashSet<>(current.keySet());
        keys.addAll(base.keySet());
        return keys;
    }

    private static List<ItemDiff> differences(Map<Key, Line> current, Map<Key, Line> base) {
        return keys(current, base).stream().map(k -> {
            Line c = current.get(k), b = base.get(k);
            return new ItemDiff(k.kind, k.code, c == null ? null : c.itemName(), b == null ? null : b.itemName(),
                    c == null ? null : c.amount(), b == null ? null : b.amount(),
                    (c == null ? 0 : c.amount()) - (b == null ? 0 : b.amount()));
        }).toList();
    }

    private static Amounts totals(Snapshot book, Head head) {
        if (head != null) return new Amounts(head.grossTotal(), head.deductionTotal(), head.netTotal());
        long gross = book.emps().stream().mapToLong(Emp::gross).sum();
        long deduction = book.emps().stream().mapToLong(Emp::deductionTotal).sum();
        return new Amounts(gross, deduction, gross - deduction);
    }

    static PayLedgerComparison compare(Snapshot current, Head currentHead, Snapshot base, Head baseHead) {
        var now = people(current);
        var before = people(base);
        var currentItems = items(current);
        var baseItems = items(base);
        var rows = keys(now, before).stream().map(id -> new EmployeeDiff(id, now.get(id), before.get(id),
                amounts(now.get(id)).minus(amounts(before.get(id))),
                differences(currentItems.getOrDefault(id, Map.of()), baseItems.getOrDefault(id, Map.of())))).toList();
        Amounts c = totals(current, currentHead), b = totals(base, baseHead);
        Amounts delta = Amounts.sum(rows.stream().map(EmployeeDiff::delta).toList());
        boolean matches = delta.equals(c.minus(b)) && rows.stream().allMatch(row -> {
            long pay = row.items.stream().filter(i -> PayLedgerService.PAY.equals(i.kind)).mapToLong(ItemDiff::delta).sum();
            long ded = row.items.stream().filter(i -> PayLedgerService.DEDUCT.equals(i.kind)).mapToLong(ItemDiff::delta).sum();
            return row.delta.equals(new Amounts(pay, ded, pay - ded));
        });
        return new PayLedgerComparison(rows, c, b, delta, matches);
    }
}
