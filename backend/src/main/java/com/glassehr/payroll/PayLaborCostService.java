package com.glassehr.payroll;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayLaborCostStore.CurrentOrg;
import com.glassehr.payroll.PayLaborCostStore.Head;
import com.glassehr.payroll.PayLaborCostStore.LedgerRow;
import com.glassehr.payroll.PayLaborCostStore.OpeningRow;
import com.glassehr.payroll.PayYearTotalService.Source;
import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기간·부서·직급별 인건비 통계(#516). 지급·공제·실지급·회사 부담(4대보험 사용자 부담)과 인건비(지급 + 회사 부담,
 * 급여대장 {@code Totals.laborCost} 와 같은 정의)를 귀속월 기간으로 모은다.
 * <ul>
 *   <li>대상: 확정 이후(CONFIRMED·PAID) 차수의 마지막 급여대장 확정본. 계산 중 차수·되돌려 이전 확정본은 넣지 않는다.</li>
 *   <li>조직 기준: 기본은 귀속월 당시(확정본에 복사한 부서·직급, V181 전 확정본의 직급은 '미기록'), 선택으로 현재 조직.</li>
 *   <li>출처: {@link PayYearTotalService.Source} 그대로. 우리 계산(INTERNAL)·외부 결과(EXTERNAL)는 확정본에서,
 *       기초 데이터(pay_opening_month)는 회사 부담·조직 기록이 없어 지급·공제만. 같은 사원·귀속월에 확정본이 있으면
 *       기초 데이터를 빼서 두 번 세지 않는다(가져오기·차수 생성이 겹침을 막지만 통계에서도 한 번 더 막는다).</li>
 *   <li>대사: 차수마다 통계로 모은 확정본 행 합계가 급여대장 확정본 머리 합계와 같은지 본다.</li>
 * </ul>
 * 금액은 원 단위 정수 합산만 한다(나눗셈·절사 없음). 법정 수치 없음. 법인은 세션에서만.
 */
@Service
public class PayLaborCostService {

    public enum Basis { PERIOD, CURRENT }

    public enum GroupBy { DEPT, GRADE, DEPT_GRADE }

    static final String UNKNOWN = "미기록";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");

    public record Amounts(int empCount, long gross, long deduction, long net, long employer, long laborCost) {
    }

    public record Row(Long deptId, String deptName, String gradeCode, String gradeName, Amounts amounts) {
    }

    public record SourceTotal(Source source, int records, Amounts amounts) {
    }

    public record RunCheck(long runId, int confirmNo, String payMonth, String runName, Amounts ledger,
            Amounts stats, boolean matched) {
    }

    public record Report(String fromMonth, String toMonth, Basis basis, GroupBy groupBy, List<Row> rows,
            Amounts total, List<SourceTotal> bySource, List<RunCheck> checks, boolean ledgerMatched,
            int skippedOpening, @JsonIgnore List<Long> empIds) {
    }

    private final PayLaborCostStore store;
    private final PayLedgerStore ledgerStore;

    public PayLaborCostService(PayLaborCostStore store, PayLedgerStore ledgerStore) {
        this.store = store;
        this.ledgerStore = ledgerStore;
    }

    @Transactional(readOnly = true)
    public Report report(AuthUser user, String from, String to, String basis, String groupBy) {
        YearMonth f = month(from, "시작 귀속월");
        YearMonth t = month(to, "끝 귀속월");
        if (f.isAfter(t)) {
            throw PayrollInputException.badRequest("시작 귀속월이 끝 귀속월보다 늦어요");
        }
        Basis b = parse(Basis.class, basis, Basis.PERIOD, "조직 기준");
        GroupBy g = parse(GroupBy.class, groupBy, GroupBy.DEPT, "묶음 기준");
        String enterCd = user.enterCd();
        String fm = f.format(YYYYMM), tm = t.format(YYYYMM);
        List<LedgerRow> ledger = store.ledgerRows(enterCd, fm, tm);
        List<Head> heads = store.heads(enterCd, fm, tm);
        List<OpeningRow> opening = store.openingRows(enterCd, fm, tm);
        Map<Long, CurrentOrg> current = b == Basis.CURRENT ? store.currentOrg(enterCd) : Map.of();
        Map<Long, String> deptNames = b == Basis.CURRENT
                ? ledgerStore.deptNames(enterCd, LocalDate.now(SEOUL)) : Map.of();
        return build(fm, tm, b, g, ledger, heads, opening, current, deptNames);
    }

    /** 집계 본체(DB 없이 테스트). */
    static Report build(String from, String to, Basis basis, GroupBy groupBy, List<LedgerRow> ledger,
            List<Head> heads, List<OpeningRow> opening, Map<Long, CurrentOrg> current, Map<Long, String> deptNames) {
        List<Fact> facts = new ArrayList<>();
        Set<String> confirmed = new HashSet<>();
        for (LedgerRow r : ledger) {
            confirmed.add(r.empId() + ":" + r.payMonth());
            Source s = PayRunService.EXTERNAL.equals(r.calcMode()) ? Source.EXTERNAL : Source.CALC;
            facts.add(new Fact(s, r.runId(), r.empId(), r.deptId(), r.deptName(), r.gradeCode(), r.gradeName(),
                    r.gross(), r.deduction(), r.net(), r.employer()));
        }
        int skipped = 0;
        for (OpeningRow o : opening) {
            if (confirmed.contains(o.empId() + ":" + o.payMonth())) {
                skipped++;
                continue;
            }
            facts.add(new Fact(Source.OPENING, null, o.empId(), null, null, null, null, o.gross(), o.deduction(),
                    o.gross() - o.deduction(), 0));
        }

        record Group(Long deptId, String gradeCode) {}
        Map<Group, Acc> groups = new LinkedHashMap<>();
        Map<Long, String> deptLabels = new HashMap<>();
        Map<String, String> gradeLabels = new HashMap<>();
        boolean dept = groupBy != GroupBy.GRADE, grade = groupBy != GroupBy.DEPT;
        Map<Source, Acc> sources = new LinkedHashMap<>();
        Map<Long, Acc> runs = new HashMap<>();
        Acc total = new Acc();
        for (Fact x : facts) {
            Long deptId = x.deptId;
            String deptName = x.deptName, gradeCode = x.gradeCode, gradeName = x.gradeName;
            if (basis == Basis.CURRENT) {
                CurrentOrg c = current.get(x.empId);
                deptId = c == null ? null : c.deptId();
                deptName = deptId == null ? null : deptNames.get(deptId);
                gradeCode = c == null ? null : c.gradeCode();
                gradeName = c == null ? null : c.gradeName();
            }
            // ledgerRows는 귀속월·차수 순이다. 같은 식별자는 마지막으로 기록된 이름을 표시한다.
            if (dept && deptId != null && deptName != null && !deptName.isBlank()) {
                deptLabels.put(deptId, deptName);
            }
            if (grade && gradeCode != null && gradeName != null && !gradeName.isBlank()) {
                gradeLabels.put(gradeCode, gradeName);
            }
            Group key = new Group(dept ? deptId : null, grade ? gradeCode : null);
            groups.computeIfAbsent(key, k -> new Acc()).add(x);
            sources.computeIfAbsent(x.source, k -> new Acc()).add(x);
            total.add(x);
            if (x.runId != null) {
                runs.computeIfAbsent(x.runId, k -> new Acc()).add(x);
            }
        }

        List<Row> rows = new ArrayList<>();
        groups.forEach((k, a) -> rows.add(new Row(k.deptId(),
                dept ? label(deptLabels.get(k.deptId()), k.deptId()) : null, k.gradeCode(),
                grade ? label(gradeLabels.get(k.gradeCode()), k.gradeCode()) : null, a.amounts())));
        rows.sort(Comparator.comparing((Row r) -> Objects.toString(r.deptName(), ""))
                .thenComparing(r -> Objects.toString(r.gradeName(), "")));
        List<SourceTotal> bySource = new ArrayList<>();
        for (Source s : Source.values()) {
            Acc a = sources.get(s);
            if (a != null) {
                bySource.add(new SourceTotal(s, a.records, a.amounts()));
            }
        }
        List<RunCheck> checks = new ArrayList<>();
        boolean allMatched = true;
        for (Head h : heads) {
            Amounts l = new Amounts(h.empCount(), h.gross(), h.deduction(), h.net(), h.employer(),
                    h.gross() + h.employer());
            Acc a = runs.get(h.runId());
            Amounts s = a == null ? new Acc().amounts() : a.amounts();
            boolean ok = l.equals(s);
            allMatched &= ok;
            checks.add(new RunCheck(h.runId(), h.confirmNo(), h.payMonth(), h.runName(), l, s, ok));
        }
        Set<Long> empIds = new LinkedHashSet<>();
        facts.forEach(x -> empIds.add(x.empId));
        return new Report(from, to, basis, groupBy, List.copyOf(rows), total.amounts(), List.copyOf(bySource),
                List.copyOf(checks), allMatched, skipped, List.copyOf(empIds));
    }

    /** 엑셀(xlsx) 한 시트: 묶음별 행, 합계, 출처별 합계. 비고 열은 글자. */
    static byte[] xlsx(Report r) throws IOException {
        return PayLedgerXlsx.render("인건비 통계", 3, (Consumer<List<String>> out) -> {
            out.accept(List.of("구분", "부서", "직급", "인원", "지급 합계", "공제 합계", "실지급", "회사 부담", "인건비", "비고"));
            String note = r.fromMonth() + "~" + r.toMonth() + (r.basis() == Basis.PERIOD ? " 귀속월 당시 조직" : " 현재 조직");
            for (Row row : r.rows()) {
                out.accept(line("묶음", Objects.toString(row.deptName(), ""), Objects.toString(row.gradeName(), ""),
                        row.amounts(), note));
            }
            out.accept(line("합계", "", "", r.total(), r.ledgerMatched() ? "급여대장 대사 일치" : "급여대장 대사 차이 있음"));
            for (SourceTotal s : r.bySource()) {
                out.accept(line("출처", sourceName(s.source()), "", s.amounts(),
                        s.source() == Source.OPENING ? "회사 부담·조직 기록 없음" : ""));
            }
        });
    }

    static String sourceName(Source s) {
        return switch (s) {
            case CALC -> "우리 계산";
            case EXTERNAL -> "외부 결과";
            case OPENING -> "기초 데이터";
        };
    }

    private static List<String> line(String kind, String dept, String grade, Amounts a, String note) {
        return List.of(kind, dept, grade, String.valueOf(a.empCount()), String.valueOf(a.gross()),
                String.valueOf(a.deduction()), String.valueOf(a.net()), String.valueOf(a.employer()),
                String.valueOf(a.laborCost()), note);
    }

    private static String label(String name, Object code) {
        if (name != null && !name.isBlank()) {
            return name;
        }
        return code == null ? UNKNOWN : String.valueOf(code);
    }

    private static YearMonth month(String v, String what) {
        if (v == null || v.isBlank()) {
            throw PayrollInputException.badRequest(what + "을 넣어 주세요");
        }
        try {
            return YearMonth.parse(v.strip());
        } catch (DateTimeParseException e) {
            throw PayrollInputException.badRequest(what + "은 YYYY-MM 형식으로 넣어 주세요");
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String v, E fallback, String what) {
        if (v == null || v.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, v.strip());
        } catch (IllegalArgumentException e) {
            throw PayrollInputException.badRequest(what + " 값이 올바르지 않아요");
        }
    }

    private record Fact(Source source, Long runId, long empId, Long deptId, String deptName, String gradeCode,
            String gradeName, long gross, long deduction, long net, long employer) {
    }

    private static final class Acc {
        private final Set<Long> emps = new HashSet<>();
        private int records;
        private long gross, deduction, net, employer;

        void add(Fact x) {
            emps.add(x.empId());
            records++;
            gross += x.gross();
            deduction += x.deduction();
            net += x.net();
            employer += x.employer();
        }

        Amounts amounts() {
            return new Amounts(emps.size(), gross, deduction, net, employer, gross + employer);
        }
    }
}
