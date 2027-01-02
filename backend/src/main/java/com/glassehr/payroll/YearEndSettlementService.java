package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.payroll.PayYearTotalService.Source;
import com.glassehr.payroll.PayYearTotalService.Total;
import com.glassehr.payroll.YearEndSettlementStore.Employment;
import com.glassehr.payroll.YearEndSettlementStore.OpeningRow;
import com.glassehr.payroll.YearEndSettlementStore.PendingRun;
import com.glassehr.payroll.YearEndSettlementStore.PrevWork;
import com.glassehr.payroll.YearEndSettlementStore.RunRow;
import com.glassehr.payroll.YearEndSettlementStore.Setting;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연말정산 기준 관리와 소득 대사(#563, docs/year-end-settlement-design.md 1·2장).
 * <ul>
 *   <li>기준판: 귀속연도 12월 31일에 유효한 legal_rate(YE_*)를 {@link YearEndSettlementRates} 로 읽는다. 없는 연도는 설정을 막는다.</li>
 *   <li>법인 운영 설정: 부양가족 기본값 출처(작년 정산·인사 가족사항), 근무기간 기준(입사일). 법정 요건은 설정으로 바꾸지 않는다.</li>
 *   <li>대상자: 귀속연도 중 재직한 사원을 계속근무·연도 중 퇴직으로 만든다. 작업 단계 인원 현황을 함께 보여 준다.</li>
 *   <li>현 근무지 소득: 확정(CONFIRMED·PAID) 급여 결과와 기초 데이터로 월별·개인별 누계를 만들고 {@link PayYearTotalService}와
 *       출처별로 대조한다. 차이·미확정 차수·기초 데이터와 차수 겹침은 원천(차수·기초 행)까지 보여 주고 오류로 남긴다.</li>
 *   <li>종(전)근무지: {@link YePrevWorkImportTarget} 규칙으로 수기·일괄 등록한다. 현 근무지 대사표와 따로 합계를 보인다.</li>
 * </ul>
 * 급여 결과·누계·사원 원본은 읽기만 한다. 금액 조회는 개인정보 조회 로그(PAY_INFO)를 남긴다.
 */
@Service
public class YearEndSettlementService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 기준판 존재 확인에 쓰는 대표 항목(#562 2026 기준판 시드에 있는 근로소득공제 한도). */
    static final String EDITION_PROBE = "YE_EARNED_DEDUCTION_MAX_WON";
    static final Set<String> DEPENDENT_SOURCES = Set.of("LAST_YEAR", "HR_FAMILY");
    static final Set<String> PERIOD_BASES = Set.of("HIRE_DATE");
    static final List<String> STAGES = List.of("DRAFT", "EMP_CLOSED", "MGR_CLOSED", "CALCULATED", "CONFIRMED");

    public record Edition(int year, LocalDate basisDate, boolean available, String message) {
    }

    public record SettingView(int year, boolean saved, String dependentSource, String periodBasis, Edition edition) {
    }

    public record SettingReq(String dependentSource, String periodBasis) {
    }

    public record StageCount(String stage, int count) {
    }

    public record TargetSummary(int total, int active, int excluded, int continuing, int retired,
            List<StageCount> stages) {
    }

    public record TargetList(int year, TargetSummary summary, List<Target> targets) {
    }

    public record GenerateResult(int created, int refreshed, int unchanged, int locked) {
    }

    public record ExclusionReq(Boolean excluded, String reason) {
    }

    /** 금액 묶음. count 는 기초 데이터 월 행 수 + 차수 사원 결과 수(PayYearTotalService 와 같은 기준). */
    public record Amounts(long taxable, long nontax, long incomeTax, long localTax, long npEmp, long hiEmp,
            long ltcEmp, long eiEmp, int count) {
        static final Amounts ZERO = new Amounts(0, 0, 0, 0, 0, 0, 0, 0, 0);

        Amounts plus(Amounts o) {
            return new Amounts(taxable + o.taxable, nontax + o.nontax, incomeTax + o.incomeTax,
                    localTax + o.localTax, npEmp + o.npEmp, hiEmp + o.hiEmp, ltcEmp + o.ltcEmp, eiEmp + o.eiEmp,
                    count + o.count);
        }

        static Amounts of(Total t) {
            return t == null ? ZERO : new Amounts(t.taxable(), t.nontax(), t.incomeTax(), t.localTax(), t.npEmp(),
                    t.hiEmp(), t.ltcEmp(), t.eiEmp(), t.count());
        }

        static Amounts of(RunRow r) {
            return new Amounts(r.taxable(), r.nontax(), r.incomeTax(), r.localTax(), r.npEmp(), r.hiEmp(), r.ltcEmp(),
                    r.eiEmp(), 1);
        }

        static Amounts of(OpeningRow r) {
            return new Amounts(r.taxable(), r.nontax(), r.incomeTax(), r.localTax(), r.npEmp(), r.hiEmp(),
                    r.ltcEmp(), r.eiEmp(), 1);
        }

        static Amounts of(PrevWork w) {
            return new Amounts(w.taxable(), w.nontax(), w.incomeTax(), w.localTax(), w.npEmp(), w.hiEmp(),
                    w.ltcEmp(), w.eiEmp(), 1);
        }
    }

    /** 월별 상세의 원천 한 줄: 기초 데이터 행 또는 차수 사원 결과. 확정 전 차수 줄은 included=false. */
    public record SourceLine(String source, Long runId, Integer runSeq, String runKind, String stage, Long openingId,
            boolean included, Amounts amounts) {
    }

    public record MonthLine(String month, Amounts included, List<SourceLine> lines) {
    }

    /** 출처별 대조: 월별 상세 합계와 PayYearTotalService 값. */
    public record SourceCheck(String source, Amounts monthly, Amounts yearTotal, boolean match) {
    }

    /** level: ERROR(본계산 전에 원천에서 고쳐야 함)·WARN(사유 확인). */
    public record Issue(String level, String code, String month, Long runId, String message) {
    }

    public record IncomeRow(long targetId, long empId, String empNo, String empName, String settleKind,
            boolean excluded, Amounts current, Amounts prevWork, int errors, int warnings, boolean reconciled) {
    }

    public record IncomeList(int year, int total, int reconciled, int withErrors, List<IncomeRow> rows) {
    }

    public record IncomeDetail(int year, long empId, String empNo, String empName, Target target,
            List<MonthLine> months, List<SourceCheck> checks, Amounts current, Amounts yearTotal, boolean reconciled,
            List<Issue> issues, List<PrevWork> prevWorks, Amounts prevWorkSum) {
    }

    private final YearEndSettlementStore store;
    private final PayYearTotalService yearTotals;
    private final YearEndSettlementRates rates;
    private final YePrevWorkImportTarget prevRules;
    private final PrivacyAccessLogger privacy;
    private final Clock clock;

    @Autowired
    public YearEndSettlementService(YearEndSettlementStore store, PayYearTotalService yearTotals,
            YearEndSettlementRates rates, YePrevWorkImportTarget prevRules, PrivacyAccessLogger privacy) {
        this(store, yearTotals, rates, prevRules, privacy, Clock.system(SEOUL));
    }

    YearEndSettlementService(YearEndSettlementStore store, PayYearTotalService yearTotals,
            YearEndSettlementRates rates, YePrevWorkImportTarget prevRules, PrivacyAccessLogger privacy,
            Clock clock) {
        this.store = store;
        this.yearTotals = yearTotals;
        this.rates = rates;
        this.prevRules = prevRules;
        this.privacy = privacy;
        this.clock = clock;
    }

    // ---- 기준판·운영 설정 ----

    public Edition edition(int year) {
        checkYear(year);
        LocalDate basis = YearEndSettlementRates.basisDate(year);
        try {
            rates.row(EDITION_PROBE, year);
            return new Edition(year, basis, true, year + "년 귀속 기준판(" + basis + " 기준 법령 기준값)");
        } catch (LegalRateException e) {
            return new Edition(year, basis, false, year + "년 귀속 기준판이 아직 없어요. 법령 기준값 등록 후 쓸 수 있어요");
        }
    }

    @Transactional(readOnly = true)
    public SettingView setting(AuthUser user, int year) {
        Edition ed = edition(year);
        return store.setting(user.enterCd(), year)
                .map(s -> new SettingView(year, true, s.dependentSource(), s.periodBasis(), ed))
                // 기본값: 부양가족은 작년 정산, 근무기간은 입사일(이슈 본문 순서)
                .orElse(new SettingView(year, false, "LAST_YEAR", "HIRE_DATE", ed));
    }

    @Transactional
    public SettingView saveSetting(AuthUser user, int year, SettingReq req) {
        if (req == null || !DEPENDENT_SOURCES.contains(req.dependentSource())) {
            throw PayrollInputException.badRequest("부양가족 기본값 출처를 골라 주세요");
        }
        if (!PERIOD_BASES.contains(req.periodBasis())) {
            throw PayrollInputException.badRequest("근무기간 기준을 골라 주세요");
        }
        if (!edition(year).available()) {
            throw PayrollInputException.conflict(year + "년 귀속 기준판이 없어 설정할 수 없어요");
        }
        store.saveSetting(user.enterCd(), new Setting(year, year, req.dependentSource(), req.periodBasis(),
                user.loginId()), user.loginId());
        return setting(user, year);
    }

    // ---- 대상자 ----

    @Transactional(readOnly = true)
    public TargetList targets(AuthUser user, int year) {
        checkYear(year);
        List<Target> list = store.targets(user.enterCd(), year);
        return new TargetList(year, summary(list), list);
    }

    static TargetSummary summary(List<Target> list) {
        Map<String, Integer> byStage = new LinkedHashMap<>();
        STAGES.forEach(s -> byStage.put(s, 0));
        int excluded = 0;
        int continuing = 0;
        int retired = 0;
        for (Target t : list) {
            if (t.excluded()) {
                excluded++;
                continue;
            }
            byStage.merge(t.stage(), 1, Integer::sum);
            if ("RETIRED".equals(t.settleKind())) {
                retired++;
            } else {
                continuing++;
            }
        }
        List<StageCount> stages = byStage.entrySet().stream().map(e -> new StageCount(e.getKey(), e.getValue()))
                .toList();
        return new TargetSummary(list.size(), list.size() - excluded, excluded, continuing, retired, stages);
    }

    /**
     * 귀속연도 중 재직한 사원으로 대상자를 만든다. 근무기간은 입사일(연초 이전이면 1월 1일)부터 퇴직일(없거나 연말 뒤면 12월 31일)까지,
     * 퇴직일이 귀속연도 안이면 연도 중 퇴직. 이미 있는 작성 중 대상자는 사원 정보에 맞춰 고치고, 그 뒤 단계는 건드리지 않는다.
     */
    @Transactional
    public GenerateResult generate(AuthUser user, int year) {
        checkYear(year);
        String enterCd = user.enterCd();
        if (store.setting(enterCd, year).isEmpty()) {
            throw PayrollInputException.conflict("먼저 운영 설정에서 " + year + "년 기준판을 저장해 주세요");
        }
        store.lockEnter(enterCd);
        Map<Long, Target> existing = store.targets(enterCd, year).stream()
                .collect(Collectors.toMap(Target::empId, t -> t));
        int created = 0;
        int refreshed = 0;
        int unchanged = 0;
        int locked = 0;
        for (Employment e : store.employedIn(enterCd, year)) {
            LocalDate jan1 = LocalDate.of(year, 1, 1);
            LocalDate dec31 = LocalDate.of(year, 12, 31);
            LocalDate from = e.hireDate().isBefore(jan1) ? jan1 : e.hireDate();
            boolean retired = e.retireDate() != null && !e.retireDate().isAfter(dec31);
            LocalDate to = retired ? e.retireDate() : dec31;
            String kind = retired ? "RETIRED" : "CONTINUING";
            Target t = existing.get(e.empId());
            if (t == null) {
                store.insertTarget(enterCd, year, e.empId(), kind, from, to, user.loginId());
                created++;
            } else if (t.settleKind().equals(kind) && t.periodFrom().equals(from) && t.periodTo().equals(to)) {
                unchanged++;
            } else if (store.refreshDraftTarget(enterCd, t.targetId(), kind, from, to, user.loginId()) == 1) {
                refreshed++;
            } else {
                locked++;
            }
        }
        return new GenerateResult(created, refreshed, unchanged, locked);
    }

    @Transactional
    public Target setExclusion(AuthUser user, long targetId, ExclusionReq req) {
        Target t = store.target(user.enterCd(), targetId)
                .orElseThrow(() -> PayrollInputException.notFound("정산 대상자를 찾을 수 없어요"));
        boolean excluded = req != null && Boolean.TRUE.equals(req.excluded());
        String reason = req == null || req.reason() == null ? null : req.reason().strip();
        if (excluded && (reason == null || reason.isEmpty())) {
            throw PayrollInputException.badRequest("제외 사유를 써 주세요");
        }
        if (reason != null && reason.length() > 500) {
            throw PayrollInputException.badRequest("제외 사유는 500자 이내로 써 주세요");
        }
        if (store.setExclusion(user.enterCd(), t.targetId(), excluded, reason, user.loginId()) == 0) {
            throw PayrollInputException.conflict("확정한 정산은 제외하거나 되돌릴 수 없어요");
        }
        return store.target(user.enterCd(), targetId).orElseThrow();
    }

    // ---- 현 근무지 소득 대사 ----

    @Transactional(readOnly = true)
    public IncomeList income(AuthUser user, int year, String path) {
        checkYear(year);
        String enterCd = user.enterCd();
        List<Target> targets = store.targets(enterCd, year);
        Map<Long, List<RunRow>> runs = store.runRows(enterCd, year, null).stream()
                .collect(Collectors.groupingBy(RunRow::empId));
        Map<Long, List<OpeningRow>> openings = store.openingRows(enterCd, year, null).stream()
                .collect(Collectors.groupingBy(OpeningRow::empId));
        Map<Long, List<PendingRun>> pending = store.pendingRuns(enterCd, year, null).stream()
                .collect(Collectors.groupingBy(PendingRun::empId));
        Map<Long, List<PrevWork>> prevs = store.prevWorks(enterCd, year, null).stream()
                .collect(Collectors.groupingBy(PrevWork::empId));
        List<IncomeRow> rows = new ArrayList<>();
        int ok = 0;
        int bad = 0;
        for (Target t : targets) {
            Recon r = reconcile(enterCd, year, t.empId(), t.periodFrom(), t.periodTo(),
                    runs.getOrDefault(t.empId(), List.of()), openings.getOrDefault(t.empId(), List.of()),
                    pending.getOrDefault(t.empId(), List.of()));
            Amounts prev = prevs.getOrDefault(t.empId(), List.of()).stream().map(Amounts::of)
                    .reduce(Amounts.ZERO, Amounts::plus);
            int errors = (int) r.issues.stream().filter(i -> "ERROR".equals(i.level())).count();
            boolean reconciled = errors == 0;
            if (!t.excluded()) {
                if (reconciled) {
                    ok++;
                } else {
                    bad++;
                }
            }
            rows.add(new IncomeRow(t.targetId(), t.empId(), t.empNo(), t.empName(), t.settleKind(), t.excluded(),
                    r.current, prev, errors, r.issues.size() - errors, reconciled));
        }
        if (!rows.isEmpty()) {
            privacy.logEach(user, rows.stream().map(IncomeRow::empId).toList(), PrivacyAccessLog.Item.PAY_INFO,
                    PrivacyAccessLog.Action.VIEW, path);
        }
        return new IncomeList(year, rows.size(), ok, bad, rows);
    }

    @Transactional(readOnly = true)
    public IncomeDetail incomeDetail(AuthUser user, int year, long empId, String path) {
        checkYear(year);
        String enterCd = user.enterCd();
        Employment emp = store.employment(enterCd, empId)
                .orElseThrow(() -> PayrollInputException.notFound("사원을 찾을 수 없어요"));
        Target target = store.targetOf(enterCd, year, empId).orElse(null);
        LocalDate from = target == null ? null : target.periodFrom();
        LocalDate to = target == null ? null : target.periodTo();
        Recon r = reconcile(enterCd, year, empId, from, to, store.runRows(enterCd, year, empId),
                store.openingRows(enterCd, year, empId), store.pendingRuns(enterCd, year, empId));
        List<PrevWork> prevs = store.prevWorks(enterCd, year, empId);
        Amounts prevSum = prevs.stream().map(Amounts::of).reduce(Amounts.ZERO, Amounts::plus);
        privacy.log(user, empId, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, path);
        boolean reconciled = r.issues.stream().noneMatch(i -> "ERROR".equals(i.level()));
        return new IncomeDetail(year, empId, emp.empNo(), emp.empName(), target, r.months, r.checks, r.current,
                r.yearTotal, reconciled, r.issues, prevs, prevSum);
    }

    private record Recon(List<MonthLine> months, List<SourceCheck> checks, Amounts current, Amounts yearTotal,
            List<Issue> issues) {
    }

    /**
     * 한 사원의 월별 상세를 만들고 PayYearTotalService 와 출처별로 대조한다. 확정(CONFIRMED·PAID) 차수와 기초 데이터만 더한다
     * (PayCalcStore.yearTotals·PayOpeningStore.yearSum 과 같은 기준: 귀속월 = pay_run.pay_month, 보험료는 정산액 포함 근로자 부담).
     */
    private Recon reconcile(String enterCd, int year, long empId, LocalDate from, LocalDate to, List<RunRow> runs,
            List<OpeningRow> openings, List<PendingRun> pending) {
        TreeMap<String, List<SourceLine>> byMonth = new TreeMap<>();
        Map<Source, Amounts> bySource = new EnumMap<>(Source.class);
        List<Issue> issues = new ArrayList<>();
        for (OpeningRow o : openings) {
            Amounts a = Amounts.of(o);
            byMonth.computeIfAbsent(o.payMonth(), k -> new ArrayList<>())
                    .add(new SourceLine("OPENING", null, null, null, null, o.openingId(), true, a));
            bySource.merge(Source.OPENING, a, Amounts::plus);
        }
        for (RunRow r : runs) {
            boolean confirmed = "CONFIRMED".equals(r.stage()) || "PAID".equals(r.stage());
            Amounts a = Amounts.of(r);
            Source s = "EXTERNAL".equals(r.calcMode()) ? Source.EXTERNAL : Source.CALC;
            byMonth.computeIfAbsent(r.payMonth(), k -> new ArrayList<>())
                    .add(new SourceLine(s.name(), r.runId(), r.runSeq(), r.runKind(), r.stage(), null, confirmed, a));
            if (confirmed) {
                bySource.merge(s, a, Amounts::plus);
            }
        }
        for (PendingRun p : pending) {
            issues.add(new Issue("ERROR", "PENDING_RUN", fmt(p.payMonth()), p.runId(),
                    fmt(p.payMonth()) + " " + p.runSeq() + "차 급여가 아직 확정되지 않았어요(" + p.stage() + ")"));
        }
        List<MonthLine> months = new ArrayList<>();
        for (Map.Entry<String, List<SourceLine>> e : byMonth.entrySet()) {
            List<SourceLine> lines = e.getValue();
            Amounts inc = lines.stream().filter(SourceLine::included).map(SourceLine::amounts)
                    .reduce(Amounts.ZERO, Amounts::plus);
            months.add(new MonthLine(fmt(e.getKey()), inc, lines));
            boolean hasOpening = lines.stream().anyMatch(l -> "OPENING".equals(l.source()));
            boolean hasRun = lines.stream().anyMatch(l -> l.runId() != null);
            if (hasOpening && hasRun) {
                issues.add(new Issue("ERROR", "OPENING_RUN_OVERLAP", fmt(e.getKey()), null,
                        fmt(e.getKey()) + " 기초 데이터와 급여 차수가 함께 있어요. 한쪽을 원천에서 정리해 주세요"));
            }
            YearMonth ym = YearMonth.parse(fmt(e.getKey()));
            if (from != null && (ym.isBefore(YearMonth.from(from)) || ym.isAfter(YearMonth.from(to)))
                    && inc.count() > 0) {
                issues.add(new Issue("WARN", "OUTSIDE_PERIOD", fmt(e.getKey()), null,
                        fmt(e.getKey()) + " 근무기간 밖 귀속월 급여가 있어요. 소급·퇴직 후 지급인지 확인해 주세요"));
            }
        }
        if (from != null) {
            YearMonth now = YearMonth.now(clock.withZone(SEOUL));
            for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)) && !m.isAfter(now);
                    m = m.plusMonths(1)) {
                String key = m.toString().replace("-", "");
                boolean covered = byMonth.containsKey(key);
                if (!covered) {
                    issues.add(new Issue("WARN", "MISSING_MONTH", m.toString(), null,
                            m + " 근무기간인데 급여 자료가 없어요. 무급 등 사유를 확인해 주세요"));
                }
            }
        }
        // PayYearTotalService 와 출처별 대조(설계 2장 1번). 차이가 있으면 본계산을 막는다.
        PayYearTotalService.YearTotals yt = yearTotals.totals(enterCd, empId, year);
        Map<Source, Total> ytBy = new EnumMap<>(Source.class);
        yt.bySource().forEach(t -> ytBy.put(t.source(), t));
        List<SourceCheck> checks = new ArrayList<>();
        for (Source s : Source.values()) {
            Amounts m = bySource.getOrDefault(s, Amounts.ZERO);
            Amounts y = Amounts.of(ytBy.get(s));
            if (m.equals(Amounts.ZERO) && y.equals(Amounts.ZERO)) {
                continue;
            }
            boolean match = m.equals(y);
            checks.add(new SourceCheck(s.name(), m, y, match));
            if (!match) {
                issues.add(new Issue("ERROR", "TOTAL_MISMATCH", null, null,
                        label(s) + " 월별 합계와 연간 누계가 달라요. 월별 상세의 원천을 확인해 주세요"));
            }
        }
        Amounts current = bySource.values().stream().reduce(Amounts.ZERO, Amounts::plus);
        return new Recon(months, checks, current, Amounts.of(yt.sum()), issues);
    }

    // ---- 종(전)근무지 ----

    @Transactional(readOnly = true)
    public List<PrevWork> prevWorks(AuthUser user, int year, String path) {
        checkYear(year);
        List<PrevWork> list = store.prevWorks(user.enterCd(), year, null);
        if (!list.isEmpty()) {
            privacy.logEach(user, list.stream().map(PrevWork::empId).distinct().toList(),
                    PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, path);
        }
        return list;
    }

    @Transactional
    public PrevWork addPrevWork(AuthUser user, YePrevWorkImportTarget.Input in) {
        if (in == null) {
            throw PayrollInputException.badRequest("종전근무지 내용을 보내 주세요");
        }
        String enterCd = user.enterCd();
        store.lockEnter(enterCd);
        YePrevWorkImportTarget.Checked c = prevRules.checkOne(enterCd, in, "MANUAL");
        if (c.work() == null) {
            throw PayrollInputException.badRequest(String.join(" / ", c.errors()));
        }
        if (!editableStage(store, enterCd, c.work().year(), c.work().empId())) {
            throw PayrollInputException.conflict("담당자 마감 이후의 정산은 종전근무지를 바꿀 수 없어요");
        }
        long id = store.insertPrevWork(enterCd, c.work(), user.loginId());
        return store.prevWork(enterCd, id).orElseThrow();
    }

    @Transactional
    public void deletePrevWork(AuthUser user, long prevId) {
        String enterCd = user.enterCd();
        store.lockEnter(enterCd);
        PrevWork w = store.prevWork(enterCd, prevId)
                .orElseThrow(() -> PayrollInputException.notFound("종전근무지 자료를 찾을 수 없어요"));
        if (!editableStage(store, enterCd, w.year(), w.empId())) {
            throw PayrollInputException.conflict("담당자 마감 이후의 정산은 종전근무지를 바꿀 수 없어요");
        }
        store.deletePrevWork(enterCd, prevId);
    }

    /** 종전근무지 자료를 바꿀 수 있는 단계: 대상자가 없거나 작성 중·본인 마감(담당자 마감 전). */
    static boolean editableStage(YearEndSettlementStore store, String enterCd, int year, long empId) {
        return store.targetOf(enterCd, year, empId)
                .map(t -> "DRAFT".equals(t.stage()) || "EMP_CLOSED".equals(t.stage())).orElse(true);
    }

    private void checkYear(int year) {
        int now = LocalDate.now(clock.withZone(SEOUL)).getYear();
        if (year < 2000 || year > now) {
            throw PayrollInputException.badRequest("귀속연도는 2000년부터 올해(" + now + "년)까지예요");
        }
    }

    private static String fmt(String payMonth) {
        return payMonth.substring(0, 4) + "-" + payMonth.substring(4, 6);
    }

    private static String label(Source s) {
        return switch (s) {
            case OPENING -> "기초 데이터";
            case CALC -> "우리 계산 차수";
            case EXTERNAL -> "외부 결과 차수";
        };
    }
}
