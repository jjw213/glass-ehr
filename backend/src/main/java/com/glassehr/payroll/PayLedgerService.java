package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayCalcStore.InsuranceRow;
import com.glassehr.payroll.PayCalcStore.ItemRow;
import com.glassehr.payroll.PayCalcStore.ResultRow;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PayLedgerStore.Work;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingMissingException;
import com.glassehr.tenant.EnterSettingService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여대장(#420, docs/payroll-design.md 4.5·8장): 차수별 사원 × 항목 표·합계·회사 부담 포함 인건비·지난 정기 차수와 차이,
 * 확정 전 점검(막는 것·경고), 확정 때 확정본 보관, CSV 내려받기 내용.
 * <ul>
 *   <li>확정(CONFIRMED)·지급(PAID) 차수는 확정본(pay_ledger_*)만 읽는다 — 그 뒤 사원 마스터·조직·항목 이름이 바뀌어도 그대로.</li>
 *   <li>확정 전에는 계산 결과(pay_result·pay_result_item·pay_result_insurance)와 지금 마스터로 만든다.</li>
 *   <li>공제 = 4대보험 근로자 부담(정산 포함) + 소득세 + 지방소득세. 실지급 = 지급 합계 − 공제 합계(설계 4.1 10단계).</li>
 *   <li>임금대장 기재사항: 근로기준법 제48조 제1항(임금대장 작성 의무, 이번 작업에서 원문 미확인 — 사업장별로 묶어 둔다),
 *       시행령 제27조 제1항 제1호~제10호(2026-12-27 law.go.kr 원문 확인, 시행령 시행 2026-12-08). 시행령 제27조
 *       제2항·제3항은 "적지 않을 수 있다"이므로 모두 적는다.</li>
 * </ul>
 * 금액은 원 정수 합산만 한다. 금액·계좌를 로그·오류 문구에 넣지 않는다.
 */
@Service
public class PayLedgerService {

    static final String PAY = "PAY";
    static final String DEDUCT = "DEDUCT";
    // 사용자 급여항목 코드(PayItemService.CODE)에 허용되지 않는 점으로 시스템 공제를 구분한다.
    private static final String SYSTEM_PREFIX = "SYS.";
    static final String EMPLOYER = "EMPLOYER";
    static final String BLOCK = "BLOCK";
    static final String WARN = "WARN";
    /** 최저임금 시간급(원) legal_rate 키. 값·항목 등록은 seed(법령 데이터 작업)가 한다. 없으면 점검하지 못함 경고. */
    static final String MINIMUM_WAGE_HOURLY = "MINIMUM_WAGE_HOURLY";
    private static final Set<String> CONFIRMED_STAGES = Set.of("CONFIRMED", "PAID");
    private static final int MAX_LISTED = 10;
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final PayRunStore runs;
    private final PayCalcStore calc;
    private final PayLedgerStore store;
    private final EmployeeRepository employees;
    private final PayEmpInfoStore empInfo;
    private final PayItemStore items;
    private final LegalRateService legalRates;
    private final EnterSettingService settings;

    private final PayExtStore external;

    public PayLedgerService(PayRunStore runs, PayCalcStore calc, PayLedgerStore store, EmployeeRepository employees,
            PayEmpInfoStore empInfo, PayItemStore items, LegalRateService legalRates, EnterSettingService settings, PayExtStore external) {
        this.external = external;
        this.runs = runs;
        this.calc = calc;
        this.store = store;
        this.employees = employees;
        this.empInfo = empInfo;
        this.items = items;
        this.legalRates = legalRates;
        this.settings = settings;
    }

    /** 표의 열(항목). */
    public record Column(String kind, String itemCode, String itemName) {
    }

    public record LineView(String kind, String itemCode, String itemName, long amount, Long quantity, String basis) {
    }

    /** 사원 한 줄. prevGross·prevNet 은 지난 정기 차수 확정본 값(없으면 null). */
    public record Row(long empId, String empNo, String empName, java.time.LocalDate birthDate,
            java.time.LocalDate hireDate, java.time.LocalDate retireDate, String siteCode, String siteName,
            Long deptId, String deptName, String jobDesc, Integer workDays, Long workMinutes, Long overtimeMin,
            Long nightMin, Long holidayMin, long gross, long taxable, long nontax, long deductionTotal, long net,
            long employerAmount, Long prevGross, Long prevNet, List<LineView> lines) {
    }

    public record ColumnTotal(String kind, String itemCode, String itemName, long amount) {
    }

    /** 합계. laborCost = 지급 합계 + 회사 부담(인건비). */
    public record Totals(int empCount, long gross, long deduction, long net, long employer, long laborCost,
            Long prevGross, Long prevNet, List<ColumnTotal> columns) {
    }

    public record Check(String code, String level, String message) {
    }

    public record Ledger(long runId, String payMonth, String runKind, String runName, LocalDate payDate, String stage,
            boolean confirmed, Integer confirmNo, LocalDateTime confirmedAt, String confirmedBy, Long prevRunId,
            String prevPayMonth, List<Column> columns, List<Row> rows, Totals totals, List<Check> checks) {
    }

    // ---- 조회 ----

    /**
     * 급여대장. deptId·empId 가 있으면 그 행만 보이고 합계도 그 행으로 낸다. 컨트롤러가 보인 사원마다 조회 로그를 남긴다.
     */
    @Transactional(readOnly = true)
    public Ledger ledger(AuthUser user, long runId, Long deptId, Long empId) {
        return ledger(user, runId, deptId, empId, false);
    }

    static boolean finalStage(Run run) {
        return CONFIRMED_STAGES.contains(run.stage());
    }

    @Transactional(readOnly = true)
    public Ledger ledger(AuthUser user, long runId, Long deptId, Long empId, boolean archiveOnly) {
        return build(user.enterCd(), findRun(user.enterCd(), runId), deptId, empId, archiveOnly);
    }

    private Run findRun(String enterCd, long id) {
        return runs.find(enterCd, id).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
    }

    @Transactional(readOnly = true)
    public List<PayLedgerStore.Choice> choices(AuthUser user, long id, boolean archiveOnly) {
        String cd = user.enterCd();
        Run run = findRun(cd, id);
        if (archiveOnly) confirmedHead(cd, run, true);
        return store.choices(cd, id);
    }

    @Transactional(readOnly = true)
    public PayLedgerComparison compare(AuthUser user, long id, long baseId, boolean archiveOnly) {
        String cd = user.enterCd();
        Run run = findRun(cd, id);
        if (id == baseId) throw PayrollInputException.badRequest("다른 비교 차수를 선택해 주세요");
        Run base = findRun(cd, baseId);
        Head baseHead = confirmedHead(cd, base, true).orElseThrow();
        Optional<Head> current = confirmedHead(cd, run, archiveOnly || finalStage(run));
        return PayLedgerComparison.compare(current.map(h -> snapshot(cd, h)).orElseGet(() -> live(cd, run)),
                current.orElse(null), snapshot(cd, baseHead), baseHead);
    }

    // ---- 확정 ----

    /**
     * 차수가 CALCULATED → CONFIRMED 로 바뀌기 직전(같은 트랜잭션, 차수 잠금 뒤)에 부른다. 막는 점검이 있으면 409 로 거부하고,
     * 없으면 지금 대장 값을 확정본으로 넣는다. 되돌렸다가 다시 확정하면 새 확정 번호로 넣고 앞 확정본은 남긴다.
     */
    public void confirm(String enterCd, Run run, String actor) {
        Snapshot s = live(enterCd, run);
        List<Check> blocks = checks(enterCd, run, s).stream().filter(c -> BLOCK.equals(c.level())).toList();
        if (!blocks.isEmpty()) {
            throw PayrollInputException.conflict("확정 전 점검에서 막는 항목이 있어 확정할 수 없어요: "
                    + blocks.stream().map(Check::message).collect(Collectors.joining(" / ")));
        }
        long gross = s.emps.stream().mapToLong(Emp::gross).sum();
        long deduction = s.emps.stream().mapToLong(Emp::deductionTotal).sum();
        long employer = s.emps.stream().mapToLong(Emp::employerAmount).sum();
        Head head = new Head(run.runId(), store.nextConfirmNo(enterCd, run.runId()),
                run.payMonth().format(PayRunStore.YYYYMM), run.runKind(), run.runName(), run.payDate(),
                s.calcVersion, s.emps.size(), gross, deduction, gross - deduction, employer, actor, null);
        store.insert(enterCd, head, s.emps, s.lines);
    }

    /** 한 번이라도 확정본을 남긴 차수인가(차수 삭제 거부용). */
    public boolean everConfirmed(String enterCd, long runId) {
        return store.exists(enterCd, runId);
    }

    // ---- 내부: 대장 만들기 ----

    /** 확정본 또는 계산 결과로 만든 사원·줄 묶음. */
    record Snapshot(long calcVersion, List<Emp> emps, List<Line> lines, Map<Long, Target> targets,
            int targetCount) {
    }

    private Optional<Head> confirmedHead(String enterCd, Run run, boolean required) {
        Optional<Head> head = CONFIRMED_STAGES.contains(run.stage()) ? store.latest(enterCd, run.runId())
                : Optional.empty();
        if (required && head.isEmpty()) {
            throw PayrollInputException.notFound("확정 급여대장을 찾을 수 없어요");
        }
        return head;
    }

    private Snapshot snapshot(String cd, Head h) {
        return new Snapshot(h.calcVersion(), store.emps(cd, h.runId(), h.confirmNo()),
                store.lines(cd, h.runId(), h.confirmNo()), Map.of(), h.empCount());
    }

    private Ledger build(String enterCd, Run run, Long deptId, Long empId, boolean archiveOnly) {
        Optional<Head> head = confirmedHead(enterCd, run, archiveOnly);
        Snapshot s = head.map(h -> snapshot(enterCd, h)).orElseGet(() -> live(enterCd, run));
        // 지난 정기 차수(확정본) — 사원별 지급 합계·실지급.
        Optional<Long> prevId = store.previousRegular(enterCd, run.payMonth().format(PayRunStore.YYYYMM));
        Optional<Head> prevHead = prevId.flatMap(id -> store.latest(enterCd, id));
        Map<Long, Emp> prev = prevHead.map(h -> store.emps(enterCd, h.runId(), h.confirmNo()).stream()
                .collect(Collectors.toMap(Emp::empId, Function.identity(), (a, b) -> a))).orElse(Map.of());

        Map<Long, List<LineView>> byEmp = new LinkedHashMap<>();
        Map<String, Column> columns = new LinkedHashMap<>();
        for (Line l : s.lines) {
            byEmp.computeIfAbsent(l.empId(), k -> new ArrayList<>()).add(new LineView(l.kind(), l.itemCode(),
                    l.itemName(), l.amount(), l.quantity(), l.basis()));
            columns.putIfAbsent(l.kind() + ":" + l.itemCode(), new Column(l.kind(), l.itemCode(), l.itemName()));
        }
        List<Row> rows = new ArrayList<>();
        for (Emp e : s.emps) {
            if ((deptId != null && !deptId.equals(e.deptId())) || (empId != null && empId != e.empId())) {
                continue;
            }
            Emp p = prev.get(e.empId());
            rows.add(new Row(e.empId(), e.empNo(), e.empName(), e.birthDate(), e.hireDate(), e.retireDate(),
                    e.siteCode(), e.siteName(), e.deptId(), e.deptName(), e.jobDesc(), e.workDays(), e.workMinutes(),
                    e.overtimeMin(), e.nightMin(), e.holidayMin(), e.gross(), e.taxable(), e.nontax(),
                    e.deductionTotal(), e.net(), e.employerAmount(), p == null ? null : p.gross(),
                    p == null ? null : p.net(), byEmp.getOrDefault(e.empId(), List.of())));
        }
        List<Column> cols = sortColumns(columns.values());
        List<ColumnTotal> colTotals = cols.stream().map(c -> new ColumnTotal(c.kind(), c.itemCode(), c.itemName(),
                rows.stream().flatMap(r -> r.lines().stream())
                        .filter(l -> l.kind().equals(c.kind()) && l.itemCode().equals(c.itemCode()))
                        .mapToLong(LineView::amount).sum())).toList();
        long gross = rows.stream().mapToLong(Row::gross).sum();
        long deduction = rows.stream().mapToLong(Row::deductionTotal).sum();
        long employer = rows.stream().mapToLong(Row::employerAmount).sum();
        Long prevGross = prevHead.isEmpty() ? null : rows.stream().map(Row::prevGross).filter(Objects::nonNull)
                .mapToLong(Long::longValue).sum();
        Long prevNet = prevHead.isEmpty() ? null : rows.stream().map(Row::prevNet).filter(Objects::nonNull)
                .mapToLong(Long::longValue).sum();
        Totals totals = new Totals(rows.size(), gross, deduction, gross - deduction, employer, gross + employer,
                prevGross, prevNet, colTotals);
        // 점검은 차수 전체에 적용하되 필터 조회에서는 조회 로그 밖의 사원을 식별할 수 없게 한다.
        List<Check> checks = head.isPresent() ? List.of()
                : checks(enterCd, run, s, prev, deptId != null || empId != null);
        return new Ledger(run.runId(), run.payMonth().format(PayRunStore.YYYYMM), run.runKind(), run.runName(),
                run.payDate(), run.stage(), head.isPresent(), head.map(Head::confirmNo).orElse(null),
                head.map(Head::confirmedAt).orElse(null), head.map(Head::confirmedBy).orElse(null),
                prevHead.map(Head::runId).orElse(null), prevHead.map(Head::payMonth).orElse(null), cols, rows,
                totals, checks);
    }

    /** 지급 → 공제 → 회사 부담 순, 같은 종류 안에서는 처음 나온 순서. */
    private static List<Column> sortColumns(java.util.Collection<Column> cols) {
        List<Column> out = new ArrayList<>();
        for (String kind : List.of(PAY, DEDUCT, EMPLOYER)) {
            cols.stream().filter(c -> c.kind().equals(kind)).forEach(out::add);
        }
        return out;
    }

    /** 계산 결과 + 지금 마스터(이름·부서·사업장·업무·근태 확정본)로 대장 값을 만든다. */
    Snapshot live(String enterCd, Run run) {
        List<ResultRow> results = calc.results(enterCd, run.runId());
        Map<Long, List<ItemRow>> itemRows = calc.items(enterCd, run.runId()).stream()
                .collect(Collectors.groupingBy(ItemRow::empId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, List<PayCalcStore.DeductRow>> deductions = calc.deductions(enterCd, run.runId()).stream()
                .collect(Collectors.groupingBy(PayCalcStore.DeductRow::empId));
        Map<Long, List<InsuranceRow>> insRows = calc.insurances(enterCd, run.runId()).stream()
                .collect(Collectors.groupingBy(InsuranceRow::empId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, Employee> emps = employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                .collect(Collectors.toMap(Employee::getEmpId, Function.identity(), (a, b) -> a));
        // 부서명 기준일: 귀속월 말일(귀속월이 없으면 지급일) — #492
        LocalDate deptDay = run.payMonth() != null ? run.payMonth().atEndOfMonth() : run.payDate();
        Map<Long, String> depts = results.isEmpty() ? Map.of() : store.deptNames(enterCd, deptDay);
        Map<String, String> sites = results.isEmpty() ? Map.of() : store.siteNames(enterCd);
        boolean imported = PayRunService.EXTERNAL.equals(run.calcMode());
        Long batch = imported ? runs.externalBatch(enterCd, run.runId()) : null;
        var statements = batch == null ? Map.<Long, PayExtStore.Statement>of()
                : external.statements(enterCd, run.runId(), batch);
        Map<Long, Work> work = results.isEmpty() || imported ? Map.of()
                : store.work(enterCd, run.payMonth().format(PayRunStore.YYYYMM));
        List<Target> targetList = runs.targets(enterCd, run.runId());
        Map<Long, Target> targets = targetList.stream()
                .collect(Collectors.toMap(Target::empId, Function.identity(), (a, b) -> a));

        List<Emp> out = new ArrayList<>();
        List<Line> lines = new ArrayList<>();
        long version = 0;
        for (ResultRow r : results) {
            version = Math.max(version, r.calcVersion());
            Employee e = emps.get(r.empId());
            List<Line> mine = new ArrayList<>();
            for (ItemRow i : itemRows.getOrDefault(r.empId(), List.of())) {
                mine.add(new Line(r.empId(), PAY, i.itemCode(), i.itemName(), i.amount(), i.quantity(),
                        i.basisText(), i.nontax()));
            }
            for (PayCalcStore.DeductRow d : deductions.getOrDefault(r.empId(), List.of())) {
                mine.add(new Line(r.empId(), DEDUCT, d.itemCode(), d.itemName(), d.amount(), null, d.basisText()));
            }
            long employer = 0;
            List<InsuranceRow> ins = insRows.getOrDefault(r.empId(), List.of());
            for (InsuranceRow i : ins) {
                mine.add(new Line(r.empId(), DEDUCT, SYSTEM_PREFIX + i.insurance(), insuranceLabel(i.insurance()),
                        i.employeeAmount(), null, i.basisText()));
            }
            if (r.incomeTax() != null) {
                mine.add(new Line(r.empId(), DEDUCT, SYSTEM_PREFIX + "INCOME_TAX", "소득세", r.incomeTax(), null, r.taxBasis()));
            }
            if (r.localTax() != null) {
                // 지방소득세 = 소득세 × 지방세법 요율(계산은 IncomeTaxCalculator, 근거는 tax_basis 문구).
                mine.add(new Line(r.empId(), DEDUCT, SYSTEM_PREFIX + "LOCAL_TAX", "지방소득세", r.localTax(), null, r.taxBasis()));
            }
            for (InsuranceRow i : ins) {
                if (i.employerAmount() != 0) {
                    mine.add(new Line(r.empId(), EMPLOYER, i.insurance(), insuranceLabel(i.insurance()) + " 회사 부담",
                            i.employerAmount(), null, i.basisText()));
                    employer += i.employerAmount();
                }
            }
            long deduction = mine.stream().filter(l -> DEDUCT.equals(l.kind())).mapToLong(Line::amount).sum();
            var data = statements.get(r.empId());
            if (imported && (data == null || !data.matches(r.gross(), deduction))) {
                throw PayrollInputException.conflict("외부 묶음과 급여대장 합계가 맞지 않아요");
            }
            Work w = data == null ? work.get(r.empId())
                    : new Work(data.days(), data.minutes(), data.overtime(), data.night(), data.holiday());
            Long dept = e == null ? null : e.getCurrentDeptId();
            String site = e == null ? null : e.getSiteCode();
            out.add(new Emp(r.empId(), e == null ? String.valueOf(r.empId()) : e.getEmpNo(),
                    e == null ? "(사원 없음)" : e.getName(), e == null ? null : e.getBirthDate(),
                    e == null ? null : e.getHireDate(), e == null ? null : e.getRetireDate(), site,
                    site == null ? null : sites.get(site), dept, dept == null ? null : depts.get(dept),
                    e == null ? null : e.getJobDescription(), w == null ? null : w.workDays(),
                    w == null ? null : w.workMinutes(), w == null ? null : w.overtimeMin(),
                    w == null ? null : w.nightMin(), w == null ? null : w.holidayMin(), r.gross(), r.taxable(),
                    r.nontax(), deduction, r.gross() - deduction, employer));
            lines.addAll(mine);
        }
        out.sort(java.util.Comparator.comparing(Emp::empNo));
        return new Snapshot(version, out, lines, targets, targetList.size());
    }

    private static String insuranceLabel(String code) {
        for (SocialInsuranceCalculator.Kind k : SocialInsuranceCalculator.Kind.values()) {
            if (k.name().equals(code)) {
                return k.label();
            }
        }
        return "INDUSTRIAL_ACCIDENT".equals(code) ? "산재보험" : code;
    }

    // ---- 내부: 점검 ----

    private List<Check> checks(String enterCd, Run run, Snapshot s) {
        Optional<Long> prevId = store.previousRegular(enterCd, run.payMonth().format(PayRunStore.YYYYMM));
        Map<Long, Emp> prev = prevId.flatMap(id -> store.latest(enterCd, id))
                .map(h -> store.emps(enterCd, h.runId(), h.confirmNo()).stream()
                        .collect(Collectors.toMap(Emp::empId, Function.identity(), (a, b) -> a)))
                .orElse(Map.of());
        // 확정 거부 응답은 사원별 조회 로그가 남지 않으므로 인원수만 공개한다.
        return checks(enterCd, run, s, prev, true);
    }

    /**
     * 확정 전 점검. 막는 것(BLOCK): 계산 결과 없음·대상자 일부 누락, 실지급 0 미만, 계산 근거(출처) 없는 지급 항목 —
     * 외부 묶음은 출처가 고정되므로 계산방법 누락은 명세서 공개 전까지 경고한다.
     * 경고(WARN): 최저임금 미달 의심, 지급일에 유효한 계좌 없음(현금 지급도 있어 막지 않음), 지난 정기 차수보다 크게 다름
     * (법인 설정 PAY_LEDGER_DIFF_PCT), 계산 경고가 남은 사원.
     */
    private List<Check> checks(String enterCd, Run run, Snapshot s, Map<Long, Emp> prev, boolean countsOnly) {
        List<Check> out = new ArrayList<>();
        if (!"CALCULATED".equals(run.stage()) && !CONFIRMED_STAGES.contains(run.stage())) {
            out.add(new Check("NOT_CALCULATED", BLOCK, "차수가 아직 계산(CALCULATED) 단계가 아니에요"));
        }
        if (s.emps.isEmpty()) {
            out.add(new Check("NO_RESULT", BLOCK, "계산 결과가 없어요. 먼저 계산해 주세요"));
            return out;
        }
        Set<Long> calculated = s.emps.stream().map(Emp::empId).collect(Collectors.toSet());
        List<Long> missing = s.targets.keySet().stream().filter(id -> !calculated.contains(id)).toList();
        if (!missing.isEmpty()) {
            out.add(new Check("TARGET_NOT_CALCULATED", BLOCK, "계산 결과가 없는 대상자가 " + missing.size()
                    + "명 있어요. 다시 계산해 주세요"));
        }
        Map<Long, Emp> byId = s.emps.stream().collect(Collectors.toMap(Emp::empId, Function.identity()));
        List<Emp> negative = s.emps.stream().filter(e -> e.net() < 0).toList();
        if (!negative.isEmpty()) {
            out.add(new Check("NEGATIVE_NET", BLOCK, "실지급이 0 미만인 사원: " + names(negative, countsOnly)));
        }
        List<Emp> noSource = s.lines.stream()
                .filter(l -> PAY.equals(l.kind()) && l.amount() != 0 && (l.basis() == null || l.basis().isBlank()))
                .map(l -> byId.get(l.empId())).filter(Objects::nonNull).distinct().toList();
        if (!noSource.isEmpty()) {
            out.add(new Check("NO_SOURCE", PayRunService.EXTERNAL.equals(run.calcMode()) ? WARN : BLOCK, "계산 근거가 없는 지급 항목이 있는 사원: " + names(noSource, countsOnly)));
        }
        minimumWage(enterCd, run, s, countsOnly).ifPresent(out::add);
        Set<Long> withAccount = empInfo.accounts(enterCd, null).stream().filter(a -> a.covers(run.payDate()))
                .map(PayEmpInfoStore.Account::empId).collect(Collectors.toSet());
        List<Emp> noAccount = s.emps.stream().filter(e -> !withAccount.contains(e.empId()) && e.net() > 0).toList();
        if (!noAccount.isEmpty()) {
            out.add(new Check("NO_ACCOUNT", WARN, "지급일에 유효한 지급 계좌가 없는 사원: " + names(noAccount, countsOnly)));
        }
        diff(enterCd, run, s, prev, countsOnly).ifPresent(out::add);
        int warned = (int) calc.warnings(enterCd, run.runId()).stream()
                .filter(w -> !"ITEM_EXCLUDED".equals(w.warnCode())).map(PayCalcStore.WarningRow::empId)
                .distinct().count();
        if (warned > 0) {
            out.add(new Check("CALC_WARNING", WARN, "계산 경고가 남은 사원이 " + warned + "명 있어요(계산 결과 탭)"));
        }
        return out;
    }

    /**
     * 지난 정기 차수(확정본)와 지급 합계 차이가 법인 설정 비율(%)을 넘는 사원. 지난 차수에 없던 사원·지난 지급 0 은 비교하지
     * 않는다. 비율 = |이번 − 지난| × 100 ÷ 지난(BigDecimal, 비교만 하므로 원 단위 처리 없음).
     */
    private Optional<Check> diff(String enterCd, Run run, Snapshot s, Map<Long, Emp> prev, boolean countsOnly) {
        if (prev.isEmpty()) {
            return Optional.empty();
        }
        int pct;
        try {
            pct = settings.value(enterCd, EnterSettingKey.PAY_LEDGER_DIFF_PCT, run.payDate());
        } catch (EnterSettingMissingException e) {
            return Optional.empty();
        }
        BigDecimal limit = BigDecimal.valueOf(pct);
        List<Emp> big = s.emps.stream().filter(e -> {
            Emp p = prev.get(e.empId());
            if (p == null || p.gross() <= 0) {
                return false;
            }
            BigDecimal ratio = BigDecimal.valueOf(Math.abs(e.gross() - p.gross())).multiply(HUNDRED)
                    .divide(BigDecimal.valueOf(p.gross()), 4, RoundingMode.HALF_UP);
            return ratio.compareTo(limit) > 0;
        }).toList();
        return big.isEmpty() ? Optional.empty() : Optional.of(new Check("BIG_DIFF", WARN,
                "지난 정기 차수보다 지급 합계가 " + pct + "% 넘게 다른 사원: " + names(big, countsOnly)));
    }

    /**
     * 최저임금 미달 의심(설계 4.1: 실패가 아니라 경고). 최저임금 산입 범위(최저임금법)는 원문 확인 뒤 별도 이슈라, 여기서는
     * 통상임금 항목(pay_item.ordinary_wage) 지급액만으로 시간급을 내어 최저임금 시간급과 비교한다 — 산입 임금보다 작거나
     * 같은 값이라 "의심"으로만 알린다.
     * 최저임금법 제10조제1항·제2항: 고시된 최저임금은 다음 연도 1월 1일부터 효력이 생긴다. 지급일이 아니라 근로한 달(귀속월)
     * 말일에 효력 있는 legal_rate MINIMUM_WAGE_HOURLY 를 쓴다(12월분을 1월에 지급해도 12월 금액과 비교).
     * 시간급 = 통상임금 항목 합계 × 60 ÷ 월 기준시간(분, 법인 설정 PAY_MONTHLY_STD_MINUTES, 근로기준법 시행령 제6조 제2항
     * 제4호). 월 중 입·퇴사·휴직자는 일할 금액이라 비교하지 않는다.
     */
    private Optional<Check> minimumWage(String enterCd, Run run, Snapshot s, boolean countsOnly) {
        LocalDate day = run.payMonth().atEndOfMonth();
        Optional<BigDecimal> min = legalRates.findEffective(MINIMUM_WAGE_HOURLY, day)
                .map(r -> r.rateValue());
        Integer std;
        try {
            std = settings.value(enterCd, EnterSettingKey.PAY_MONTHLY_STD_MINUTES, day);
        } catch (EnterSettingMissingException e) {
            std = null;
        }
        if (min.isEmpty() || std == null || std <= 0) {
            return Optional.of(new Check("MIN_WAGE_UNCHECKED", WARN, min.isEmpty()
                    ? "귀속월 말일의 최저임금 기준값이 없어 최저임금 미달을 점검하지 못했어요"
                    : "통상임금 산정 월 기준시간(회사 설정)이 없어 최저임금 미달을 점검하지 못했어요"));
        }
        Set<String> ordinary = items.list(enterCd).stream()
                .filter(r -> PayItemService.PAY.equals(r.itemKind()) && r.covers(day) && r.ordinaryWage())
                .map(PayItemStore.Row::itemCode).collect(Collectors.toSet());
        BigDecimal minutes = BigDecimal.valueOf(std);
        Map<Long, Long> ordinarySum = s.lines.stream()
                .filter(l -> PAY.equals(l.kind()) && ordinary.contains(l.itemCode()))
                .collect(Collectors.groupingBy(Line::empId, Collectors.summingLong(Line::amount)));
        List<Emp> low = s.emps.stream().filter(e -> {
            Target t = s.targets.get(e.empId());
            if (t != null && (t.joined() || t.retired() || t.onLeave())) {
                return false;
            }
            BigDecimal hourly = BigDecimal.valueOf(ordinarySum.getOrDefault(e.empId(), 0L)).multiply(SIXTY)
                    .divide(minutes, 4, RoundingMode.DOWN);
            return hourly.compareTo(min.get()) < 0;
        }).toList();
        return low.isEmpty() ? Optional.empty() : Optional.of(new Check("MIN_WAGE", WARN,
                "최저임금 미달이 의심되는 사원(통상임금 항목 기준): " + names(low, countsOnly)));
    }

    private static String names(List<Emp> list, boolean countsOnly) {
        if (countsOnly) {
            return "전체 차수 중 " + list.size() + "명";
        }
        String head = list.stream().limit(MAX_LISTED).map(e -> e.empNo() + " " + e.empName())
                .collect(Collectors.joining(", "));
        return list.size() > MAX_LISTED ? head + " 외 " + (list.size() - MAX_LISTED) + "명" : head;
    }

    // ---- 내려받기 ----

    /**
     * 임금대장 CSV(엑셀에서 열림, UTF-8 BOM). 사업장별로 묶어(근로기준법 제48조 제1항 임금대장) 시행령 제27조 제1항
     * 제1호~제10호 순서의 열을 둔다: 성명·사번·생년월일·고용 연월일·종사 업무·근로일수·근로시간수·연장·야간·휴일 시간수,
     * 항목별 지급 금액, 공제 항목별 금액·공제 합계, 실지급, 계산기초(항목별 계산 방법). 회사 부담분은 인건비 참고 열.
     */
    static String csv(Ledger l) {
        StringBuilder sb = new StringBuilder("﻿");
        exportRows(l, row -> sb.append(String.join(",", row)).append("\r\n"), com.glassehr.employee.EmployeeCsv::cell);
        return sb.toString();
    }

    static void exportRows(Ledger l, java.util.function.Consumer<List<String>> output, Function<String, String> cell) {
        List<Column> pay = l.columns().stream().filter(c -> PAY.equals(c.kind())).toList();
        List<Column> ded = l.columns().stream().filter(c -> DEDUCT.equals(c.kind())).toList();
        List<String> head = new ArrayList<>(List.of("사업장", "부서", "사번", "성명", "생년월일", "고용 연월일", "퇴직일",
                "종사 업무", "근로일수", "근로시간수", "연장근로 시간수", "야간근로 시간수", "휴일근로 시간수"));
        pay.forEach(c -> head.add(c.itemName()));
        head.add("지급 합계");
        ded.forEach(c -> head.add(c.itemName()));
        head.addAll(List.of("공제 합계", "실지급액", "회사 부담 4대보험", "계산기초(항목별 계산 방법)"));
        output.accept(head.stream().map(cell).toList());
        List<Row> rows = new ArrayList<>(l.rows());
        rows.sort(java.util.Comparator.comparing((Row r) -> r.siteCode() == null ? "" : r.siteCode())
                .thenComparing(Row::empNo));
        for (Row r : rows) {
            List<String> cells = new ArrayList<>();
            cells.add(cell.apply(r.siteName() != null ? r.siteName() : r.siteCode()));
            cells.add(cell.apply(r.deptName()));
            cells.add(cell.apply(r.empNo()));
            cells.add(cell.apply(r.empName()));
            cells.add(cell.apply(r.birthDate() == null ? null : r.birthDate().toString()));
            cells.add(cell.apply(r.hireDate() == null ? null : r.hireDate().toString()));
            cells.add(cell.apply(r.retireDate() == null ? null : r.retireDate().toString()));
            cells.add(cell.apply(r.jobDesc()));
            cells.add(r.workDays() == null ? "" : r.workDays().toString());
            cells.add(hours(r.workMinutes()));
            cells.add(hours(r.overtimeMin()));
            cells.add(hours(r.nightMin()));
            cells.add(hours(r.holidayMin()));
            for (Column c : pay) {
                cells.add(amount(r, c));
            }
            cells.add(Long.toString(r.gross()));
            for (Column c : ded) {
                cells.add(amount(r, c));
            }
            cells.add(Long.toString(r.deductionTotal()));
            cells.add(Long.toString(r.net()));
            cells.add(Long.toString(r.employerAmount()));
            cells.add(cell.apply(r.lines().stream().filter(x -> !EMPLOYER.equals(x.kind()) && x.basis() != null
                    && !x.basis().isBlank()).map(x -> x.itemName() + ": " + x.basis())
                    .collect(Collectors.joining(" / "))));
            output.accept(cells);
        }
        Totals t = l.totals();
        List<String> total = new ArrayList<>(List.of(cell.apply("합계"), "", "", cell.apply(t.empCount() + "명"), "", "", "", "",
                "", "", "", "", ""));
        for (Column c : pay) {
            total.add(Long.toString(colTotal(t, c)));
        }
        total.add(Long.toString(t.gross()));
        for (Column c : ded) {
            total.add(Long.toString(colTotal(t, c)));
        }
        total.addAll(List.of(Long.toString(t.deduction()), Long.toString(t.net()), Long.toString(t.employer()), ""));
        output.accept(total);
    }

    /** 분 → 시간(소수 둘째 자리, 표시용 — 금액 계산에 쓰지 않음). */
    private static String hours(Long minutes) {
        return minutes == null ? "" : BigDecimal.valueOf(minutes).divide(SIXTY, 2, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    private static String amount(Row r, Column c) {
        return r.lines().stream().filter(x -> x.kind().equals(c.kind()) && x.itemCode().equals(c.itemCode()))
                .findFirst().map(x -> Long.toString(x.amount())).orElse("");
    }

    private static long colTotal(Totals t, Column c) {
        return t.columns().stream().filter(x -> x.kind().equals(c.kind()) && x.itemCode().equals(c.itemCode()))
                .mapToLong(ColumnTotal::amount).sum();
    }
}
