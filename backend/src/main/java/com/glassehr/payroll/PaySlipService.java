package com.glassehr.payroll;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.auth.AuthUser;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentService;
import com.glassehr.message.MessageRepository;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PaySlipStore.Publish;
import com.glassehr.payroll.PaySlipStore.View;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 임금명세서 공개(교부)·직원 열람(#421, docs/payroll-design.md 8.1·8.4).
 * <ul>
 *   <li>근거: 근로기준법 제48조 제2항(임금 지급 시 임금명세서 교부), 기재사항은 같은 법 시행령 제27조의2. 두 조문의
 *       원문을 이 작업에서 확인하지 못해(law.go.kr 본문 열람 실패) 설계 8.2 후보 목록으로 점검한다(PR 에 적음).</li>
 *   <li>내용은 급여대장 확정본(pay_ledger_*) 그대로. 공개는 차수 단위, 공개 시각 지정(예약) 가능, 공개 취소 가능.</li>
 *   <li>직원에게 보이는 조건: 공개(취소 안 함)·공개 시각 지남·차수가 확정/지급·공개한 확정본이 마지막 확정본·본인 포함.
 *       그 밖은 모두 404(본인 것이 아님과 구별하지 않는다).</li>
 *   <li>공개 알림은 사내 메시지로, 금액을 넣지 않는다. 금액은 로그·오류 문구에 남기지 않는다.</li>
 * </ul>
 * 법인은 세션 값만. 다른 법인 차수는 404.
 */
@Service
@Transactional(readOnly = true)
public class PaySlipService {

    /** msg_message.msg_kind(V154). ref_id = run_id. */
    public static final String MSG_KIND = "PAYSLIP_PUBLISH";
    /** 직원 목록에 보여 줄 최대 개수(화면 운영 값, 법정 수치 아님). */
    static final int MY_LIMIT = 24;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Set<String> PUBLISHABLE = Set.of("CONFIRMED", "PAID");
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final PayRunStore runs;
    private final PayLedgerStore ledger;
    private final PaySlipStore store;
    private final DocumentService documents;
    private final MessageRepository messages;
    private final ApproverResolver.Directory directory;
    private final Clock clock;

    @Autowired
    public PaySlipService(PayRunStore runs, PayLedgerStore ledger, PaySlipStore store, DocumentService documents,
            MessageRepository messages, ApproverResolver.Directory directory) {
        this(runs, ledger, store, documents, messages, directory, Clock.system(SEOUL));
    }

    PaySlipService(PayRunStore runs, PayLedgerStore ledger, PaySlipStore store, DocumentService documents,
            MessageRepository messages, ApproverResolver.Directory directory, Clock clock) {
        this.runs = runs;
        this.ledger = ledger;
        this.store = store;
        this.documents = documents;
        this.messages = messages;
        this.directory = directory;
        this.clock = clock.withZone(SEOUL);
    }

    /** 공개 전 점검 한 줄. count = 해당 사원 수. */
    public record Check(String code, String message, int count) {
    }

    public record PublishView(int confirmNo, LocalDateTime publishAt, String publishedBy, LocalDateTime publishedAt,
            String canceledBy, LocalDateTime canceledAt, boolean active, boolean current, boolean visible) {
    }

    /** 열람 현황 한 줄(금액 없음). */
    public record ViewRow(long empId, String empNo, String empName, String deptName, LocalDateTime firstViewedAt,
            LocalDateTime lastViewedAt, int viewCount) {
    }

    /** 담당자 화면: 공개 상태·점검·열람 현황. */
    public record Status(long runId, String stage, boolean publishable, Integer confirmNo, PublishView publish,
            List<Check> checks, int empCount, int viewedCount, List<ViewRow> views) {
    }

    public record PublishRequest(LocalDateTime publishAt, Boolean acknowledged) {
    }

    /** 직원 목록 한 줄(금액 없음). payMonth 는 YYYY-MM. */
    public record MyItem(long runId, String payMonth, String runKind, String runName, LocalDate payDate) {
    }

    public record SlipLine(String name, long amount, Long quantity, String basis) {
    }

    /** 직원 명세서 한 건. 시간은 분. 근태 확정본이 없으면 일수·시간은 null. */
    public record Slip(long runId, String payMonth, String runKind, String runName, LocalDate payDate, String empNo,
            String empName, String deptName, Integer workDays, Long workMinutes, Long overtimeMin, Long nightMin,
            Long holidayMin, List<SlipLine> pays, List<SlipLine> deducts, long gross, long deductionTotal, long net) {
    }

    public record Pdf(String fileName, byte[] bytes) {
    }

    // ---------------------------------------------------------------- 담당자

    public Status status(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        Run run = run(enterCd, runId);
        Optional<Head> head = ledger.latest(enterCd, runId);
        List<Emp> emps = head.map(h -> ledger.emps(enterCd, runId, h.confirmNo())).orElse(List.of());
        List<Check> checks = head.map(h -> checks(emps, ledger.lines(enterCd, runId, h.confirmNo())))
                .orElse(List.of());
        PublishView pv = store.find(enterCd, runId).map(p -> publishView(p, run, head.orElse(null))).orElse(null);
        Map<Long, View> views = store.views(enterCd, runId).stream()
                .collect(Collectors.toMap(View::empId, Function.identity()));
        List<ViewRow> rows = emps.stream().map(e -> {
            View v = views.get(e.empId());
            return new ViewRow(e.empId(), e.empNo(), e.empName(), e.deptName(), v == null ? null : v.firstViewedAt(),
                    v == null ? null : v.lastViewedAt(), v == null ? 0 : v.viewCount());
        }).toList();
        int viewed = (int) rows.stream().filter(r -> r.firstViewedAt() != null).count();
        boolean publishable = PUBLISHABLE.contains(run.stage()) && head.isPresent();
        return new Status(runId, run.stage(), publishable, head.map(Head::confirmNo).orElse(null), pv, checks,
                emps.size(), viewed, rows);
    }

    /**
     * 공개. 확정·지급 차수의 마지막 확정본을 공개한다. 공개 시각이 없거나 지났으면 지금. 기재사항 점검에 걸린 것이 있으면
     * acknowledged=true 일 때만 공개한다(409 로 먼저 알린다). 공개하면 대상 사원마다 사내 메시지(금액 없음).
     */
    @Transactional
    public Status publish(AuthUser user, long runId, PublishRequest req) {
        String enterCd = user.enterCd();
        Run run = runs.lock(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        if (!PUBLISHABLE.contains(run.stage())) {
            throw PayrollInputException.conflict("확정한 차수만 명세서를 공개할 수 있어요");
        }
        Head head = ledger.latest(enterCd, runId)
                .orElseThrow(() -> PayrollInputException.conflict("급여대장 확정본이 없어 명세서를 공개할 수 없어요"));
        Optional<Publish> cur = store.find(enterCd, runId);
        if (cur.isPresent() && cur.get().active() && cur.get().confirmNo() == head.confirmNo()) {
            throw PayrollInputException.conflict("이미 공개한 차수예요. 공개 시각을 바꾸려면 공개를 취소하고 다시 공개해 주세요");
        }
        List<Emp> emps = ledger.emps(enterCd, runId, head.confirmNo());
        if (emps.isEmpty()) {
            throw PayrollInputException.conflict("확정본에 사원이 없어 공개할 명세서가 없어요");
        }
        List<Check> checks = checks(emps, ledger.lines(enterCd, runId, head.confirmNo()));
        boolean ack = req != null && Boolean.TRUE.equals(req.acknowledged());
        if (!checks.isEmpty() && !ack) {
            throw PayrollInputException.conflict("임금명세서 기재사항 중 빠진 것이 있어요: "
                    + checks.stream().map(c -> c.message() + " " + c.count() + "명").collect(Collectors.joining(", "))
                    + ". 확인했으면 다시 공개해 주세요");
        }
        LocalDateTime now = now();
        LocalDateTime at = req == null || req.publishAt() == null || req.publishAt().isBefore(now) ? now
                : req.publishAt().truncatedTo(ChronoUnit.MINUTES);
        store.publish(enterCd, runId, head.confirmNo(), at, user.loginId(), now);
        notify(user, run, emps, at, now);
        return status(user, runId);
    }

    @Transactional
    public Status cancel(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        runs.lock(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        if (store.cancel(enterCd, runId, user.loginId(), now()) == 0) {
            throw PayrollInputException.conflict("공개 중인 명세서가 없어요");
        }
        return status(user, runId);
    }

    // ---------------------------------------------------------------- 직원 본인

    /** 본인에게 지금 보이는 명세서 목록(귀속월 최신순, 금액 없음). 사원이 아닌 계정은 빈 목록. */
    public List<MyItem> mine(AuthUser user) {
        if (user.empId() == null) {
            return List.of();
        }
        return store.visible(user.enterCd(), user.empId(), now(), MY_LIMIT).stream()
                .map(v -> new MyItem(v.runId(), v.payMonth().toString(), v.runKind(), v.runName(), v.payDate()))
                .toList();
    }

    /** 본인 명세서 한 건. 보이지 않으면(본인 것 아님·공개 전·취소·다른 법인) 404. 열람을 기록한다. */
    @Transactional
    public Slip mySlip(AuthUser user, long runId) {
        Slip s = slip(user, runId);
        store.recordView(user.enterCd(), runId, user.empId(), now());
        return s;
    }

    /** 본인 명세서 PDF(문서 양식 엔진, 보관하지 않음 — 같은 확정본이면 같은 내용). 열람을 기록한다. */
    @Transactional
    public Pdf myPdf(AuthUser user, long runId) {
        Slip s = slip(user, runId);
        String enterCd = user.enterCd();
        Emp e = ledger.emps(enterCd, runId, confirmNoOf(enterCd, user.empId(), runId)).stream()
                .filter(x -> x.empId() == user.empId()).findFirst().orElseThrow(PaySlipService::notFound);
        byte[] bytes = documents.renderUnstored(enterCd, DocKind.PAYSLIP, List.of(docData(s, e,
                store.enterName(enterCd), now().toLocalDate())), DocKind.PAYSLIP.label(), user.loginId());
        store.recordView(enterCd, runId, user.empId(), now());
        return new Pdf("payslip-" + s.payMonth() + "-" + runId + ".pdf", bytes);
    }

    // ---------------------------------------------------------------- 내부

    private Slip slip(AuthUser user, long runId) {
        if (user.empId() == null) {
            throw notFound();
        }
        String enterCd = user.enterCd();
        int confirmNo = confirmNoOf(enterCd, user.empId(), runId);
        Head h = ledger.latest(enterCd, runId).orElseThrow(PaySlipService::notFound);
        Emp e = ledger.emps(enterCd, runId, confirmNo).stream().filter(x -> x.empId() == user.empId()).findFirst()
                .orElseThrow(PaySlipService::notFound);
        List<SlipLine> pays = new ArrayList<>();
        List<SlipLine> deducts = new ArrayList<>();
        for (Line l : ledger.lines(enterCd, runId, confirmNo)) {
            if (l.empId() != e.empId()) {
                continue;
            }
            // 회사 부담(EMPLOYER)은 근로자 임금이 아니라 명세서에 넣지 않는다.
            if ("PAY".equals(l.kind())) {
                pays.add(new SlipLine(l.itemName(), l.amount(), l.quantity(), l.basis()));
            } else if ("DEDUCT".equals(l.kind())) {
                deducts.add(new SlipLine(l.itemName(), l.amount(), l.quantity(), null));
            }
        }
        return new Slip(runId, YearMonth.parse(h.payMonth(), PayRunStore.YYYYMM).toString(), h.runKind(),
                h.runName(), h.payDate(), e.empNo(), e.empName(), e.deptName(), e.workDays(), e.workMinutes(),
                e.overtimeMin(), e.nightMin(), e.holidayMin(), pays, deducts, e.gross(), e.deductionTotal(), e.net());
    }

    /** 본인에게 지금 보이는 차수면 공개한 확정본 번호, 아니면 404. */
    private int confirmNoOf(String enterCd, long empId, long runId) {
        return store.visible(enterCd, empId, now(), Integer.MAX_VALUE / 2).stream().filter(v -> v.runId() == runId)
                .findFirst().map(PaySlipStore.Visible::confirmNo).orElseThrow(PaySlipService::notFound);
    }

    /**
     * 기재사항 점검(설계 8.2 후보: 근로자 특정 정보, 지급일, 임금 총액, 항목별 금액, 항목별 계산방법, 근로일수·근로시간·
     * 연장·야간·휴일 시간, 공제 항목별 금액, 실지급액). 확정본 구조상 늘 있는 것(지급일·총액·실지급액·항목별 금액)은 빼고
     * 비어 있을 수 있는 것만 사원 수로 알린다.
     */
    static List<Check> checks(List<Emp> emps, List<Line> lines) {
        Map<Long, List<Line>> byEmp = new HashMap<>();
        for (Line l : lines) {
            byEmp.computeIfAbsent(l.empId(), k -> new ArrayList<>()).add(l);
        }
        int noId = 0;
        int noPay = 0;
        int noBasis = 0;
        int noWork = 0;
        for (Emp e : emps) {
            List<Line> ls = byEmp.getOrDefault(e.empId(), List.of());
            if (blank(e.empName()) || blank(e.empNo())) {
                noId++;
            }
            List<Line> pays = ls.stream().filter(l -> "PAY".equals(l.kind())).toList();
            if (pays.isEmpty()) {
                noPay++;
            }
            if (pays.stream().anyMatch(l -> l.amount() != 0 && blank(l.basis()))) {
                noBasis++;
            }
            if (e.workDays() == null || e.workMinutes() == null) {
                noWork++;
            }
        }
        List<Check> out = new ArrayList<>();
        add(out, "EMP_ID_MISSING", "성명 또는 사원번호가 없는 사원", noId);
        add(out, "PAY_ITEMS_MISSING", "지급 항목이 하나도 없는 사원", noPay);
        add(out, "BASIS_MISSING", "계산방법이 비어 있는 지급 항목이 있는 사원", noBasis);
        add(out, "WORK_TIME_MISSING", "근로일수·근로시간(연장·야간·휴일 시간)이 없는 사원(근태 확정본 없음)", noWork);
        return out;
    }

    private static void add(List<Check> out, String code, String message, int count) {
        if (count > 0) {
            out.add(new Check(code, message, count));
        }
    }

    static Map<String, Object> docData(Slip s, Emp e, String enterName, LocalDate today) {
        Map<String, Object> d = new HashMap<>();
        d.put("enter.name", enterName);
        d.put("document.issueDate", today);
        d.put("employee.name", s.empName());
        d.put("employee.empNo", s.empNo());
        d.put("employee.birthDate", e.birthDate());
        d.put("employee.deptName", s.deptName());
        d.put("slip.title", s.runName());
        d.put("slip.payMonth", s.payMonth());
        d.put("slip.payDate", s.payDate());
        d.put("slip.gross", won(s.gross()));
        d.put("slip.deductionTotal", won(s.deductionTotal()));
        d.put("slip.net", won(s.net()));
        d.put("slip.workDays", s.workDays() == null ? null : s.workDays() + "일");
        d.put("slip.workHours", hours(s.workMinutes()));
        d.put("slip.overtimeHours", hours(s.overtimeMin()));
        d.put("slip.nightHours", hours(s.nightMin()));
        d.put("slip.holidayHours", hours(s.holidayMin()));
        d.put("slip.pays", s.pays().stream().<Map<String, Object>>map(l -> row("name", l.name(), "amount",
                won(l.amount()), "basis", l.basis())).toList());
        d.put("slip.deducts", s.deducts().stream().<Map<String, Object>>map(l -> row("name", l.name(), "amount",
                won(l.amount()))).toList());
        return d;
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static String won(long amount) {
        return String.format("%,d원", amount);
    }

    static String hours(Long minutes) {
        if (minutes == null) {
            return null;
        }
        long m = minutes % 60;
        return (minutes / 60) + "시간" + (m == 0 ? "" : " " + m + "분");
    }

    private void notify(AuthUser user, Run run, List<Emp> emps, LocalDateTime at, LocalDateTime now) {
        String enterCd = user.enterCd();
        Optional<Long> hr = directory.activeWithRole(enterCd, AuthUser.ROLE_HR).stream().sorted().findFirst();
        String when = at.isAfter(now) ? at.format(AT) + "부터 " : "";
        String body = run.payMonth().getYear() + "년 " + run.payMonth().getMonthValue() + "월 " + run.runName()
                + " 임금명세서가 공개됐어요. " + when + "급여명세서 화면에서 확인해 주세요.";
        for (Emp e : emps) {
            Long sender = user.empId() != null && user.empId() != e.empId() ? user.empId()
                    : hr.filter(id -> id != e.empId()).orElse(null);
            if (sender == null) {
                continue;
            }
            long thread = messages.findOrCreateDirectThread(enterCd, e.empId(), sender);
            messages.insertSystemMessage(enterCd, thread, sender, body, now, MSG_KIND, run.runId());
        }
    }

    private PublishView publishView(Publish p, Run run, Head head) {
        boolean current = head != null && head.confirmNo() == p.confirmNo();
        boolean visible = p.active() && current && PUBLISHABLE.contains(run.stage()) && !p.publishAt().isAfter(now());
        return new PublishView(p.confirmNo(), p.publishAt(), p.publishedBy(), p.publishedAt(), p.canceledBy(),
                p.canceledAt(), p.active(), current, visible);
    }

    private Run run(String enterCd, long runId) {
        return runs.find(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
    }

    private static PayrollInputException notFound() {
        return PayrollInputException.notFound("급여명세서를 찾을 수 없어요");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
