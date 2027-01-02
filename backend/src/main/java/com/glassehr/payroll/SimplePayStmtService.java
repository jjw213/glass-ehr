package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.PayPaymentDataService.Collected;
import com.glassehr.payroll.PayPaymentDataService.Issue;
import com.glassehr.payroll.PayPaymentDataService.Row;
import com.glassehr.payroll.PayPaymentDataStore.Basis;
import com.glassehr.payroll.PayPaymentDataStore.PayerMap;
import com.glassehr.payroll.SimplePayStmtStore.Ack;
import com.glassehr.payroll.SimplePayStmtStore.EmpInfo;
import com.glassehr.payroll.SimplePayStmtStore.Header;
import com.glassehr.payroll.SimplePayStmtStore.Src;
import com.glassehr.payroll.SimplePayStmtStore.WhtSrc;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근로소득 간이지급명세서 제출자별 검증·마감과 재생성(#556, docs/withholding-design.md 3장 간이지급명세서·5장 4번).
 *
 * <ul>
 * <li>작업 단위: 법인(세션)·제출자(지급자 매핑의 제출자 사업자등록번호)·소득 구분(1단계 근로소득, 일용 제외 — 소득세법
 *     제164조의3 제1항 제1호)·대상 기간. 대상 기간은 {@link WithholdingFilingRules#statementPeriod}(legal_rate:
 *     2026년 지급분 반기, 2027년 지급분부터 월별).</li>
 * <li>지급월: 실제 지급일의 달. 소득세법 제135조 제1항: 1~11월분 근로소득을 그 해 12월 31일까지 지급하지 않으면 12월에
 *     지급한 것으로 본다({@link WithholdingFilingRules#statementPayMonth}). 이후 실제로 지급한 건은 다음 해 명세서에 다시
 *     넣지 않고 '의제로 이미 제출' 로 잇는다(중복 방지). 원천세 징수일(실제 지급일)에는 이 의제를 복사하지 않는다.</li>
 * <li>검증은 제출자 묶음 안에서만 한다. 다른 제출자의 합계로 상쇄하지 않고, 막는 항목은 그 묶음만 막는다.</li>
 * <li>원천세(#555 신고서 최신 버전)와 지급 건별로 비교해 기간·의제·금액 차이를 사유·금액으로 보인다. 의제로 생긴 기간
 *     차이는 안내, 그 밖의 차이는 확인 사유를 남길 때까지 마감을 막는다.</li>
 * <li>상태 DRAFT → VERIFIED → CLOSED, lock_no 로 오래된 화면·동시 마감 거부. 마감 후 재생성은 이전 본을 잇는 새 버전.</li>
 * </ul>
 * 급여 계산·대장·누계·사원 원본은 바꾸지 않는다. 주민번호는 등록·형식 상태만 보고 원문을 다루지 않는다.
 * 공식 서식 출력·전자제출 파일은 규격 미확보로 없다(설계 2장·5장 8번).
 */
@Service
public class SimplePayStmtService {

    static final String DRAFT = "DRAFT";
    static final String VERIFIED = "VERIFIED";
    static final String CLOSED = "CLOSED";
    static final String INCOME_KIND = PayPaymentDataService.INCOME_KIND;
    /** 확인 사유를 남길 수 있는(남겨야 마감되는) 차이 종류. */
    static final Set<String> ACK_KINDS = Set.of("WHT_MISSING", "WHT_ONLY", "AMOUNT", "PERIOD", "DUPLICATE");
    private static final Pattern BIZ_NO = Pattern.compile("^[0-9]{10}$");
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

    private final SimplePayStmtStore store;
    private final PayPaymentDataService payments;
    private final PayPaymentDataStore payStore;
    private final WithholdingFilingRules rules;
    private final PrivacyAccessLogger privacy;

    public SimplePayStmtService(SimplePayStmtStore store, PayPaymentDataService payments, PayPaymentDataStore payStore,
            WithholdingFilingRules rules, PrivacyAccessLogger privacy) {
        this.store = store;
        this.payments = payments;
        this.payStore = payStore;
        this.rules = rules;
        this.privacy = privacy;
    }

    /** 소득자별 명세. idStatus = OK·MISSING·INVALID(주민번호 원문 없이 상태만). */
    public record Earner(long empId, String empNo, String empName, String idStatus, int count, int deemedCount,
            long gross, long nontax, long taxable) {
    }

    public record Sum(int count, int empCount, int deemedCount, long gross, long nontax, long taxable) {
    }

    /** level: ERROR·REVIEW(마감을 막는다), WARN(안내). */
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

    /**
     * 원천세 집계와의 차이. kind: DEEMED(의제로 생긴 기간 차이, 안내)·WHT_MISSING(원천세에 없음)·WHT_ONLY(원천세에만 있음)·
     * AMOUNT(금액 차이)·PERIOD(지급월 차이)·WHT_DRAFT(원천세 신고서 미마감, 안내). amount = 명세서 − 원천세 지급액.
     */
    public record Gap(String kind, String reason, long runId, long empId, String empNo, String empName,
            String stmtMonth, String whtPeriod, Long whtReportId, long stmtGross, long whtGross, long amount,
            boolean blocking, String ackReason) {
        boolean unresolved() {
            return blocking && ackReason == null;
        }
    }

    /** 의제 지급으로 이전 기간 명세서에 넣은 건을 이 기간에 실제 지급한 것(다시 넣지 않는다). */
    public record Linked(long runId, long empId, String empNo, String empName, String payMonth, LocalDate paidDate,
            String stmtMonth, long gross) {
    }

    /** 소득자 단위 차이(재생성 검토·마감 후 변경). kind = ADDED·REMOVED·CHANGED. */
    public record EarnerDiff(String kind, long empId, String empNo, String empName, long beforeGross,
            long afterGross, long grossDiff, long nontaxDiff, long taxableDiff) {
    }

    public record Detail(Header stmt, String submitterName, LocalDate deadline, List<Earner> earners, Sum total,
            List<Src> sources, List<Gap> gaps, List<Linked> linked, List<EarnerDiff> parentDiffs,
            List<EarnerDiff> liveDiffs, List<Ack> acks, List<Check> checks, boolean closable, boolean latest,
            boolean changedAfterClose) {
    }

    /** 목록 한 줄: 제출자·기간 묶음과 최신 명세서(없으면 null). */
    public record Unit(String submitterBizNo, String submitterName, String periodFrom, String periodTo,
            LocalDate deadline, int liveCount, long liveGross, Header latest, int versions, boolean changedAfterClose) {
    }

    public record CreateReq(String submitterBizNo, String period, String reason) {
    }

    public record LockReq(Long lockNo) {
    }

    public record AckReq(Long lockNo, String diffKind, Long runId, Long empId, String reason) {
    }

    // ---- 조회 ----

    /** 지급월이 든 대상 기간의 제출자별 묶음. 목록은 건수·합계만 보여 개인별 조회 로그를 남기지 않는다. */
    @Transactional(readOnly = true)
    public List<Unit> units(AuthUser user, String period) {
        String enterCd = user.enterCd();
        YearMonth[] p = period(month(period, "대상 기간"));
        String f = p[0].format(YM);
        String t = p[1].format(YM);
        Live live = live(enterCd, f, t);
        Map<String, String> names = submitters(live.maps());
        List<Header> headers = store.headers(enterCd, f, t).stream()
                .filter(h -> h.periodFrom().equals(f) && h.periodTo().equals(t)).toList();
        Set<String> bizNos = new TreeSet<>(names.keySet());
        headers.forEach(h -> bizNos.add(h.submitterBizNo()));
        LocalDate deadline = rules.statementDeadline(p[1]).orElse(null);
        List<Unit> out = new ArrayList<>();
        for (String biz : bizNos) {
            List<Cand> mine = live.included().stream().filter(c -> biz.equals(c.row().submitterBizNo())).toList();
            List<Header> hs = headers.stream().filter(h -> h.submitterBizNo().equals(biz)).toList();
            Header latest = hs.stream().max(Comparator.comparingInt(Header::versionNo)).orElse(null);
            boolean changed = latest != null && CLOSED.equals(latest.status())
                    && changed(store.sources(enterCd, latest.stmtId()), snapshot(mine));
            out.add(new Unit(biz, names.get(biz), f, t, deadline, mine.size(),
                    mine.stream().mapToLong(c -> c.row().gross()).sum(), latest, hs.size(), changed));
        }
        return out;
    }

    /** 같은 제출자·기간의 모든 버전(재생성 이력). */
    @Transactional(readOnly = true)
    public List<Header> history(AuthUser user, long stmtId) {
        Header h = find(user.enterCd(), stmtId);
        return store.overlapping(user.enterCd(), h.submitterBizNo(), h.incomeKind(), h.periodFrom(), h.periodTo());
    }

    @Transactional(readOnly = true)
    public Detail detail(AuthUser user, long stmtId, String path) {
        return detailOf(user, find(user.enterCd(), stmtId), path);
    }

    // ---- 작성·재생성 ----

    /** 새 명세서(1번째 버전) 또는 마감본이 있으면 재생성(다음 버전, 사유 필수). 같은 묶음은 작성 중 하나만. */
    @Transactional
    public Detail create(AuthUser user, CreateReq req, String path) {
        if (req == null) {
            throw PayrollInputException.badRequest("내용을 입력해 주세요.");
        }
        String enterCd = user.enterCd();
        String biz = bizNo(req.submitterBizNo());
        YearMonth[] p = period(month(req.period(), "대상 기간"));
        String f = p[0].format(YM);
        String t = p[1].format(YM);
        if (!store.lockSubmitter(enterCd, biz)) {
            throw PayrollInputException.badRequest("지급자 매핑에 등록된 제출자가 아니에요.");
        }
        List<Header> existing = store.overlapping(enterCd, biz, INCOME_KIND, f, t);
        for (Header h : existing) {
            if (!h.periodFrom().equals(f) || !h.periodTo().equals(t)) {
                throw PayrollInputException.conflict("같은 제출자에 기간이 겹치는 다른 명세서가 있어요(" + h.periodFrom()
                        + "~" + h.periodTo() + ").");
            }
            if (!CLOSED.equals(h.status())) {
                throw PayrollInputException.conflict("작성 중인 명세서(" + h.versionNo() + "번째 버전)가 있어요. 그 명세서를 이어서 작성해 주세요.");
            }
        }
        Header parent = existing.stream().max(Comparator.comparingInt(Header::versionNo)).orElse(null);
        String reason = parent == null ? null : text(req.reason(), "재생성 사유", 500);
        List<Src> snap = snapshot(live(enterCd, f, t).of(biz));
        String note = parent == null ? null : note(earnerDiff(store.sources(enterCd, parent.stmtId()), snap));
        long id = store.insert(enterCd, biz, INCOME_KIND, f, t, parent == null ? 1 : parent.versionNo() + 1,
                parent == null ? null : parent.stmtId(), reason, note, user.loginId());
        store.replaceSources(enterCd, id, snap);
        if (parent != null) {
            store.copyAcks(enterCd, parent.stmtId(), id, user.loginId());
        }
        return detailOf(user, find(enterCd, id), path);
    }

    /** 원본을 다시 읽어 사본을 바꾼다(검증 무효). */
    @Transactional
    public Detail refresh(AuthUser user, long stmtId, LockReq req, String path) {
        String enterCd = user.enterCd();
        Header h = editable(enterCd, stmtId);
        List<Src> snap = snapshot(live(enterCd, h.periodFrom(), h.periodTo()).of(h.submitterBizNo()));
        String note = h.parentId() == null ? null : note(earnerDiff(store.sources(enterCd, h.parentId()), snap));
        touch(enterCd, h, lock(req), note, user);
        store.replaceSources(enterCd, stmtId, snap);
        return detailOf(user, find(enterCd, stmtId), path);
    }

    /** 원천세 차이·중복 지급 건의 확인 사유(검증 무효). */
    @Transactional
    public Detail addAck(AuthUser user, long stmtId, AckReq req, String path) {
        if (req == null || req.runId() == null || req.empId() == null) {
            throw PayrollInputException.badRequest("확인할 차이를 골라 주세요.");
        }
        String enterCd = user.enterCd();
        Header h = editable(enterCd, stmtId);
        String kind = req.diffKind() == null ? "" : req.diffKind().strip();
        if (!ACK_KINDS.contains(kind)) {
            throw PayrollInputException.badRequest("확인 사유를 남길 수 없는 차이 종류예요.");
        }
        String reason = text(req.reason(), "확인 사유", 500);
        if (store.acks(enterCd, stmtId).stream().anyMatch(a -> a.diffKind().equals(kind)
                && a.runId() == req.runId() && a.empId() == req.empId())) {
            throw PayrollInputException.conflict("이미 확인 사유를 남긴 차이예요.");
        }
        touch(enterCd, h, lock(req.lockNo()), null, user);
        store.insertAck(enterCd, stmtId, kind, req.runId(), req.empId(), reason, user.loginId());
        return detailOf(user, find(enterCd, stmtId), path);
    }

    @Transactional
    public Detail deleteAck(AuthUser user, long stmtId, long ackId, Long lockNo, String path) {
        String enterCd = user.enterCd();
        Header h = editable(enterCd, stmtId);
        touch(enterCd, h, lock(lockNo), null, user);
        if (store.deleteAck(enterCd, stmtId, ackId) == 0) {
            throw PayrollInputException.notFound("확인 사유를 찾을 수 없어요.");
        }
        return detailOf(user, find(enterCd, stmtId), path);
    }

    // ---- 검증·마감 ----

    @Transactional
    public Detail verify(AuthUser user, long stmtId, LockReq req, String path) {
        String enterCd = user.enterCd();
        Header h = editable(enterCd, stmtId);
        long lockNo = lock(req);
        if (h.lockNo() != lockNo) {
            throw stale();
        }
        Detail d = detailOf(user, h, path);
        if (d.closable() && DRAFT.equals(h.status())) {
            if (store.markVerified(enterCd, stmtId, lockNo, user.loginId()) == 0) {
                throw stale();
            }
            return detailOf(user, find(enterCd, stmtId), path);
        }
        return d;
    }

    /** 제출자를 잠그고 검증 완료 상태·lock_no·원본 목록·확정번호·원천세 차이를 다시 비교한 뒤 마감한다. */
    @Transactional
    public Detail close(AuthUser user, long stmtId, LockReq req, String path) {
        String enterCd = user.enterCd();
        long lockNo = lock(req);
        Header h = find(enterCd, stmtId);
        store.lockSubmitter(enterCd, h.submitterBizNo());
        h = find(enterCd, stmtId);
        if (CLOSED.equals(h.status())) {
            throw PayrollInputException.conflict("이미 마감한 명세서예요. 화면을 새로 불러와 주세요.");
        }
        if (h.lockNo() != lockNo) {
            throw stale();
        }
        if (!VERIFIED.equals(h.status())) {
            throw PayrollInputException.conflict("검증을 먼저 마쳐 주세요.");
        }
        Detail d = detailOf(user, h, path);
        if (!d.closable()) {
            Check first = d.checks().stream().filter(SimplePayStmtService::blocking).findFirst().orElseThrow();
            throw PayrollInputException.conflict("마감 직전에 다시 확인했더니 막는 항목이 있어요: " + first.message());
        }
        if (store.markClosed(enterCd, stmtId, lockNo, user.loginId()) == 0) {
            throw stale();
        }
        return detailOf(user, find(enterCd, stmtId), path);
    }

    // ---- 지급 건 판정 ----

    /** 지급 건 하나의 명세서 지급월 판정. */
    record Cand(Row row, String stmtMonth, boolean deemed, List<String> reviews) {
    }

    /** 대상 기간 판정 결과. included = 이 기간 명세서에 넣을 건, linked = 의제로 이전 기간에 넣은 실제 지급 건. */
    record Live(List<Cand> included, List<Cand> linked, List<Issue> errors, List<PayerMap> maps) {
        List<Cand> of(String biz) {
            return included.stream().filter(c -> biz.equals(c.row().submitterBizNo())).toList();
        }
    }

    /**
     * [f, t] 기간 명세서 대상. 실제 지급일(확정본 지급일)이 기간 안인 건 + 기간에 12월이 있으면 그 해 1~11월 귀속분 가운데
     * 12월 31일까지 지급하지 않은 건(소득세법 제135조 제1항 지급 의제). 의제로 12월에 넣은 건은 실제 지급월 명세서에서 뺀다.
     */
    Live live(String enterCd, String f, String t) {
        Collected byPaid = payments.collect(enterCd, Basis.PAY_DATE, f, t, null);
        Map<String, Row> rows = new LinkedHashMap<>();
        byPaid.rows().forEach(r -> rows.put(key(r.runId(), r.empId()), r));
        List<Issue> errors = new ArrayList<>(byPaid.errors());
        YearMonth to = ym(t);
        if (to.getMonth() == Month.DECEMBER) {
            int y = to.getYear();
            Collected earned = payments.collect(enterCd, Basis.PAY_MONTH, y + "01", y + "11", null);
            LocalDate yearEnd = LocalDate.of(y, 12, 31);
            for (Row r : earned.rows()) {
                LocalDate eff = effective(r);
                if (eff == null || eff.isAfter(yearEnd)) {
                    rows.putIfAbsent(key(r.runId(), r.empId()), r);
                }
            }
            for (Issue i : earned.errors()) {
                if (errors.stream().noneMatch(e -> e.runId() == i.runId())) {
                    errors.add(i);
                }
            }
        }
        List<Cand> included = new ArrayList<>();
        List<Cand> linked = new ArrayList<>();
        for (Row r : rows.values()) {
            Cand c = judge(r);
            if (c.stmtMonth().compareTo(f) >= 0 && c.stmtMonth().compareTo(t) <= 0) {
                included.add(c);
            } else if (c.stmtMonth().compareTo(f) < 0) {
                linked.add(c);
            }
        }
        return new Live(List.copyOf(included), List.copyOf(linked), List.copyOf(errors), payStore.maps(enterCd));
    }

    /** 지급 단계(PAID)면 실제 지급일, 아니면 확정본의 지급 예정일. */
    private static LocalDate effective(Row r) {
        return r.paidDate() != null ? r.paidDate() : r.payDate();
    }

    static Cand judge(Row r) {
        YearMonth earned = ym(r.payMonth());
        LocalDate eff = effective(r);
        LocalDate yearEnd = LocalDate.of(earned.getYear(), 12, 31);
        // 소득세법 제135조 제1항: 1~11월분을 그 해 12월 31일까지 지급하지 않으면 12월 31일 지급 의제.
        boolean deemed = earned.getMonth() != Month.DECEMBER && (eff == null || eff.isAfter(yearEnd));
        List<String> reviews = r.reviews();
        if (deemed && r.paidDate() == null) {
            // 지급 예정일이 해를 넘기면 실제 지급 여부와 관계없이 12월 지급 의제라 '지급 여부 확인' 검토는 필요 없다.
            reviews = reviews.stream().filter(v -> !v.startsWith("지급 단계가 아니라")).toList();
        }
        YearMonth stmt = WithholdingFilingRules.statementPayMonth(earned, deemed ? r.paidDate() : eff);
        return new Cand(r, stmt.format(YM), deemed, reviews);
    }

    // ---- 내부 ----

    private Detail detailOf(AuthUser user, Header h, String path) {
        String enterCd = user.enterCd();
        List<Src> snap = store.sources(enterCd, h.stmtId());
        List<Ack> acks = store.acks(enterCd, h.stmtId());
        Live all = live(enterCd, h.periodFrom(), h.periodTo());
        List<Cand> mine = all.of(h.submitterBizNo());
        List<EarnerDiff> liveDiffs = changed(snap, snapshot(mine)) ? earnerDiff(snap, snapshot(mine)) : List.of();
        boolean sourceChanged = changed(snap, snapshot(mine));
        List<EarnerDiff> parentDiffs = h.parentId() == null ? List.of()
                : earnerDiff(store.sources(enterCd, h.parentId()), snap);
        boolean latest = store.overlapping(enterCd, h.submitterBizNo(), h.incomeKind(), h.periodFrom(), h.periodTo())
                .stream().allMatch(o -> o.versionNo() <= h.versionNo());
        boolean closed = CLOSED.equals(h.status());
        LocalDate deadline = rules.statementDeadline(ym(h.periodTo())).orElse(null);
        Set<Long> empIds = new TreeSet<>();
        snap.forEach(s -> empIds.add(s.empId()));
        mine.forEach(c -> empIds.add(c.row().empId()));
        Map<Long, EmpInfo> infos = new HashMap<>();
        if (!empIds.isEmpty()) {
            store.empInfos(enterCd, empIds).forEach(i -> infos.put(i.empId(), i));
        }
        List<Linked> linked = all.linked().stream().filter(c -> h.submitterBizNo().equals(c.row().submitterBizNo()))
                .map(c -> new Linked(c.row().runId(), c.row().empId(), c.row().empNo(), c.row().empName(),
                        c.row().payMonth(), c.row().paidDate(), c.stmtMonth(), c.row().gross()))
                .toList();
        List<Gap> gaps = gaps(enterCd, h, snap, linked, acks, all.maps());
        List<Check> checks = closed ? List.of()
                : checks(h, snap, all, mine, infos, gaps, acks, sourceChanged, liveDiffs, deadline);
        boolean closable = !closed && checks.stream().noneMatch(SimplePayStmtService::blocking);
        privacy.logEach(user, List.copyOf(empIds), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, path);
        return new Detail(h, submitters(all.maps()).get(h.submitterBizNo()), deadline, earners(snap, infos),
                sum(snap), snap, gaps, linked, parentDiffs, liveDiffs, acks, checks, closable, latest,
                closed && latest && sourceChanged);
    }

    private List<Check> checks(Header h, List<Src> snap, Live all, List<Cand> mine, Map<Long, EmpInfo> infos,
            List<Gap> gaps, List<Ack> acks, boolean sourceChanged, List<EarnerDiff> liveDiffs, LocalDate deadline) {
        String biz = h.submitterBizNo();
        List<Check> out = new ArrayList<>();
        // 제출자 등록정보: 기간 동안 이 제출자로 등록된 매핑의 제출자 이름이 하나여야 한다.
        LocalDate from = ym(h.periodFrom()).atDay(1);
        LocalDate to = ym(h.periodTo()).atEndOfMonth();
        List<PayerMap> myMaps = all.maps().stream().filter(m -> m.submitterBizNo().equals(biz)
                && !m.effectiveFrom().isAfter(to) && (m.effectiveTo() == null || !m.effectiveTo().isBefore(from)))
                .toList();
        if (myMaps.isEmpty()) {
            out.add(new Check("ERROR", "SUBMITTER_NOT_REGISTERED", "대상 기간에 유효한 이 제출자의 지급자 매핑이 없어요.", null, null));
        } else if (myMaps.stream().map(PayerMap::submitterName).distinct().count() > 1) {
            out.add(new Check("REVIEW", "SUBMITTER_NAME", "같은 제출자 사업자등록번호에 제출자 이름이 다르게 등록돼 있어요. 지급자 매핑을 확인해 주세요.",
                    null, null));
        }
        for (Issue i : all.errors()) {
            out.add(new Check("ERROR", i.kind(), i.runName() + " (" + i.payMonth() + ") — " + i.message(), i.runId(), null));
        }
        // 사업장 매핑이 없어 제출자를 정할 수 없는 건: 그 사업장을 이 제출자로 매핑한 적이 있거나 사업장 매핑이 아예 없으면 막는다.
        Set<String> mySites = new HashSet<>();
        Set<String> mappedSites = new HashSet<>();
        all.maps().forEach(m -> {
            mappedSites.add(m.siteCode());
            if (m.submitterBizNo().equals(biz)) {
                mySites.add(m.siteCode());
            }
        });
        for (Cand c : all.included()) {
            Row r = c.row();
            if (r.submitterBizNo() == null && (r.siteCode() == null || mySites.contains(r.siteCode())
                    || !mappedSites.contains(r.siteCode()))) {
                out.add(new Check("ERROR", "UNASSIGNED", who(r) + "제출자를 정할 수 없어요 — " + r.error(), r.runId(),
                        r.empId(), r.empName()));
            }
        }
        for (Cand c : mine) {
            Row r = c.row();
            if (r.error() != null) {
                out.add(new Check("ERROR", "ROW_ERROR", who(r) + r.error(), r.runId(), r.empId(), r.empName()));
            }
            for (String v : c.reviews()) {
                out.add(new Check("REVIEW", "ROW_REVIEW", who(r) + v, r.runId(), r.empId(), r.empName()));
            }
            if (r.payDate() == null && r.paidDate() == null && !c.deemed()) {
                out.add(new Check("ERROR", "NO_PAY_DATE", who(r) + "지급일이 없어요.", r.runId(), r.empId(), r.empName()));
            }
        }
        for (Src s : snap) {
            String who = "(" + s.empNo() + ") ";
            // 급여·비과세 분류: 지급액 = 비과세 + 과세 대상이어야 하고 음수가 없어야 한다.
            if (s.gross() < 0 || s.nontax() < 0 || s.taxable() < 0 || s.gross() != s.nontax() + s.taxable()) {
                out.add(new Check("ERROR", "AMOUNT_SPLIT", who + "지급액(" + s.gross() + ")이 비과세(" + s.nontax()
                        + ")와 과세 대상(" + s.taxable() + ")의 합과 맞지 않아요.", s.runId(), s.empId(), s.empName()));
            }
        }
        for (Long empId : snap.stream().map(Src::empId).distinct().toList()) {
            Src s = snap.stream().filter(x -> x.empId() == empId).findFirst().orElseThrow();
            String who = "(" + s.empNo() + ") ";
            EmpInfo info = infos.get(empId);
            // 소득자 식별정보(필수값): 주민등록번호가 없거나 형식이 맞지 않으면 그 묶음을 막는다.
            if (info == null || "MISSING".equals(info.idStatus())) {
                out.add(new Check("ERROR", "ID_MISSING", who + "소득자 주민등록번호가 등록되지 않았어요.", null, empId, s.empName()));
            } else if ("INVALID".equals(info.idStatus())) {
                out.add(new Check("ERROR", "ID_INVALID", who + "소득자 주민등록번호 형식이 올바르지 않아요.", null, empId, s.empName()));
            }
            // 근무기간: 귀속월이 입사~퇴사 달 밖이면 확인.
            if (info != null) {
                for (Src x : snap.stream().filter(v -> v.empId() == empId).toList()) {
                    YearMonth earned = ym(x.payMonth());
                    boolean before = info.hireDate() == null || earned.isBefore(YearMonth.from(info.hireDate()));
                    boolean after = info.retireDate() != null && earned.isAfter(YearMonth.from(info.retireDate()));
                    if (before || after) {
                        out.add(new Check("REVIEW", "WORK_PERIOD", who + "귀속월 " + x.payMonth() + "이(가) 근무기간("
                                + info.hireDate() + "~" + (info.retireDate() == null ? "" : info.retireDate())
                                + ") 밖이에요.", x.runId(), empId, s.empName()));
                    }
                }
            }
        }
        // 중복 지급 건: 같은 사원·귀속월·차수 종류가 서로 다른 차수에 있으면 확인 사유가 있어야 한다.
        Map<String, List<Cand>> dup = new LinkedHashMap<>();
        for (Cand c : mine) {
            dup.computeIfAbsent(c.row().empId() + "|" + c.row().payMonth() + "|" + c.row().runKind(),
                    k -> new ArrayList<>()).add(c);
        }
        for (List<Cand> l : dup.values()) {
            if (l.size() > 1) {
                for (Cand c : l.subList(1, l.size())) {
                    Row r = c.row();
                    boolean acked = acks.stream().anyMatch(a -> "DUPLICATE".equals(a.diffKind())
                            && a.runId() == r.runId() && a.empId() == r.empId());
                    if (!acked) {
                        out.add(new Check("REVIEW", "DUPLICATE", who(r) + "같은 귀속월(" + r.payMonth()
                                + ")에 같은 종류의 다른 차수 지급 건이 있어요. 중복이 아니면 확인 사유를 남겨 주세요.", r.runId(),
                                r.empId(), r.empName()));
                    }
                }
            }
        }
        if (sourceChanged) {
            out.add(new Check("ERROR", "SOURCE_CHANGED", "명세서를 만든 뒤 원본(확정 급여)이 바뀌었어요(" + note(liveDiffs)
                    + "). 다시 집계해 주세요.", null, null));
        }
        for (Gap g : gaps) {
            if (g.unresolved()) {
                out.add(new Check("ERROR", "WHT_GAP", "(" + g.empNo() + ") " + g.reason()
                        + " — 차이 " + String.format("%,d", g.amount()) + "원. 원인을 고치거나 확인 사유를 남겨 주세요.",
                        g.runId(), g.empId(), g.empName()));
            }
        }
        if (snap.isEmpty()) {
            out.add(new Check("WARN", "EMPTY", "대상 기간에 이 제출자의 지급 건이 없어요.", null, null));
        }
        if (deadline == null) {
            out.add(new Check("WARN", "NO_DEADLINE", "제출 기한 기준값(legal_rate)이 없어 기한을 보여 줄 수 없어요.", null, null));
        }
        return out;
    }

    /**
     * 원천세 신고서(최신 버전) 지급 건과 비교. 의제(소득세법 제135조 제1항)로 생긴 기간 차이는 안내로, 그 밖의 차이는
     * 확인 사유가 있을 때까지 막는다. 원천세는 실제 지급일(징수일) 기준이라 의제를 복사하지 않는다.
     */
    private List<Gap> gaps(String enterCd, Header h, List<Src> snap, List<Linked> linked, List<Ack> acks,
            List<PayerMap> maps) {
        String a = h.periodFrom();
        String b = h.periodTo();
        for (Src s : snap) {
            LocalDate d = s.paidDate() != null ? s.paidDate() : s.payDate();
            if (d != null) {
                String m = YearMonth.from(d).format(YM);
                a = m.compareTo(a) < 0 ? m : a;
                b = m.compareTo(b) > 0 ? m : b;
            }
        }
        List<WhtSrc> whts = store.whtSources(enterCd, a, b);
        Map<String, WhtSrc> byKey = new LinkedHashMap<>();
        whts.forEach(w -> byKey.putIfAbsent(key(w.runId(), w.empId()), w));
        List<Gap> out = new ArrayList<>();
        Set<String> snapKeys = new HashSet<>();
        for (Src s : snap) {
            String k = key(s.runId(), s.empId());
            snapKeys.add(k);
            WhtSrc w = byKey.get(k);
            if (w == null) {
                if (s.deemed()) {
                    out.add(gap("DEEMED", s.paidDate() == null
                            ? "12월 지급 의제분 — 아직 지급하지 않아 원천세 집계에 없어요(원천세는 실제 지급일에 신고)."
                            : "12월 지급 의제분 — 원천세는 실제 지급일(" + s.paidDate() + ")이 속한 달 신고서에 들어가요.",
                            s, null, false, acks));
                } else {
                    out.add(gap("WHT_MISSING", "원천세 신고서(최신 버전)에 없는 지급 건이에요.", s, null, true, acks));
                }
                continue;
            }
            LocalDate wd = w.paidDate() != null ? w.paidDate() : w.payDate();
            String wMonth = wd == null ? "" : YearMonth.from(wd).format(YM);
            if (!wMonth.equals(s.stmtMonth())) {
                if (s.deemed()) {
                    out.add(gap("DEEMED", "12월 지급 의제분 — 원천세는 " + w.periodFrom() + " 신고서(실제 지급월)에 있어요.",
                            s, w, false, acks));
                } else {
                    out.add(gap("PERIOD", "원천세 신고서의 지급월(" + wMonth + ")과 명세서 지급월(" + s.stmtMonth() + ")이 달라요.",
                            s, w, true, acks));
                }
            }
            if (w.gross() != s.gross() || w.nontax() != s.nontax() || w.taxable() != s.taxable()) {
                out.add(gap("AMOUNT", "원천세 신고서와 금액이 달라요(지급액 " + String.format("%,d", s.gross() - w.gross())
                        + "원, 비과세 " + String.format("%,d", s.nontax() - w.nontax()) + "원, 과세 대상 "
                        + String.format("%,d", s.taxable() - w.taxable()) + "원).", s, w, true, acks));
            } else if (!CLOSED.equals(w.status()) && wMonth.equals(s.stmtMonth())) {
                out.add(gap("WHT_DRAFT", "원천세 신고서(" + w.periodFrom() + ")가 아직 마감 전이에요.", s, w, false, acks));
            }
        }
        // 원천세에만 있는 건: 이 기간에 지급했고 그 사업장·지급일의 제출자가 이 제출자인 것.
        Map<String, Linked> linkedKeys = new HashMap<>();
        linked.forEach(l -> linkedKeys.put(key(l.runId(), l.empId()), l));
        for (WhtSrc w : whts) {
            String k = key(w.runId(), w.empId());
            LocalDate wd = w.paidDate() != null ? w.paidDate() : w.payDate();
            if (snapKeys.contains(k) || wd == null) {
                continue;
            }
            String wMonth = YearMonth.from(wd).format(YM);
            if (wMonth.compareTo(h.periodFrom()) < 0 || wMonth.compareTo(h.periodTo()) > 0
                    || !h.submitterBizNo().equals(submitterOf(maps, w.siteCode(), wd))) {
                continue;
            }
            Linked l = linkedKeys.get(k);
            if (l != null) {
                out.add(new Gap("DEEMED", "전년도 12월 지급 의제로 " + l.stmtMonth() + " 명세서에 넣은 건이라 이 기간에 다시 넣지 않아요.",
                        w.runId(), w.empId(), l.empNo(), l.empName(), l.stmtMonth(), w.periodFrom(), w.reportId(), 0,
                        w.gross(), -w.gross(), false, null));
            } else {
                String ack = ackReason(acks, "WHT_ONLY", w.runId(), w.empId());
                out.add(new Gap("WHT_ONLY", "원천세 신고서에만 있는 지급 건이에요.", w.runId(), w.empId(), null, null,
                        null, w.periodFrom(), w.reportId(), 0, w.gross(), -w.gross(), true, ack));
            }
        }
        return out;
    }

    private static Gap gap(String kind, String reason, Src s, WhtSrc w, boolean blocking, List<Ack> acks) {
        return new Gap(kind, reason, s.runId(), s.empId(), s.empNo(), s.empName(), s.stmtMonth(),
                w == null ? null : w.periodFrom(), w == null ? null : w.reportId(), s.gross(),
                w == null ? 0 : w.gross(), s.gross() - (w == null ? 0 : w.gross()), blocking,
                blocking ? ackReason(acks, kind, s.runId(), s.empId()) : null);
    }

    private static String ackReason(List<Ack> acks, String kind, long runId, long empId) {
        return acks.stream().filter(a -> a.diffKind().equals(kind) && a.runId() == runId && a.empId() == empId)
                .map(Ack::reason).findFirst().orElse(null);
    }

    private static String submitterOf(List<PayerMap> maps, String site, LocalDate d) {
        List<PayerMap> hit = maps.stream().filter(m -> m.siteCode().equals(site) && !d.isBefore(m.effectiveFrom())
                && (m.effectiveTo() == null || !d.isAfter(m.effectiveTo()))).toList();
        return hit.size() == 1 ? hit.get(0).submitterBizNo() : null;
    }

    /** 제출자 사업자등록번호 → 이름(가장 최근 매핑의 이름). */
    private static Map<String, String> submitters(List<PayerMap> maps) {
        Map<String, String> out = new TreeMap<>();
        maps.stream().sorted(Comparator.comparing(PayerMap::effectiveFrom))
                .forEach(m -> out.put(m.submitterBizNo(), m.submitterName()));
        return out;
    }

    static List<Src> snapshot(List<Cand> cands) {
        return cands.stream().map(c -> {
            Row r = c.row();
            return new Src(r.runId(), r.confirmNo(), r.empId(), r.empNo(), r.empName(), r.siteCode(), r.mapId(),
                    r.payMonth(), r.payDate(), r.paidDate(), c.stmtMonth(), c.deemed(), r.gross(), r.nontax(),
                    r.taxable(), r.incomeTax(), r.localTax());
        }).toList();
    }

    /** 비교용(이름 제외). */
    private record Cmp(long runId, int confirmNo, long empId, String siteCode, Long mapId, String payMonth,
            LocalDate payDate, LocalDate paidDate, String stmtMonth, boolean deemed, long gross, long nontax,
            long taxable, Long incomeTax, Long localTax) {
        static Cmp of(Src s) {
            return new Cmp(s.runId(), s.confirmNo(), s.empId(), s.siteCode(), s.mapId(), s.payMonth(), s.payDate(),
                    s.paidDate(), s.stmtMonth(), s.deemed(), s.gross(), s.nontax(), s.taxable(), s.incomeTax(),
                    s.localTax());
        }
    }

    static boolean changed(List<Src> before, List<Src> after) {
        return !new HashSet<>(before.stream().map(Cmp::of).toList())
                .equals(new HashSet<>(after.stream().map(Cmp::of).toList()));
    }

    /** 소득자별로 지급 건 묶음을 비교한다. 지급 건이 하나라도 다르면 CHANGED. */
    static List<EarnerDiff> earnerDiff(List<Src> before, List<Src> after) {
        Map<Long, List<Src>> b = byEmp(before);
        Map<Long, List<Src>> a = byEmp(after);
        Set<Long> ids = new TreeSet<>(b.keySet());
        ids.addAll(a.keySet());
        List<EarnerDiff> out = new ArrayList<>();
        for (Long id : ids) {
            List<Src> x = b.getOrDefault(id, List.of());
            List<Src> y = a.getOrDefault(id, List.of());
            if (!changed(x, y)) {
                continue;
            }
            Src any = y.isEmpty() ? x.get(0) : y.get(0);
            String kind = x.isEmpty() ? "ADDED" : y.isEmpty() ? "REMOVED" : "CHANGED";
            long bg = x.stream().mapToLong(Src::gross).sum();
            long ag = y.stream().mapToLong(Src::gross).sum();
            out.add(new EarnerDiff(kind, id, any.empNo(), any.empName(), bg, ag, ag - bg,
                    y.stream().mapToLong(Src::nontax).sum() - x.stream().mapToLong(Src::nontax).sum(),
                    y.stream().mapToLong(Src::taxable).sum() - x.stream().mapToLong(Src::taxable).sum()));
        }
        return out;
    }

    private static Map<Long, List<Src>> byEmp(List<Src> rows) {
        Map<Long, List<Src>> out = new LinkedHashMap<>();
        rows.forEach(s -> out.computeIfAbsent(s.empId(), k -> new ArrayList<>()).add(s));
        return out;
    }

    /** 차이 요약(이름·식별정보 없이 인원·금액만). */
    static String note(List<EarnerDiff> diffs) {
        long added = diffs.stream().filter(d -> "ADDED".equals(d.kind())).count();
        long removed = diffs.stream().filter(d -> "REMOVED".equals(d.kind())).count();
        long changed = diffs.stream().filter(d -> "CHANGED".equals(d.kind())).count();
        long gross = diffs.stream().mapToLong(EarnerDiff::grossDiff).sum();
        return "소득자 추가 " + added + "명·제외 " + removed + "명·변경 " + changed + "명, 지급액 "
                + (gross > 0 ? "+" : "") + String.format("%,d", gross) + "원";
    }

    private static List<Earner> earners(List<Src> snap, Map<Long, EmpInfo> infos) {
        List<Earner> out = new ArrayList<>();
        for (Map.Entry<Long, List<Src>> e : byEmp(snap).entrySet()) {
            List<Src> l = e.getValue();
            EmpInfo info = infos.get(e.getKey());
            out.add(new Earner(e.getKey(), l.get(0).empNo(), l.get(0).empName(),
                    info == null ? "MISSING" : info.idStatus(), l.size(), (int) l.stream().filter(Src::deemed).count(),
                    l.stream().mapToLong(Src::gross).sum(), l.stream().mapToLong(Src::nontax).sum(),
                    l.stream().mapToLong(Src::taxable).sum()));
        }
        out.sort(Comparator.comparing(x -> String.valueOf(x.empNo())));
        return out;
    }

    static Sum sum(List<Src> rows) {
        long gross = 0;
        long nontax = 0;
        long taxable = 0;
        for (Src s : rows) {
            gross = Math.addExact(gross, s.gross());
            nontax = Math.addExact(nontax, s.nontax());
            taxable = Math.addExact(taxable, s.taxable());
        }
        return new Sum(rows.size(), (int) rows.stream().map(Src::empId).distinct().count(),
                (int) rows.stream().filter(Src::deemed).count(), gross, nontax, taxable);
    }

    /** 지급월이 속하는 제출 단위(legal_rate). 기준값이 없으면 작성할 수 없다. */
    private YearMonth[] period(YearMonth m) {
        return rules.statementPeriod(m).orElseThrow(() -> PayrollInputException.badRequest(
                "간이지급명세서 제출 단위 기준값(legal_rate)이 없어 대상 기간을 정할 수 없어요."));
    }

    private static boolean blocking(Check c) {
        return !"WARN".equals(c.level());
    }

    private static String who(Row r) {
        return "(" + r.empNo() + ") " + r.runName() + ": ";
    }

    private static String key(long runId, long empId) {
        return runId + ":" + empId;
    }

    private Header find(String enterCd, long stmtId) {
        Header h = store.header(enterCd, stmtId);
        if (h == null) {
            throw PayrollInputException.notFound("간이지급명세서를 찾을 수 없어요.");
        }
        return h;
    }

    private Header editable(String enterCd, long stmtId) {
        Header h = find(enterCd, stmtId);
        if (CLOSED.equals(h.status())) {
            throw PayrollInputException.conflict("마감한 명세서는 바꿀 수 없어요. 재생성(새 버전)으로 고쳐 주세요.");
        }
        return h;
    }

    private void touch(String enterCd, Header h, long lockNo, String note, AuthUser user) {
        if (store.touchDraft(enterCd, h.stmtId(), lockNo, note, user.loginId()) == 0) {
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

    private static String bizNo(String v) {
        String s = v == null ? "" : v.replace("-", "").strip();
        if (!BIZ_NO.matcher(s).matches()) {
            throw PayrollInputException.badRequest("제출자 사업자등록번호는 숫자 10자리예요.");
        }
        return s;
    }

    private static YearMonth ym(String yyyymm) {
        return YearMonth.parse(yyyymm, YM);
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
