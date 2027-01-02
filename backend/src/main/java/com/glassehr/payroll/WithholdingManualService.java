package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.WithholdingManualStore.Entry;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 일용·사업·기타소득 수기 지급 원장(#561, docs/withholding-design.md 1장 '향후 수기 원장'·5장 9번).
 * 작성(DRAFT) → 승인(APPROVED) → 취소(CANCELED). 승인본 정정은 이전 개정을 잇는 새 개정으로 만들고, 새 개정을 승인할 때
 * 이전 승인본을 닫는다(SUPERSEDED). 같은 증빙을 쓰는 살아 있는 다른 건은 막는다. 급여 계산·대장·누계·사원 원본은 바꾸지 않는다.
 * 지급액·비과세액은 지급 근거(증빙)에 적힌 원 단위 정수를 기록하고, 소득세·지방소득세는 {@link WithholdingManualTax}가
 * legal_rate 로 지급일 기준 계산한다(화면이 보낸 세액은 받지 않는다).
 */
@Service
public class WithholdingManualService {

    static final Set<String> KINDS = Set.of("DAILY", "BUSINESS", "OTHER");
    static final int MAX_MONTHS = 24;
    static final int MAX_WORK_DAYS = 366;
    private static final Pattern SITE = Pattern.compile("^S[0-9]{2}$");
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

    private final WithholdingManualStore store;
    private final PrivacyAccessLogger privacy;
    private final WithholdingManualTax tax;

    public WithholdingManualService(WithholdingManualStore store, PrivacyAccessLogger privacy,
            WithholdingManualTax tax) {
        this.store = store;
        this.privacy = privacy;
        this.tax = tax;
    }

    /**
     * 저장 요청. lockNo 는 작성 중 개정을 고칠 때 화면이 읽은 값. reason 은 정정 사유(정정 때 필수).
     * workDays 는 일용(근로일수), actualExpense·expenseDeemed 는 기타소득(실제 필요경비·시행령 제87조 의제 대상)만 쓴다.
     */
    public record Save(String siteCode, Long empId, String incomeKind, String incomeDetail, String payMonth,
            LocalDate payDate, LocalDate withholdDate, Long gross, Long nontax, Integer workDays, Long actualExpense,
            Boolean expenseDeemed, String evidenceRef, String reason, Long lockNo) {
    }

    public record LockReq(Long lockNo) {
    }

    public record CancelReq(Long lockNo, String reason) {
    }

    /** 한 건과 개정 이력. */
    public record Detail(Entry entry, List<Entry> history) {
    }

    @Transactional(readOnly = true)
    public List<Entry> list(AuthUser user, String from, String to, String path) {
        YearMonth f = month(from, "시작 월");
        YearMonth t = month(to, "끝 월");
        if (t.isBefore(f)) {
            throw PayrollInputException.badRequest("끝 월이 시작 월보다 앞이에요.");
        }
        if (f.plusMonths(MAX_MONTHS - 1L).isBefore(t)) {
            throw PayrollInputException.badRequest("한 번에 " + MAX_MONTHS + "개월까지 조회할 수 있어요.");
        }
        List<Entry> rows = store.latest(user.enterCd(), f.atDay(1), t.atEndOfMonth());
        log(user, rows, path);
        return rows;
    }

    @Transactional(readOnly = true)
    public Detail detail(AuthUser user, long entryId, String path) {
        return detailOf(user, find(user.enterCd(), entryId), path);
    }

    @Transactional
    public Detail create(AuthUser user, Save req, String path) {
        String enterCd = user.enterCd();
        store.lockTenant(enterCd);
        Entry e = validate(enterCd, req, 0, 0, 1, null, null);
        checkDuplicate(enterCd, e.evidenceKey(), null);
        long id = store.insert(enterCd, withNo(e, store.nextEntryNo(enterCd)), user.loginId());
        return detailOf(user, find(enterCd, id), path);
    }

    /** 작성 중(DRAFT) 개정 고치기. */
    @Transactional
    public Detail update(AuthUser user, long entryId, Save req, String path) {
        String enterCd = user.enterCd();
        store.lockTenant(enterCd);
        Entry old = find(enterCd, entryId);
        if (!"DRAFT".equals(old.status())) {
            throw PayrollInputException.conflict("작성 중인 건만 고칠 수 있어요. 승인한 건은 정정으로 새 개정을 만들어 주세요.");
        }
        Entry e = validate(enterCd, req, old.entryId(), old.entryNo(), old.revNo(), old.parentId(), old.reason());
        checkDuplicate(enterCd, e.evidenceKey(), old.entryNo());
        if (store.updateDraft(enterCd, e, lockNo(req == null ? null : req.lockNo()), user.loginId()) == 0) {
            throw stale();
        }
        return detailOf(user, find(enterCd, entryId), path);
    }

    /** 승인본 정정: 이전 승인본을 부모로 하는 새 개정(DRAFT). 승인 전까지 이전 승인본이 유효하다. */
    @Transactional
    public Detail correct(AuthUser user, long entryId, Save req, String path) {
        String enterCd = user.enterCd();
        store.lockTenant(enterCd);
        Entry parent = find(enterCd, entryId);
        if (!"APPROVED".equals(parent.status())) {
            throw PayrollInputException.conflict("유효한 승인본만 정정할 수 있어요.");
        }
        List<Entry> hist = store.history(enterCd, parent.entryNo());
        if (hist.stream().anyMatch(h -> "DRAFT".equals(h.status()))) {
            throw PayrollInputException.conflict("작성 중인 정정본이 이미 있어요. 그 정정본을 고치거나 취소해 주세요.");
        }
        String reason = text(req == null ? null : req.reason(), "정정 사유", 500);
        int rev = hist.stream().mapToInt(Entry::revNo).max().orElse(parent.revNo()) + 1;
        Entry e = validate(enterCd, req, 0, parent.entryNo(), rev, parent.entryId(), reason);
        checkDuplicate(enterCd, e.evidenceKey(), parent.entryNo());
        long id = store.insert(enterCd, e, user.loginId());
        return detailOf(user, find(enterCd, id), path);
    }

    @Transactional
    public Detail approve(AuthUser user, long entryId, LockReq req, String path) {
        String enterCd = user.enterCd();
        store.lockTenant(enterCd);
        Entry e = find(enterCd, entryId);
        if (!"DRAFT".equals(e.status())) {
            throw PayrollInputException.conflict("작성 중인 건만 승인할 수 있어요.");
        }
        checkDuplicate(enterCd, e.evidenceKey(), e.entryNo());
        if (e.parentId() != null) {
            Entry parent = find(enterCd, e.parentId());
            if (!"APPROVED".equals(parent.status())) {
                throw PayrollInputException.conflict("정정 대상 승인본이 더 이상 유효하지 않아요. 이 정정본을 취소해 주세요.");
            }
        }
        if (store.approve(enterCd, entryId, lockNo(req == null ? null : req.lockNo()), user.loginId()) == 0) {
            throw stale();
        }
        if (e.parentId() != null) {
            store.supersede(enterCd, e.parentId(), user.loginId());
        }
        return detailOf(user, find(enterCd, entryId), path);
    }

    /** 작성 중 개정이나 유효한 승인본 취소(사유 필수). 승인본에 작성 중 정정본이 있으면 먼저 정정본을 취소해야 한다. */
    @Transactional
    public Detail cancel(AuthUser user, long entryId, CancelReq req, String path) {
        String enterCd = user.enterCd();
        store.lockTenant(enterCd);
        Entry e = find(enterCd, entryId);
        if (!"DRAFT".equals(e.status()) && !"APPROVED".equals(e.status())) {
            throw PayrollInputException.conflict("작성 중이거나 유효한 승인본만 취소할 수 있어요.");
        }
        String reason = text(req == null ? null : req.reason(), "취소 사유", 500);
        if ("APPROVED".equals(e.status()) && store.history(enterCd, e.entryNo()).stream()
                .anyMatch(h -> "DRAFT".equals(h.status()))) {
            throw PayrollInputException.conflict("작성 중인 정정본이 있어요. 정정본을 먼저 취소해 주세요.");
        }
        if (store.cancel(enterCd, entryId, lockNo(req == null ? null : req.lockNo()), reason, user.loginId()) == 0) {
            throw stale();
        }
        return detailOf(user, find(enterCd, entryId), path);
    }

    /** 증빙 참조는 공백을 빼고 대문자로 맞춰 비교한다. */
    static String evidenceKey(String ref) {
        return ref.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    // ---- 내부 ----

    private void checkDuplicate(String enterCd, String key, Long ownEntryNo) {
        boolean dup = store.activeByEvidence(enterCd, key).stream()
                .anyMatch(o -> ownEntryNo == null || o.entryNo() != ownEntryNo);
        if (dup) {
            throw PayrollInputException.conflict("같은 증빙으로 등록한 다른 지급 건이 있어요. 증빙 참조를 확인해 주세요.");
        }
    }

    private Detail detailOf(AuthUser user, Entry e, String path) {
        List<Entry> hist = store.history(user.enterCd(), e.entryNo());
        log(user, hist, path);
        return new Detail(e, hist);
    }

    private void log(AuthUser user, List<Entry> rows, String path) {
        privacy.logEach(user, rows.stream().map(Entry::empId).distinct().sorted().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, path);
    }

    private Entry find(String enterCd, long entryId) {
        Entry e = store.find(enterCd, entryId);
        if (e == null) {
            throw PayrollInputException.notFound("지급 건을 찾을 수 없어요.");
        }
        return e;
    }

    private Entry validate(String enterCd, Save r, long entryId, long entryNo, int revNo, Long parentId,
            String reason) {
        if (r == null) {
            throw PayrollInputException.badRequest("내용을 입력해 주세요.");
        }
        String site = text(r.siteCode(), "사업장", 3);
        if (!SITE.matcher(site).matches() || !store.siteExists(enterCd, site)) {
            throw PayrollInputException.badRequest("이 법인에 없는 사업장이에요.");
        }
        if (r.empId() == null || !store.empExists(enterCd, r.empId())) {
            throw PayrollInputException.badRequest("이 법인에 없는 소득자(사원)예요.");
        }
        String kind = r.incomeKind() == null ? "" : r.incomeKind().strip();
        if (!KINDS.contains(kind)) {
            throw PayrollInputException.badRequest("소득 구분은 일용(DAILY)·사업(BUSINESS)·기타(OTHER) 중 하나예요.");
        }
        String detail = optional(r.incomeDetail(), "소득 세부 구분", 100);
        String payMonth = month(r.payMonth(), "귀속월").format(YM);
        if (r.payDate() == null) {
            throw PayrollInputException.badRequest("지급일을 입력해 주세요.");
        }
        if (r.withholdDate() == null) {
            throw PayrollInputException.badRequest("징수일을 입력해 주세요.");
        }
        long gross = amount(r.gross(), "지급액");
        long nontax = amount(r.nontax(), "비과세액");
        if (nontax > gross) {
            throw PayrollInputException.badRequest("비과세액이 지급액보다 커요.");
        }
        long taxable = gross - nontax;
        Integer days = r.workDays();
        if ("DAILY".equals(kind)) {
            if (days == null || days < 1 || days > MAX_WORK_DAYS) {
                throw PayrollInputException.badRequest("일용 근로일수는 1~" + MAX_WORK_DAYS + "일이에요.");
            }
        } else if (days != null) {
            throw PayrollInputException.badRequest("근로일수는 일용 소득에만 적어요.");
        }
        long actual = r.actualExpense() == null ? 0 : amount(r.actualExpense(), "필요경비");
        boolean deemed = Boolean.TRUE.equals(r.expenseDeemed());
        if (!"OTHER".equals(kind) && (actual > 0 || deemed)) {
            throw PayrollInputException.badRequest("필요경비는 기타소득에만 적어요.");
        }
        WithholdingManualTax.Out t = tax.compute(
                new WithholdingManualTax.In(kind, r.payDate(), taxable, days, actual, deemed));
        String evidence = text(r.evidenceRef(), "증빙 참조", 100);
        return new Entry(entryId, entryNo, revNo, parentId, "DRAFT", site, r.empId(), null, null, kind, detail,
                payMonth, r.payDate(), r.withholdDate(), gross, nontax, taxable, t.incomeTax(), t.localTax(), evidence,
                evidenceKey(evidence), reason, 0, null, null, null, null, days, t.necessaryExpense(), deemed);
    }

    private static Entry withNo(Entry e, long entryNo) {
        return new Entry(e.entryId(), entryNo, e.revNo(), e.parentId(), e.status(), e.siteCode(), e.empId(), e.empNo(),
                e.empName(), e.incomeKind(), e.incomeDetail(), e.payMonth(), e.payDate(), e.withholdDate(), e.gross(),
                e.nontax(), e.taxable(), e.incomeTax(), e.localTax(), e.evidenceRef(), e.evidenceKey(), e.reason(),
                e.lockNo(), e.createdBy(), e.approvedBy(), e.canceledBy(), e.cancelReason(), e.workDays(),
                e.necessaryExpense(), e.expenseDeemed());
    }

    private static long lockNo(Long v) {
        if (v == null) {
            throw PayrollInputException.badRequest("화면을 새로 고친 뒤 다시 시도해 주세요.");
        }
        return v;
    }

    private static PayrollInputException stale() {
        return PayrollInputException.conflict("다른 사용자가 먼저 바꿨어요. 새로 고친 뒤 다시 시도해 주세요.");
    }

    private static long amount(Long v, String label) {
        if (v == null) {
            throw PayrollInputException.badRequest(label + "을(를) 입력해 주세요.");
        }
        if (v < 0) {
            throw PayrollInputException.badRequest(label + "은(는) 0원 이상이에요.");
        }
        return v;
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

    private static String optional(String v, String label, int max) {
        if (v == null || v.isBlank()) {
            return null;
        }
        return text(v, label, max);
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
