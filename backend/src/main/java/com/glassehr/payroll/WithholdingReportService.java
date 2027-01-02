package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.PayPaymentDataService.Collected;
import com.glassehr.payroll.PayPaymentDataService.Issue;
import com.glassehr.payroll.PayPaymentDataService.Row;
import com.glassehr.payroll.PayPaymentDataStore.Basis;
import com.glassehr.payroll.WithholdingReportStore.Adj;
import com.glassehr.payroll.WithholdingReportStore.CycleGrant;
import com.glassehr.payroll.WithholdingReportStore.Header;
import com.glassehr.payroll.WithholdingReportStore.Src;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 원천징수이행상황신고서 작성·검증·마감과 수정 신고(#555, docs/withholding-design.md 3장·5장 3번).
 *
 * <ul>
 * <li>신고 단위는 사업장, 징수 기간은 실제 지급일(= 징수일, 소득세법 제127조 제1항) 기준 월 또는 반기.</li>
 * <li>지급 건은 {@link PayPaymentDataService#collect} 판정을 그대로 쓰고 사본(pay_wht_report_src)으로 고정한다.
 *     소득세법 시행령 제185조 제2항: 원천징수 납부세액이 없는 자도 신고에 포함 → 세액 0 인 지급 건도 빼지 않는다.</li>
 * <li>반기(소득세법 제128조 제2항): 법인 설정에 승인·지정 근거와 반기 전체를 덮는 기간이 있을 때만. 불명확하면 마감 보류.
 *     같은 항 각 호의 제외 세액은 조정에 조항을 적어 반기 합계와 따로 표시한다(급여 확정본에는 그 구분이 없다).</li>
 * <li>원본 밖 환급·조정은 지급 건 합계에 더하지 않는다(자동 상계 금지). 근거가 없으면 차액으로만 보이고 검증을 막는다.</li>
 * <li>상태 DRAFT → VERIFIED → CLOSED. 편집하면 DRAFT 로 돌아간다. lock_no 가 다르면 거부(오래된 화면·동시 마감).
 *     마감 때 원본 목록·확정번호를 다시 비교한다. 마감 후 원본이 바뀌면 알림을 띄우고 이전 본을 잇는 새 버전으로 고친다.</li>
 * </ul>
 * 급여 계산·대장·누계·사원 원본은 바꾸지 않는다. 공식 서식 출력·전자신고 파일은 없다(설계 5장 5·7번).
 */
@Service
public class WithholdingReportService {

    static final String MONTHLY = "MONTHLY";
    static final String SEMIANNUAL = "SEMIANNUAL";
    static final String DRAFT = "DRAFT";
    static final String VERIFIED = "VERIFIED";
    static final String CLOSED = "CLOSED";
    private static final Set<String> GRANT_KINDS = Set.of("APPROVED", "DESIGNATED");
    private static final Set<String> ADJ_KINDS = Set.of("REFUND", "ADJUST");
    private static final Pattern SITE = Pattern.compile("^S[0-9]{2}$");
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final int MAX_LIST_MONTHS = 24;

    private final WithholdingReportStore store;
    private final PayPaymentDataService payments;
    private final WithholdingFilingRules rules;
    private final PrivacyAccessLogger privacy;

    public WithholdingReportService(WithholdingReportStore store, PayPaymentDataService payments,
            WithholdingFilingRules rules, PrivacyAccessLogger privacy) {
        this.store = store;
        this.payments = payments;
        this.rules = rules;
        this.privacy = privacy;
    }

    /** 귀속월·지급월·소득 구분별 한 줄. count = 지급 건수(복수 차수는 각각), empCount = 실인원, noTaxEmpCount = 무세액자. */
    public record Line(String payMonth, String paidMonth, String incomeKind, Sum sum) {
    }

    /** 합계. 세액은 확인된 것만 더하고 미확인 건수를 따로 센다. 지방소득세는 국세와 따로. */
    public record Sum(int count, int empCount, int noTaxEmpCount, long gross, long nontax, long taxable,
            long incomeTax, long localTax, int taxUnknown) {
    }

    /** level: ERROR·REVIEW(둘 다 마감을 막는다), WARN(안내). runId·empId 는 원본 추적용. */
    public record Check(String level, String code, String message, Long runId, Long empId,
            @com.fasterxml.jackson.annotation.JsonIgnore String empName) {
        public Check(String level, String code, String message, Long runId, Long empId) {
            this(level, code, message, runId, empId, null);
        }

        // 화면용 메시지에만 실명을 붙인다. 출력 시에는 소득자 목록 밖의 사원도 가린다.
        public String message() {
            return empName == null ? message : empName + message;
        }

        String reviewMessage() {
            return empName == null ? (empId == null ? message : code) : FormPrintService.maskName(empName) + message;
        }
    }

    /** 사본과 현재 원본의 차이. kind = ADDED·REMOVED·CHANGED. */
    public record Diff(String kind, long runId, long empId, String empNo, String empName, Integer beforeConfirmNo,
            Integer afterConfirmNo, long grossDiff, long incomeTaxDiff, long localTaxDiff) {
    }

    /**
     * 대사: report = 신고서 사본 합계, source = 현재 원본 합계. 조정은 더하지 않고 따로 보인다.
     * unbased* = 근거 없는 조정(차액), excluded* = 반기 제외 세액으로 표시한 조정.
     */
    public record Reconcile(Sum report, Sum source, long adjIncomeTax, long adjLocalTax, long unbasedIncomeTax,
            long unbasedLocalTax, long excludedIncomeTax, long excludedLocalTax) {
    }

    public record Detail(Header report, LocalDate deadline, List<Line> lines, Sum total, Reconcile reconcile,
            List<Adj> adjustments, List<Src> sources, List<Diff> diffs, List<Check> checks, boolean closable,
            boolean latest, boolean changedAfterClose) {
    }

    public record Item(Header report, boolean latest, boolean changedAfterClose) {
    }

    public record CreateReq(String siteCode, String cycle, String period, String reason) {
    }

    public record LockReq(Long lockNo) {
    }

    public record AdjReq(Long lockNo, String adjKind, Long incomeTax, Long localTax, String reason, String basis,
            String excludedClause) {
    }

    public record GrantSave(Long cycleId, String siteCode, String grantKind, String basis, LocalDate effectiveFrom,
            LocalDate effectiveTo, Boolean clear) {
        public GrantSave withId(Long id) {
            return new GrantSave(id, siteCode, grantKind, basis, effectiveFrom, effectiveTo, clear);
        }
    }

    // ---- 조회 ----

    /** 기간과 겹치는 신고서 목록. 마감한 최신 버전은 원본과 다시 비교해 변경 알림을 단다. */
    @Transactional(readOnly = true)
    public List<Item> list(AuthUser user, String from, String to) {
        YearMonth f = month(from, "시작 월");
        YearMonth t = month(to, "끝 월");
        if (t.isBefore(f) || f.plusMonths(MAX_LIST_MONTHS - 1L).isBefore(t)) {
            throw PayrollInputException.badRequest("기간은 시작 월부터 " + MAX_LIST_MONTHS + "개월 안이에요.");
        }
        String enterCd = user.enterCd();
        List<Header> all = store.headers(enterCd, f.format(YM), t.format(YM));
        Map<String, Integer> maxVersion = new LinkedHashMap<>();
        for (Header h : all) {
            maxVersion.merge(key(h), h.versionNo(), Math::max);
        }
        List<Item> items = new ArrayList<>();
        for (Header h : all) {
            boolean latest = maxVersion.get(key(h)) == h.versionNo();
            boolean changed = latest && CLOSED.equals(h.status())
                    && !diff(store.sources(enterCd, h.reportId()), live(enterCd, h).rows()).isEmpty();
            items.add(new Item(h, latest, changed));
        }
        return items;
    }

    @Transactional(readOnly = true)
    public Detail detail(AuthUser user, long reportId, String path) {
        return detailOf(user, find(user.enterCd(), reportId), path);
    }

    // ---- 작성 ----

    /** 새 신고서(1번째 버전) 또는 마감본이 있으면 수정 신고(다음 버전, 사유 필수). 같은 사업장·기간은 작성 중 하나만. */
    @Transactional
    public Detail create(AuthUser user, CreateReq req, String path) {
        if (req == null) {
            throw PayrollInputException.badRequest("내용을 입력해 주세요.");
        }
        String enterCd = user.enterCd();
        String site = site(req.siteCode());
        String cycle = cycle(req.cycle());
        YearMonth m = month(req.period(), "징수 기간");
        YearMonth start = SEMIANNUAL.equals(cycle) ? YearMonth.of(m.getYear(), m.getMonthValue() <= 6 ? 1 : 7) : m;
        YearMonth end = SEMIANNUAL.equals(cycle) ? start.plusMonths(5) : m;
        String f = start.format(YM);
        String t = end.format(YM);
        if (!store.lockSite(enterCd, site)) {
            throw PayrollInputException.badRequest("이 법인에 없는 사업장이에요.");
        }
        List<Header> existing = store.overlappingReports(enterCd, site, f, t);
        for (Header h : existing) {
            if (!h.periodFrom().equals(f) || !h.periodTo().equals(t)) {
                throw PayrollInputException.conflict("같은 사업장에 기간이 겹치는 다른 신고서가 있어요(" + label(h) + ").");
            }
            if (!CLOSED.equals(h.status())) {
                throw PayrollInputException.conflict("작성 중인 신고서(" + h.versionNo() + "번째 버전)가 있어요. 그 신고서를 이어서 작성해 주세요.");
            }
        }
        Header parent = existing.stream().max(Comparator.comparingInt(Header::versionNo)).orElse(null);
        // 소득세법 제128조 제2항·시행령 제186조: 반기 납부는 관할 세무서장의 승인·지정을 받은 경우만.
        // 근거가 전혀 없는 반기 초안은 폐기 경로가 없어 같은 기간 월별 작성을 막으므로 처음 작성할 때 거부한다.
        // (불명확·부분 근거는 만들 수 있고 검증에서 마감을 보류한다. 마감본의 수정 신고는 막지 않는다.)
        if (parent == null && SEMIANNUAL.equals(cycle) && store.grants(enterCd).stream()
                .noneMatch(g -> g.siteCode().equals(site) && overlaps(g, start.atDay(1), end.atEndOfMonth()))) {
            throw PayrollInputException.badRequest("반기 승인·지정 근거가 없어 반기로 작성할 수 없어요. 월별로 작성하거나 반기 승인·지정을 먼저 등록해 주세요.");
        }
        String reason = parent == null ? null : text(req.reason(), "수정 사유", 500);
        List<Src> snap = snapshot(live(enterCd, site, f, t).rows());
        String note = parent == null ? null : note(diff(store.sources(enterCd, parent.reportId()), toRows(snap)));
        long id = store.insertReport(enterCd, site, cycle, f, t, parent == null ? 1 : parent.versionNo() + 1,
                parent == null ? null : parent.reportId(), reason, note, user.loginId());
        store.replaceSources(enterCd, id, snap);
        if (parent != null) {
            store.copyAdjustments(enterCd, parent.reportId(), id, user.loginId());
        }
        return detailOf(user, find(enterCd, id), path);
    }

    /** 원본을 다시 읽어 사본을 바꾼다(검증 무효). */
    @Transactional
    public Detail refresh(AuthUser user, long reportId, LockReq req, String path) {
        String enterCd = user.enterCd();
        Header h = editable(enterCd, reportId);
        List<Src> snap = snapshot(live(enterCd, h).rows());
        String note = h.parentId() == null ? null : note(diff(store.sources(enterCd, h.parentId()), toRows(snap)));
        touch(enterCd, h, lock(req), note, user);
        store.replaceSources(enterCd, reportId, snap);
        return detailOf(user, find(enterCd, reportId), path);
    }

    @Transactional
    public Detail addAdjustment(AuthUser user, long reportId, AdjReq req, String path) {
        if (req == null) {
            throw PayrollInputException.badRequest("내용을 입력해 주세요.");
        }
        String enterCd = user.enterCd();
        Header h = editable(enterCd, reportId);
        String kind = req.adjKind() == null ? "" : req.adjKind().strip();
        if (!ADJ_KINDS.contains(kind)) {
            throw PayrollInputException.badRequest("조정 종류는 환급(REFUND)이나 조정(ADJUST)이에요.");
        }
        long income = req.incomeTax() == null ? 0 : req.incomeTax();
        long local = req.localTax() == null ? 0 : req.localTax();
        if (income == 0 && local == 0) {
            throw PayrollInputException.badRequest("소득세나 지방소득세 금액을 입력해 주세요.");
        }
        Adj adj = new Adj(0, kind, income, local, text(req.reason(), "사유", 500), optional(req.basis(), "근거", 500),
                optional(req.excludedClause(), "반기 제외 조항", 100), null, null);
        touch(enterCd, h, lock(req.lockNo()), null, user);
        store.insertAdj(enterCd, reportId, adj, user.loginId());
        return detailOf(user, find(enterCd, reportId), path);
    }

    @Transactional
    public Detail deleteAdjustment(AuthUser user, long reportId, long adjId, Long lockNo, String path) {
        String enterCd = user.enterCd();
        Header h = editable(enterCd, reportId);
        touch(enterCd, h, lock(lockNo), null, user);
        if (store.deleteAdj(enterCd, reportId, adjId) == 0) {
            throw PayrollInputException.notFound("조정을 찾을 수 없어요.");
        }
        return detailOf(user, find(enterCd, reportId), path);
    }

    // ---- 검증·마감 ----

    /** 막는 항목이 없으면 검증 완료로 바꾼다. 있으면 상태를 그대로 두고 결과만 돌려준다. */
    @Transactional
    public Detail verify(AuthUser user, long reportId, LockReq req, String path) {
        String enterCd = user.enterCd();
        Header h = editable(enterCd, reportId);
        long lockNo = lock(req);
        if (h.lockNo() != lockNo) {
            throw stale();
        }
        Detail d = detailOf(user, h, path);
        if (d.closable() && DRAFT.equals(h.status())) {
            if (store.markVerified(enterCd, reportId, lockNo, user.loginId()) == 0) {
                throw stale();
            }
            return detailOf(user, find(enterCd, reportId), path);
        }
        return d;
    }

    /** 사업장 행을 잠그고 검증 완료 상태·lock_no·원본 목록·확정번호를 다시 비교한 뒤 마감한다. */
    @Transactional
    public Detail close(AuthUser user, long reportId, LockReq req, String path) {
        String enterCd = user.enterCd();
        long lockNo = lock(req);
        Header h = find(enterCd, reportId);
        store.lockSite(enterCd, h.siteCode());
        h = find(enterCd, reportId);
        if (CLOSED.equals(h.status())) {
            throw PayrollInputException.conflict("이미 마감한 신고서예요. 화면을 새로 불러와 주세요.");
        }
        if (h.lockNo() != lockNo) {
            throw stale();
        }
        if (!VERIFIED.equals(h.status())) {
            throw PayrollInputException.conflict("검증을 먼저 마쳐 주세요.");
        }
        Detail d = detailOf(user, h, path);
        if (!d.closable()) {
            Check first = d.checks().stream().filter(WithholdingReportService::blocking).findFirst().orElseThrow();
            throw PayrollInputException.conflict("마감 직전에 다시 확인했더니 막는 항목이 있어요: " + first.message());
        }
        if (store.markClosed(enterCd, reportId, lockNo, user.loginId()) == 0) {
            throw stale();
        }
        return detailOf(user, find(enterCd, reportId), path);
    }

    // ---- 반기 승인·지정(법인 설정) ----

    @Transactional(readOnly = true)
    public List<CycleGrant> grants(AuthUser user) {
        return store.grants(user.enterCd());
    }

    @Transactional
    public List<CycleGrant> saveGrant(AuthUser user, GrantSave req) {
        if (req == null) {
            throw PayrollInputException.badRequest("내용을 입력해 주세요.");
        }
        String enterCd = user.enterCd();
        String site = site(req.siteCode());
        String kind = req.grantKind() == null ? "" : req.grantKind().strip();
        if (!GRANT_KINDS.contains(kind)) {
            throw PayrollInputException.badRequest("구분은 승인(APPROVED)이나 지정(DESIGNATED)이에요.");
        }
        if (req.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 입력해 주세요.");
        }
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일이 시작일보다 앞이에요.");
        }
        CycleGrant g = new CycleGrant(req.cycleId() == null ? 0 : req.cycleId(), site, null, kind,
                text(req.basis(), "승인·지정 근거", 500), req.effectiveFrom(), req.effectiveTo(),
                Boolean.TRUE.equals(req.clear()));
        if (req.cycleId() != null) {
            CycleGrant old = store.grant(enterCd, req.cycleId());
            if (old == null) {
                throw PayrollInputException.notFound("반기 승인·지정 설정을 찾을 수 없어요.");
            }
            if (!old.siteCode().equals(site)) {
                throw PayrollInputException.badRequest("사업장은 바꿀 수 없어요. 새로 등록해 주세요.");
            }
        }
        if (!store.lockSite(enterCd, site)) {
            throw PayrollInputException.badRequest("이 법인에 없는 사업장이에요.");
        }
        if (!store.overlappingGrants(enterCd, site, g.effectiveFrom(), g.effectiveTo(), req.cycleId()).isEmpty()) {
            throw PayrollInputException.conflict("같은 사업장에 기간이 겹치는 반기 승인·지정 설정이 있어요.");
        }
        if (req.cycleId() == null) {
            store.insertGrant(enterCd, g, user.loginId());
        } else {
            store.updateGrant(enterCd, g, user.loginId());
        }
        return store.grants(enterCd);
    }

    @Transactional
    public List<CycleGrant> deleteGrant(AuthUser user, long cycleId) {
        if (store.deleteGrant(user.enterCd(), cycleId) == 0) {
            throw PayrollInputException.notFound("반기 승인·지정 설정을 찾을 수 없어요.");
        }
        return store.grants(user.enterCd());
    }

    // ---- 내부 ----

    private Detail detailOf(AuthUser user, Header h, String path) {
        String enterCd = user.enterCd();
        List<Src> snap = store.sources(enterCd, h.reportId());
        List<Adj> adjs = store.adjustments(enterCd, h.reportId());
        Collected live = live(enterCd, h);
        List<Diff> diffs = diff(snap, live.rows());
        boolean latest = store.overlappingReports(enterCd, h.siteCode(), h.periodFrom(), h.periodTo()).stream()
                .allMatch(o -> o.versionNo() <= h.versionNo());
        boolean closed = CLOSED.equals(h.status());
        LocalDate deadline = rules.filingDeadline(SEMIANNUAL.equals(h.cycle()) ? WithholdingFilingRules.Cycle.SEMIANNUAL
                : WithholdingFilingRules.Cycle.MONTHLY, ym(h.periodTo()).atEndOfMonth()).orElse(null);
        List<Check> checks = closed ? List.of() : checks(enterCd, h, snap, live, adjs, diffs, deadline);
        boolean closable = !closed && checks.stream().noneMatch(WithholdingReportService::blocking);

        Set<Long> emps = new HashSet<>();
        snap.forEach(s -> emps.add(s.empId()));
        live.rows().forEach(r -> emps.add(r.empId()));
        privacy.logEach(user, emps.stream().sorted().toList(), PrivacyAccessLog.Item.PAY_INFO,
                PrivacyAccessLog.Action.VIEW, path);
        return new Detail(h, deadline, lines(snap), sum(snap), reconcile(snap, live.rows(), adjs), adjs, snap, diffs,
                checks, closable, latest, closed && latest && !diffs.isEmpty());
    }

    private List<Check> checks(String enterCd, Header h, List<Src> snap, Collected live, List<Adj> adjs,
            List<Diff> diffs, LocalDate deadline) {
        List<Check> out = new ArrayList<>();
        for (Issue i : live.errors()) {
            out.add(new Check("ERROR", i.kind(), i.runName() + " (" + i.payMonth() + ") — " + i.message(), i.runId(), null));
        }
        for (Issue i : live.reviews()) {
            out.add(new Check("REVIEW", i.kind(), i.runName() + " (" + i.payMonth() + ") — " + i.message(), i.runId(), null));
        }
        for (Row r : live.rows()) {
            String who = "(" + r.empNo() + ") " + r.runName() + ": ";
            if (r.error() != null) {
                out.add(new Check("ERROR", "ROW_ERROR", who + r.error(), r.runId(), r.empId(), r.empName()));
            }
            for (String v : r.reviews()) {
                out.add(new Check("REVIEW", "ROW_REVIEW", who + v, r.runId(), r.empId(), r.empName()));
            }
        }
        if (!diffs.isEmpty()) {
            out.add(new Check("ERROR", "SOURCE_CHANGED", "신고서를 만든 뒤 원본(확정 급여)이 바뀌었어요(" + note(diffs)
                    + "). 다시 집계해 주세요.", null, null));
        }
        for (Adj a : adjs) {
            if (a.basis() == null) {
                out.add(new Check("ERROR", "ADJ_NO_BASIS", "근거 없는 " + ("REFUND".equals(a.adjKind()) ? "환급" : "조정")
                        + "(" + a.reason() + ")은 차액으로만 표시해요. 근거를 적거나 지워 주세요.", null, null));
            }
        }
        cycleChecks(enterCd, h, adjs, out);
        if (snap.isEmpty()) {
            out.add(new Check("WARN", "EMPTY", "징수 기간에 지급 건이 없어요.", null, null));
        }
        if (deadline == null) {
            out.add(new Check("WARN", "NO_DEADLINE", "신고·납부 기한 기준값(legal_rate)이 없어 기한을 보여 줄 수 없어요.", null, null));
        }
        return out;
    }

    /** 소득세법 제128조 제2항·시행령 제186조: 반기 납부는 관할 세무서장의 승인·지정을 받은 경우만. */
    private void cycleChecks(String enterCd, Header h, List<Adj> adjs, List<Check> out) {
        YearMonth from = ym(h.periodFrom());
        YearMonth to = ym(h.periodTo());
        YearMonth halfStart = YearMonth.of(from.getYear(), from.getMonthValue() <= 6 ? 1 : 7);
        LocalDate hs = halfStart.atDay(1);
        LocalDate he = halfStart.plusMonths(5).atEndOfMonth();
        List<CycleGrant> grants = store.grants(enterCd).stream()
                .filter(g -> g.siteCode().equals(h.siteCode()) && overlaps(g, from.atDay(1), to.atEndOfMonth()))
                .toList();
        if (grants.stream().anyMatch(g -> !g.clear())) {
            out.add(new Check("REVIEW", "CYCLE_UNCLEAR", "반기 승인·지정 설정이 '불명확'이라 마감을 보류해요. 근거와 기간을 확인해 주세요.",
                    null, null));
        }
        boolean halfCovered = store.grants(enterCd).stream().anyMatch(g -> g.siteCode().equals(h.siteCode())
                && g.clear() && covers(g, hs) && covers(g, he));
        if (SEMIANNUAL.equals(h.cycle())) {
            if (!halfCovered) {
                if (grants.stream().anyMatch(CycleGrant::clear)) {
                    out.add(new Check("REVIEW", "CYCLE_PARTIAL", "반기 승인·지정 기간이 이 반기 전체를 덮지 않아 마감을 보류해요.",
                            null, null));
                } else if (grants.isEmpty()) {
                    out.add(new Check("ERROR", "CYCLE_NOT_ELIGIBLE", "반기 승인·지정 근거가 없어 반기로 신고할 수 없어요. 월별로 작성해 주세요.",
                            null, null));
                }
            }
            long excludedIncome = adjs.stream().filter(a -> a.excludedClause() != null).mapToLong(Adj::incomeTax).sum();
            long excludedLocal = adjs.stream().filter(a -> a.excludedClause() != null).mapToLong(Adj::localTax).sum();
            if (excludedIncome != 0 || excludedLocal != 0) {
                out.add(new Check("WARN", "SEMIANNUAL_EXCLUDED", "반기 제외 세액(소득세 " + excludedIncome + "원, 지방소득세 "
                        + excludedLocal + "원)은 반기 합계와 따로 표시했어요. 제외 조항의 기한에 따라 신고해 주세요.", null, null));
            }
        } else if (halfCovered) {
            out.add(new Check("WARN", "CYCLE_SEMIANNUAL_GRANTED", "이 달은 반기 납부 승인·지정 기간이에요. 월별로 신고하는지 확인해 주세요.",
                    null, null));
        }
    }

    private static boolean blocking(Check c) {
        return !"WARN".equals(c.level());
    }

    private Collected live(String enterCd, Header h) {
        return live(enterCd, h.siteCode(), h.periodFrom(), h.periodTo());
    }

    /** 징수 기간 = 지급일 기준(소득세법 제127조 제1항: 지급할 때 원천징수). */
    private Collected live(String enterCd, String site, String f, String t) {
        return payments.collect(enterCd, Basis.PAY_DATE, f, t, site);
    }

    private static List<Src> snapshot(List<Row> rows) {
        return rows.stream().map(r -> new Src(r.runId(), r.confirmNo(), r.empId(), r.empNo(), r.empName(),
                r.payMonth(), r.payDate(), r.paidDate(), r.gross(), r.nontax(), r.taxable(), r.incomeTax(),
                r.localTax(), r.incomeKind())).toList();
    }

    /** 비교용으로 사본을 Row 모양으로(판정 정보 없이). */
    private static List<Row> toRows(List<Src> snap) {
        return snap.stream().map(s -> new Row(s.runId(), s.confirmNo(), null, null, null, null, s.empId(), s.empNo(),
                s.empName(), null, null, s.payMonth(), s.payDate(), s.paidDate(), s.paidDate(), null, s.incomeKind(),
                s.gross(),
                s.nontax(), s.taxable(), s.incomeTax(), s.localTax(), null, null, null, null, null, null, List.of(),
                null)).toList();
    }

    /** 사본(before)과 원본(after)을 차수·사원으로 맞춰 본다. 확정번호·지급일·금액·세액이 다르면 CHANGED. */
    static List<Diff> diff(List<Src> before, List<Row> after) {
        Map<String, Src> b = new LinkedHashMap<>();
        before.forEach(s -> b.put(s.runId() + ":" + s.empId(), s));
        Map<String, Row> a = new LinkedHashMap<>();
        after.forEach(r -> a.put(r.runId() + ":" + r.empId(), r));
        List<Diff> out = new ArrayList<>();
        for (Map.Entry<String, Row> e : a.entrySet()) {
            Row r = e.getValue();
            Src s = b.get(e.getKey());
            if (s == null) {
                out.add(new Diff("ADDED", r.runId(), r.empId(), r.empNo(), r.empName(), null, r.confirmNo(), r.gross(),
                        n(r.incomeTax()), n(r.localTax())));
            } else if (s.confirmNo() != r.confirmNo() || !Objects.equals(s.paidDate(), r.paidDate())
                    || !Objects.equals(s.payDate(), r.payDate()) || !Objects.equals(s.payMonth(), r.payMonth())
                    || s.gross() != r.gross() || s.nontax() != r.nontax() || s.taxable() != r.taxable()
                    || !Objects.equals(s.incomeTax(), r.incomeTax()) || !Objects.equals(s.localTax(), r.localTax())
                    || !Objects.equals(s.incomeKind(), r.incomeKind())) {
                out.add(new Diff("CHANGED", r.runId(), r.empId(), r.empNo(), r.empName(), s.confirmNo(), r.confirmNo(),
                        r.gross() - s.gross(), n(r.incomeTax()) - n(s.incomeTax()), n(r.localTax()) - n(s.localTax())));
            }
        }
        for (Map.Entry<String, Src> e : b.entrySet()) {
            if (!a.containsKey(e.getKey())) {
                Src s = e.getValue();
                out.add(new Diff("REMOVED", s.runId(), s.empId(), s.empNo(), s.empName(), s.confirmNo(), null,
                        -s.gross(), -n(s.incomeTax()), -n(s.localTax())));
            }
        }
        return out;
    }

    /** 차이 요약(사원 이름·식별정보 없이 건수·금액만). */
    static String note(List<Diff> diffs) {
        long added = diffs.stream().filter(d -> "ADDED".equals(d.kind())).count();
        long removed = diffs.stream().filter(d -> "REMOVED".equals(d.kind())).count();
        long changed = diffs.stream().filter(d -> "CHANGED".equals(d.kind())).count();
        long gross = diffs.stream().mapToLong(Diff::grossDiff).sum();
        long income = diffs.stream().mapToLong(Diff::incomeTaxDiff).sum();
        long local = diffs.stream().mapToLong(Diff::localTaxDiff).sum();
        return "추가 " + added + "건·제외 " + removed + "건·변경 " + changed + "건, 지급액 " + signed(gross) + "원, 소득세 "
                + signed(income) + "원, 지방소득세 " + signed(local) + "원";
    }

    private static String signed(long v) {
        return (v > 0 ? "+" : "") + String.format("%,d", v);
    }

    /** 귀속월·지급월·소득 구분(급여 EARNED, 수기 원장 DAILY·BUSINESS·OTHER)별 줄. 소득 구분끼리 섞어 더하지 않는다. */
    static List<Line> lines(List<Src> snap) {
        Map<List<String>, List<Src>> groups = new TreeMap<>(Comparator.comparing((List<String> k) -> k.get(0))
                .thenComparing(k -> k.get(1)).thenComparing(k -> k.get(2)));
        for (Src s : snap) {
            LocalDate d = s.paidDate() != null ? s.paidDate() : s.payDate();
            String paidMonth = d == null ? "" : YearMonth.from(d).format(YM);
            String kind = s.incomeKind() == null ? PayPaymentDataService.INCOME_KIND : s.incomeKind();
            groups.computeIfAbsent(List.of(s.payMonth(), paidMonth, kind), k -> new ArrayList<>()).add(s);
        }
        return groups.entrySet().stream().map(e -> new Line(e.getKey().get(0), e.getKey().get(1), e.getKey().get(2),
                sum(e.getValue()))).toList();
    }

    static Sum sum(List<Src> rows) {
        long gross = 0;
        long nontax = 0;
        long taxable = 0;
        long income = 0;
        long local = 0;
        int unknown = 0;
        Map<Long, Long> taxByEmp = new LinkedHashMap<>();
        Set<Long> unknownEmps = new HashSet<>();
        for (Src s : rows) {
            gross = Math.addExact(gross, s.gross());
            nontax = Math.addExact(nontax, s.nontax());
            taxable = Math.addExact(taxable, s.taxable());
            if (s.incomeTax() == null || s.localTax() == null) {
                unknown++;
                unknownEmps.add(s.empId());
            }
            income = Math.addExact(income, n(s.incomeTax()));
            local = Math.addExact(local, n(s.localTax()));
            taxByEmp.merge(s.empId(), n(s.incomeTax()) + n(s.localTax()), Math::addExact);
        }
        // 시행령 제185조 제2항: 납부세액이 없는 자도 인원에 포함하고, 그 수를 따로 보인다(세액 미확인 사원은 세지 않는다).
        int noTax = (int) taxByEmp.entrySet().stream().filter(e -> e.getValue() == 0 && !unknownEmps.contains(e.getKey()))
                .count();
        return new Sum(rows.size(), taxByEmp.size(), noTax, gross, nontax, taxable, income, local, unknown);
    }

    private static Reconcile reconcile(List<Src> snap, List<Row> live, List<Adj> adjs) {
        return new Reconcile(sum(snap), sum(snapshot(live)),
                adjs.stream().filter(a -> a.basis() != null && a.excludedClause() == null).mapToLong(Adj::incomeTax).sum(),
                adjs.stream().filter(a -> a.basis() != null && a.excludedClause() == null).mapToLong(Adj::localTax).sum(),
                adjs.stream().filter(a -> a.basis() == null).mapToLong(Adj::incomeTax).sum(),
                adjs.stream().filter(a -> a.basis() == null).mapToLong(Adj::localTax).sum(),
                adjs.stream().filter(a -> a.basis() != null && a.excludedClause() != null).mapToLong(Adj::incomeTax).sum(),
                adjs.stream().filter(a -> a.basis() != null && a.excludedClause() != null).mapToLong(Adj::localTax).sum());
    }

    private Header find(String enterCd, long reportId) {
        Header h = store.header(enterCd, reportId);
        if (h == null) {
            throw PayrollInputException.notFound("신고서를 찾을 수 없어요.");
        }
        return h;
    }

    private Header editable(String enterCd, long reportId) {
        Header h = find(enterCd, reportId);
        if (CLOSED.equals(h.status())) {
            throw PayrollInputException.conflict("마감한 신고서는 바꿀 수 없어요. 수정 신고(새 버전)로 고쳐 주세요.");
        }
        return h;
    }

    private void touch(String enterCd, Header h, long lockNo, String note, AuthUser user) {
        if (store.touchDraft(enterCd, h.reportId(), lockNo, note, user.loginId()) == 0) {
            throw stale();
        }
    }

    private static PayrollInputException stale() {
        return PayrollInputException.conflict("다른 사람이 먼저 바꿨거나 마감했어요. 화면을 새로 불러와 주세요.");
    }

    private static long lock(LockReq req) {
        return lock(req == null ? null : req.lockNo());
    }

    private static long lock(Long lockNo) {
        if (lockNo == null) {
            throw PayrollInputException.badRequest("화면의 버전 번호(lockNo)가 필요해요.");
        }
        return lockNo;
    }

    private static boolean covers(CycleGrant g, LocalDate d) {
        return !d.isBefore(g.effectiveFrom()) && (g.effectiveTo() == null || !d.isAfter(g.effectiveTo()));
    }

    private static boolean overlaps(CycleGrant g, LocalDate from, LocalDate to) {
        return !g.effectiveFrom().isAfter(to) && (g.effectiveTo() == null || !g.effectiveTo().isBefore(from));
    }

    private static String key(Header h) {
        return h.siteCode() + "|" + h.periodFrom() + "|" + h.periodTo();
    }

    private static String label(Header h) {
        return (SEMIANNUAL.equals(h.cycle()) ? "반기 " : "월별 ") + h.periodFrom()
                + (h.periodFrom().equals(h.periodTo()) ? "" : "~" + h.periodTo());
    }

    private static long n(Long v) {
        return v == null ? 0 : v;
    }

    private static YearMonth ym(String yyyymm) {
        return YearMonth.parse(yyyymm, YM);
    }

    private static String site(String v) {
        String s = v == null ? "" : v.strip();
        if (!SITE.matcher(s).matches()) {
            throw PayrollInputException.badRequest("사업장 코드가 올바르지 않아요.");
        }
        return s;
    }

    private static String cycle(String v) {
        String s = v == null || v.isBlank() ? MONTHLY : v.strip();
        if (!MONTHLY.equals(s) && !SEMIANNUAL.equals(s)) {
            throw PayrollInputException.badRequest("신고 주기는 월별(MONTHLY)이나 반기(SEMIANNUAL)예요.");
        }
        return s;
    }

    private static YearMonth month(String text, String label) {
        if (text == null || text.isBlank()) {
            throw PayrollInputException.badRequest(label + "을 입력해 주세요.");
        }
        try {
            return YearMonth.parse(text.strip());
        } catch (DateTimeParseException e) {
            throw PayrollInputException.badRequest(label + "은 YYYY-MM 형식이에요.");
        }
    }

    private static String text(String v, String label, int max) {
        String s = optional(v, label, max);
        if (s == null) {
            throw PayrollInputException.badRequest(label + "을(를) 입력해 주세요.");
        }
        return s;
    }

    private static String optional(String v, String label, int max) {
        String s = v == null ? "" : v.strip();
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > max) {
            throw PayrollInputException.badRequest(label + "은(는) " + max + "자까지예요.");
        }
        return s;
    }
}
