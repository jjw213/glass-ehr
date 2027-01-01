package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.PayPaymentDataStore.Basis;
import com.glassehr.payroll.PayPaymentDataStore.Manual;
import com.glassehr.payroll.PayPaymentDataStore.PayerMap;
import com.glassehr.payroll.PayPaymentDataStore.Payment;
import com.glassehr.payroll.PayPaymentDataStore.RunRef;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 원천세·간이지급명세서 공통 지급 자료(#554, docs/withholding-design.md 1장)와 사업장 → 지급자 매핑.
 * 두 업무가 같은 확정 급여를 읽는다. 급여 계산·대장·누계·사원 원본은 바꾸지 않는다. 날짜는 Asia/Seoul 기준.
 */
@Service
public class PayPaymentDataService {

    /** 1단계 대상 소득 구분(설계 1장): 일용이 아닌 근로소득. */
    static final String INCOME_KIND = "EARNED";
    /** 수기 지급 원장(#561)에서 온 지급 건의 차수 종류. runId 는 -entryId(음수), confirmNo 는 개정번호. */
    static final String MANUAL_RUN_KIND = "MANUAL";
    /** 한 번에 조회할 수 있는 최대 개월 수(조회 범위 제한). */
    static final int MAX_MONTHS = 24;
    private static final Pattern BIZ_NO = Pattern.compile("^[0-9]{10}$");
    private static final Pattern SITE = Pattern.compile("^S[0-9]{2}$");
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

    private final PayPaymentDataStore store;
    private final PrivacyAccessLogger privacy;
    private final Clock clock;

    @Autowired
    public PayPaymentDataService(PayPaymentDataStore store, PrivacyAccessLogger privacy) {
        this(store, privacy, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    PayPaymentDataService(PayPaymentDataStore store, PrivacyAccessLogger privacy, Clock clock) {
        this.store = store;
        this.privacy = privacy;
        this.clock = clock;
    }

    /**
     * 지급 건 한 줄. paidDate = 차수가 지급(PAID) 단계로 표시된 경우의 지급일, withholdDate = 징수일,
     * deemedDate = 법정 지급의제일(기준 자료 미확보라 아직 계산하지 않고 null). review·error 가 있으면 마감을 막는다.
     */
    public record Row(long runId, int confirmNo, String runKind, String runName, String calcMode, String stage,
            long empId, String empNo, String empName, String siteCode, String siteName, String payMonth,
            LocalDate payDate, LocalDate paidDate, LocalDate withholdDate, LocalDate deemedDate, String incomeKind,
            long gross, long nontax, long taxable, Long incomeTax, Long localTax, Long mapId, String payerName,
            String payerBizNo, String submitterName, String submitterBizNo, String taxPlace, List<String> reviews,
            String error) {
    }

    /** 합계. 세액은 확인된 것만 더하고 미확인 건수를 따로 센다(0으로 채우지 않는다). 지방소득세는 국세와 따로. */
    public record Total(String siteCode, String siteName, int count, int empCount, long gross, long nontax, long taxable,
            long incomeTax, long localTax, int taxUnknown) {
    }

    /** 차수 단위 문제. kind = MISSING_CONFIRM(확정본 누락, 오류)·UNPAID(지급 여부 확인 필요, 검토). */
    public record Issue(String kind, long runId, String runName, String payMonth, LocalDate payDate, String message) {
    }

    public record View(String basis, String fromMonth, String toMonth, String siteCode, List<Row> rows,
            Total total, List<Total> siteTotals, List<Issue> errors, List<Issue> reviews, boolean blocked) {
    }

    @Transactional(readOnly = true)
    public View payments(AuthUser user, String basisText, String from, String to, String siteCode, String path) {
        Basis basis = basis(basisText);
        YearMonth fromMonth = month(from, "시작 월");
        YearMonth toMonth = month(to, "끝 월");
        if (toMonth.isBefore(fromMonth)) {
            throw PayrollInputException.badRequest("끝 월이 시작 월보다 앞이에요.");
        }
        if (fromMonth.plusMonths(MAX_MONTHS - 1L).isBefore(toMonth)) {
            throw PayrollInputException.badRequest("한 번에 " + MAX_MONTHS + "개월까지 조회할 수 있어요.");
        }
        String site = siteCode == null || siteCode.isBlank() ? null : siteCode.strip();
        if (site != null && !SITE.matcher(site).matches()) {
            throw PayrollInputException.badRequest("사업장 코드가 올바르지 않아요.");
        }
        String f = fromMonth.format(YM);
        String t = toMonth.format(YM);
        Collected c = collect(user.enterCd(), basis, f, t, site);
        List<Row> rows = c.rows();
        privacy.logEach(user, rows.stream().map(Row::empId).distinct().toList(), PrivacyAccessLog.Item.PAY_INFO,
                PrivacyAccessLog.Action.VIEW, path);
        return new View(basis.name(), f, t, site, rows, total(null, null, rows), siteTotals(rows), c.errors(),
                c.reviews(), c.blocked());
    }

    /** 판정한 지급 건과 차수 단위 문제. 원천징수이행상황신고서(#555)도 같은 판정을 쓴다. 조회 로그는 호출한 쪽이 남긴다. */
    record Collected(List<Row> rows, List<Issue> errors, List<Issue> reviews) {
        boolean blocked() {
            return !errors.isEmpty() || !reviews.isEmpty()
                    || rows.stream().anyMatch(r -> r.error() != null || !r.reviews().isEmpty());
        }
    }

    /** fromMonth·toMonth 는 YYYYMM. siteCode 가 null 이면 전체 사업장. 법인은 호출한 쪽이 세션에서 얻은 값. */
    Collected collect(String enterCd, Basis basis, String f, String t, String site) {
        List<Payment> payments = store.payments(enterCd, basis, f, t, site);
        List<PayerMap> maps = store.maps(enterCd);
        LocalDate today = LocalDate.now(clock);

        List<Row> rows = new ArrayList<>();
        for (Payment p : payments) {
            rows.add(row(p, maps, today));
        }
        // 급여 밖 소득(#561): 수기 지급 원장은 유효한 승인본만 같은 지급 자료로 바꾼다.
        for (Manual m : store.manualPayments(enterCd, basis, f, t, site)) {
            rows.add(manualRow(m, maps, today));
        }
        List<Issue> errors = new ArrayList<>();
        for (RunRef r : store.missingConfirm(enterCd, basis, f, t)) {
            errors.add(issue("MISSING_CONFIRM", r, "확정 단계인데 확정본(급여대장)이 없어요. 급여 차수에서 다시 확정해 주세요."));
        }
        List<Issue> reviews = new ArrayList<>();
        for (RunRef r : store.unpaidUpTo(enterCd, t, site)) {
            reviews.add(issue("UNPAID", r, "확정했지만 지급 단계가 아니에요. 실제 지급 여부와 지급의제 여부를 확인해 주세요."));
        }
        return new Collected(List.copyOf(rows), List.copyOf(errors), List.copyOf(reviews));
    }

    private Row row(Payment p, List<PayerMap> maps, LocalDate today) {
        List<String> reviews = new ArrayList<>();
        boolean paid = "PAID".equals(p.stage());
        // 확정은 지급 증빙이 아니다(설계 1장). 지급 단계로 표시된 차수만 지급일을 실제 지급일로 본다.
        LocalDate paidDate = paid ? p.payDate() : null;
        if (!paid) {
            reviews.add("지급 단계가 아니라 실제 지급 여부를 확인해야 해요.");
        } else if (p.payDate() != null && p.payDate().isAfter(today)) {
            reviews.add("지급 단계지만 지급일이 아직 오지 않았어요.");
        }
        // 소득세법 제127조 제1항: 원천징수의무자는 소득을 지급할 때 원천징수한다 → 징수일은 실제 지급일.
        LocalDate withholdDate = paidDate;
        if (p.incomeTax() == null || p.localTax() == null) {
            reviews.add("확정본에 소득세·지방소득세 줄이 없어 세액을 확인해야 해요.");
        }
        // 지급자는 확정 당시 사업장과 지급일로 찾는다(현재 소속으로 다시 배정하지 않는다).
        List<PayerMap> hit = payers(maps, p.siteCode(), p.payDate());
        String error = payerError(hit, p.siteCode(), "확정본에 사업장이 없어요.");
        PayerMap m = error == null ? hit.get(0) : null;
        return new Row(p.runId(), p.confirmNo(), p.runKind(), p.runName(), p.calcMode(), p.stage(), p.empId(),
                p.empNo(), p.empName(), p.siteCode(), p.siteName(), p.payMonth(), p.payDate(), paidDate, withholdDate,
                null, INCOME_KIND, p.gross(), p.nontax(), p.taxable(), p.incomeTax(), p.localTax(),
                m == null ? null : m.mapId(), m == null ? null : m.payerName(), m == null ? null : m.payerBizNo(),
                m == null ? null : m.submitterName(), m == null ? null : m.submitterBizNo(),
                m == null ? null : m.taxPlace(), List.copyOf(reviews), error);
    }

    /**
     * 수기 원장 승인본 → 지급 자료(#561). 승인본은 지급 증빙을 보고 적은 것이라 지급일을 실제 지급일로 보고, 징수일은 승인본에
     * 적은 값을 그대로 쓴다. 세액도 증빙대로 적은 값이라 미확인이 없다. 급여 차수와 섞이지 않게 runId = -entryId,
     * confirmNo = 개정번호. 지급자는 급여와 같이 사업장 + 지급일로 찾는다.
     */
    private static Row manualRow(Manual x, List<PayerMap> maps, LocalDate today) {
        List<String> reviews = new ArrayList<>();
        if (x.payDate().isAfter(today)) {
            reviews.add("지급일이 아직 오지 않은 승인본이에요. 실제 지급 여부를 확인해 주세요.");
        }
        List<PayerMap> hit = payers(maps, x.siteCode(), x.payDate());
        String error = payerError(hit, x.siteCode(), "원장 건에 사업장이 없어요.");
        PayerMap m = error == null ? hit.get(0) : null;
        return new Row(-x.entryId(), x.revNo(), MANUAL_RUN_KIND, "수기 원장 " + x.entryNo(), null, "APPROVED",
                x.empId(), x.empNo(), x.empName(), x.siteCode(), x.siteName(), x.payMonth(), x.payDate(), x.payDate(),
                x.withholdDate(), null, x.incomeKind(), x.gross(), x.nontax(), x.taxable(), x.incomeTax(),
                x.localTax(), m == null ? null : m.mapId(), m == null ? null : m.payerName(),
                m == null ? null : m.payerBizNo(), m == null ? null : m.submitterName(),
                m == null ? null : m.submitterBizNo(), m == null ? null : m.taxPlace(), List.copyOf(reviews), error);
    }

    private static List<PayerMap> payers(List<PayerMap> maps, String siteCode, LocalDate payDate) {
        return maps.stream().filter(m -> m.siteCode().equals(siteCode) && covers(m, payDate)).toList();
    }

    private static String payerError(List<PayerMap> hit, String siteCode, String noSite) {
        if (siteCode == null) {
            return noSite;
        }
        if (hit.isEmpty()) {
            return "지급일에 맞는 지급자 매핑이 없어요(" + siteCode + ").";
        }
        if (hit.size() > 1) {
            return "지급일에 지급자 매핑이 둘 이상이에요(" + siteCode + ").";
        }
        return null;
    }

    private static boolean covers(PayerMap m, LocalDate d) {
        return d != null && !d.isBefore(m.effectiveFrom()) && (m.effectiveTo() == null || !d.isAfter(m.effectiveTo()));
    }

    private static Total total(String siteCode, String siteName, List<Row> rows) {
        long gross = 0;
        long nontax = 0;
        long taxable = 0;
        long income = 0;
        long local = 0;
        int unknown = 0;
        for (Row r : rows) {
            gross = Math.addExact(gross, r.gross());
            nontax = Math.addExact(nontax, r.nontax());
            taxable = Math.addExact(taxable, r.taxable());
            if (r.incomeTax() == null || r.localTax() == null) {
                unknown++;
            }
            income = Math.addExact(income, r.incomeTax() == null ? 0 : r.incomeTax());
            local = Math.addExact(local, r.localTax() == null ? 0 : r.localTax());
        }
        int emps = (int) rows.stream().map(Row::empId).distinct().count();
        return new Total(siteCode, siteName, rows.size(), emps, gross, nontax, taxable, income, local, unknown);
    }

    private static List<Total> siteTotals(List<Row> rows) {
        Map<String, List<Row>> bySite = new LinkedHashMap<>();
        rows.stream().sorted(java.util.Comparator.comparing(r -> String.valueOf(r.siteCode())))
                .forEach(r -> bySite.computeIfAbsent(String.valueOf(r.siteCode()), k -> new ArrayList<>()).add(r));
        return bySite.values().stream().map(l -> total(l.get(0).siteCode(), l.get(0).siteName(), l)).toList();
    }

    private static Issue issue(String kind, RunRef r, String message) {
        return new Issue(kind, r.runId(), r.runName(), r.payMonth(), r.payDate(), message);
    }

    private static Basis basis(String text) {
        if (text == null || text.isBlank()) {
            return Basis.PAY_MONTH;
        }
        try {
            return Basis.valueOf(text.strip());
        } catch (IllegalArgumentException e) {
            throw PayrollInputException.badRequest("기간 기준은 귀속월(PAY_MONTH)이나 지급일(PAY_DATE)이에요.");
        }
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

    // ---- 지급자 매핑 ----

    /** 저장 요청. mapId 가 있으면 수정. */
    public record MapSave(Long mapId, String siteCode, String payerName, String payerBizNo, String submitterName,
            String submitterBizNo, String taxPlace, String basis, LocalDate effectiveFrom, LocalDate effectiveTo) {
        /** 경로의 id 로 바꾼 요청(본문의 mapId 는 믿지 않는다). */
        public MapSave withId(Long id) {
            return new MapSave(id, siteCode, payerName, payerBizNo, submitterName, submitterBizNo, taxPlace, basis,
                    effectiveFrom, effectiveTo);
        }
    }

    @Transactional(readOnly = true)
    public List<PayerMap> maps(AuthUser user) {
        return store.maps(user.enterCd());
    }

    @Transactional(readOnly = true)
    public List<PayPaymentDataStore.Site> sites(AuthUser user) {
        return store.sites(user.enterCd());
    }

    @Transactional
    public List<PayerMap> saveMap(AuthUser user, MapSave req) {
        String enterCd = user.enterCd();
        PayerMap m = validate(req);
        if (req.mapId() != null) {
            PayerMap old = store.find(enterCd, req.mapId());
            if (old == null) {
                throw PayrollInputException.notFound("지급자 매핑을 찾을 수 없어요.");
            }
            if (!old.siteCode().equals(m.siteCode())) {
                throw PayrollInputException.badRequest("사업장은 바꿀 수 없어요. 새 매핑으로 등록해 주세요.");
            }
        }
        if (!store.lockSite(enterCd, m.siteCode())) {
            throw PayrollInputException.badRequest("이 법인에 없는 사업장이에요.");
        }
        if (!store.overlapping(enterCd, m.siteCode(), m.effectiveFrom(), m.effectiveTo(), req.mapId()).isEmpty()) {
            throw PayrollInputException.conflict("같은 사업장에 기간이 겹치는 지급자 매핑이 있어요.");
        }
        if (req.mapId() == null) {
            store.insert(enterCd, m, user.loginId());
        } else {
            store.update(enterCd, m, user.loginId());
        }
        return store.maps(enterCd);
    }

    @Transactional
    public List<PayerMap> deleteMap(AuthUser user, long mapId) {
        if (store.delete(user.enterCd(), mapId) == 0) {
            throw PayrollInputException.notFound("지급자 매핑을 찾을 수 없어요.");
        }
        return store.maps(user.enterCd());
    }

    private static PayerMap validate(MapSave r) {
        if (r == null) {
            throw PayrollInputException.badRequest("내용을 입력해 주세요.");
        }
        String site = text(r.siteCode(), "사업장", 3);
        if (!SITE.matcher(site).matches()) {
            throw PayrollInputException.badRequest("사업장 코드가 올바르지 않아요.");
        }
        String payerBiz = bizNo(r.payerBizNo(), "지급자 사업자등록번호");
        String submitterBiz = bizNo(r.submitterBizNo(), "제출자 사업자등록번호");
        if (r.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 입력해 주세요.");
        }
        if (r.effectiveTo() != null && r.effectiveTo().isBefore(r.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일이 시작일보다 앞이에요.");
        }
        return new PayerMap(r.mapId() == null ? 0 : r.mapId(), site, null, text(r.payerName(), "지급자 이름", 100),
                payerBiz, text(r.submitterName(), "제출자 이름", 100), submitterBiz, text(r.taxPlace(), "납세지", 200),
                text(r.basis(), "근거", 500), r.effectiveFrom(), r.effectiveTo());
    }

    private static String bizNo(String v, String label) {
        String s = v == null ? "" : v.replace("-", "").strip();
        if (!BIZ_NO.matcher(s).matches()) {
            throw PayrollInputException.badRequest(label + "는 숫자 10자리예요.");
        }
        return s;
    }

    private static String text(String v, String label, int max) {
        String s = v == null ? "" : v.strip();
        if (s.isEmpty()) {
            throw PayrollInputException.badRequest(label + "을(를) 입력해 주세요.");
        }
        if (s.length() > max) {
            throw PayrollInputException.badRequest(label + "은(는) " + max + "자까지예요.");
        }
        return s;
    }
}
