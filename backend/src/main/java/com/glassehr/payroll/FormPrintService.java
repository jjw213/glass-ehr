package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.document.DocPdfRenderer;
import com.glassehr.document.DocTemplateEngine;
import com.glassehr.payroll.FormPrintStore.PrintLog;
import com.glassehr.payroll.FormPrintStore.Receipt;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 원천세·간이지급명세서 서식 출력과 출력 이력·접수 근거(#557, docs/withholding-design.md 3장 버전과 출력·4장·5장 5번).
 * <ul>
 *   <li>내부 검토본: 이름을 가린 대사표·오류 목록에 '내부 검토용 · 제출 불가'를 찍는다. 작성 중인 본도 출력할 수 있다.</li>
 *   <li>공식 인쇄본: 승인된 판본({@link FormEdition#approved}) + 마감본에서만. 지금은 승인된 판본이 없어 모두 막는다.</li>
 *   <li>출력·재출력마다 버전·용도·판본·작업자·시각·성공 여부를 남긴다(실패도). 같은 입력(내용 해시)이면 작성본을 새로
 *       만들지 않고 재출력으로 적는다. 출력물은 메모리에서 만들어 응답으로만 보내고 서버에 파일로 남기지 않는다.</li>
 *   <li>실제 제출(홈택스 접수번호·접수일)은 사람이 마감본에 입력하는 접수 근거로 따로 둔다. 출력·마감으로 자동 기록하지 않는다.</li>
 * </ul>
 * 금액 상세를 읽는 출력은 각 서비스의 상세 조회를 거쳐 집계에 넣은 사원마다 조회 로그를 남긴다. 급여 원본은 읽기만 한다.
 */
@Service
public class FormPrintService {
    static final String WHT = "WHT";
    static final String SPS = "SPS";
    static final String REVIEW = "REVIEW";
    static final String OFFICIAL = "OFFICIAL";
    static final String CLOSED = "CLOSED";

    private final FormPrintStore store;
    private final WithholdingReportService whtService;
    private final WithholdingReportStore whtStore;
    private final SimplePayStmtService spsService;
    private final SimplePayStmtStore spsStore;
    private final DocPdfRenderer pdf;
    private final Clock clock;

    public FormPrintService(FormPrintStore store, WithholdingReportService whtService, WithholdingReportStore whtStore,
            SimplePayStmtService spsService, SimplePayStmtStore spsStore, DocPdfRenderer pdf, Clock clock) {
        this.store = store;
        this.whtService = whtService;
        this.whtStore = whtStore;
        this.spsService = spsService;
        this.spsStore = spsStore;
        this.pdf = pdf;
        this.clock = clock;
    }

    public record EditionView(String code, String title, String revision, String purpose, boolean approved,
            String blockReason) {
    }

    /** 출력 탭: 이 문서에 쓸 판본(내부 검토본 + 공식 판본 하나), 공식본 가능 여부와 이유, 출력 이력, 접수 근거. */
    public record Forms(String docKind, long docId, int versionNo, String status, List<EditionView> editions,
            boolean officialAllowed, String officialBlockReason, List<PrintLog> logs, Receipt receipt) {
    }

    public record PrintReq(String purpose) {
    }

    public record ReceiptReq(String receiptNo, LocalDate receiptDate, String note) {
    }

    /** 내려받을 출력물. fileName 에는 문서 종류·번호·버전·용도만 넣는다(주민번호·이름 없음). */
    public record Printed(String fileName, byte[] content, boolean reprint) {
    }

    private record Doc(String kind, long id, int versionNo, String status, String periodFrom, String periodTo) {
        FormEdition official() {
            return FormEdition.officialFor(kind, periodFrom, periodTo);
        }
    }

    public Forms forms(AuthUser user, String kind, long docId) {
        Doc d = doc(user.enterCd(), kind, docId);
        FormEdition official = d.official();
        List<EditionView> editions = List.of(view(FormEdition.INTERNAL_REVIEW, REVIEW), view(official, OFFICIAL));
        String block = officialBlock(d, official);
        return new Forms(kind, docId, d.versionNo(), d.status(), editions, block == null, block,
                store.logs(user.enterCd(), kind, docId), store.receipt(user.enterCd(), kind, docId).orElse(null));
    }

    /**
     * 출력. 막히면 실패를 이력에 남기고 409. 트랜잭션으로 묶지 않는다(실패 기록이 예외와 함께 되돌려지지 않게).
     */
    public Printed print(AuthUser user, String kind, long docId, PrintReq req, String path) {
        String purpose = req == null ? null : req.purpose();
        if (!REVIEW.equals(purpose) && !OFFICIAL.equals(purpose)) {
            throw PayrollInputException.badRequest("용도는 REVIEW(내부 검토) 또는 OFFICIAL(공식 인쇄)이에요.");
        }
        String enterCd = user.enterCd();
        Doc d = doc(enterCd, kind, docId);
        FormEdition edition = REVIEW.equals(purpose) ? FormEdition.INTERNAL_REVIEW : d.official();
        if (OFFICIAL.equals(purpose)) {
            String block = officialBlock(d, edition);
            if (block != null) {
                store.insertLog(enterCd, null, kind, docId, d.versionNo(), purpose, edition.name(), false, false, block,
                        user.loginId());
                throw PayrollInputException.conflict(block);
            }
            // 승인된 판본이 생기면 여기서 판본별 칸 배치로 출력한다(현재 승인 판본 없음, FormEdition 참고).
            throw new IllegalStateException("승인된 공식 판본의 출력 양식이 없어요: " + edition.name());
        }
        String body;
        byte[] content;
        try {
            body = reviewBody(user, d, path);
            content = pdf.render(title(d) + " 내부 검토본", body + footer(user));
        } catch (PayrollInputException e) {
            throw e;
        } catch (RuntimeException e) {
            store.insertLog(enterCd, null, kind, docId, d.versionNo(), purpose, edition.name(), false, false,
                    "출력물을 만들지 못했어요.", user.loginId());
            throw e;
        }
        String hash = sha256(edition.name() + "\n" + body);
        Long printId = store.findPrint(enterCd, kind, docId, purpose, edition.name(), hash).orElse(null);
        boolean reprint = printId != null;
        if (!reprint) {
            try {
                printId = store.insertPrint(enterCd, kind, docId, d.versionNo(), purpose, edition.name(), hash,
                        user.loginId());
            } catch (DuplicateKeyException race) {
                // 같은 입력을 동시에 출력한 경우: 먼저 만든 작성본을 쓴다.
                printId = store.findPrint(enterCd, kind, docId, purpose, edition.name(), hash).orElseThrow();
                reprint = true;
            }
        }
        store.insertLog(enterCd, printId, kind, docId, d.versionNo(), purpose, edition.name(), reprint, true, null,
                user.loginId());
        String fileName = (WHT.equals(kind) ? "withholding-report-" : "simple-pay-stmt-") + docId + "-v" + d.versionNo()
                + "-review.pdf";
        return new Printed(fileName, content, reprint);
    }

    /** 내려받기 응답(캐시 금지, 파일명에 개인정보 없음). X-Reprint: 같은 입력의 재출력이면 true. */
    public static org.springframework.http.ResponseEntity<byte[]> download(Printed p) {
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        org.springframework.http.ContentDisposition.attachment().filename(p.fileName()).build().toString())
                .header("X-Reprint", String.valueOf(p.reprint()))
                .body(p.content());
    }

    // ---- 접수 근거(사람 입력) ----

    @Transactional
    public Forms saveReceipt(AuthUser user, String kind, long docId, ReceiptReq req) {
        Doc d = doc(user.enterCd(), kind, docId);
        if (!CLOSED.equals(d.status())) {
            throw PayrollInputException.conflict("접수 근거는 마감본에만 적을 수 있어요.");
        }
        if (req == null || req.receiptNo() == null || req.receiptNo().isBlank() || req.receiptDate() == null) {
            throw PayrollInputException.badRequest("홈택스 접수번호와 접수일을 입력해 주세요.");
        }
        String no = req.receiptNo().trim();
        if (no.length() > 40 || no.chars().anyMatch(Character::isWhitespace)) {
            throw PayrollInputException.badRequest("접수번호는 공백 없이 40자 안이에요.");
        }
        if (req.receiptDate().isAfter(LocalDate.now(clock))) {
            throw PayrollInputException.badRequest("접수일은 오늘 이후로 적을 수 없어요.");
        }
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        if (note != null && note.length() > 500) {
            throw PayrollInputException.badRequest("메모는 500자 안이에요.");
        }
        store.saveReceipt(user.enterCd(), kind, docId, no, req.receiptDate(), note, user.loginId());
        return forms(user, kind, docId);
    }

    @Transactional
    public Forms deleteReceipt(AuthUser user, String kind, long docId) {
        doc(user.enterCd(), kind, docId);
        store.deleteReceipt(user.enterCd(), kind, docId);
        return forms(user, kind, docId);
    }

    // ---- 내부 ----

    private static String officialBlock(Doc d, FormEdition edition) {
        if (!edition.approved) {
            return edition.title + " " + edition.revision + ": " + edition.blockReason;
        }
        if (!CLOSED.equals(d.status())) {
            return "공식 인쇄본은 마감본에서만 출력할 수 있어요.";
        }
        return null;
    }

    private static EditionView view(FormEdition e, String purpose) {
        return new EditionView(e.name(), e.title, e.revision, purpose, e.approved, e.blockReason);
    }

    private Doc doc(String enterCd, String kind, long docId) {
        if (WHT.equals(kind)) {
            WithholdingReportStore.Header h = whtStore.header(enterCd, docId);
            if (h == null) {
                throw PayrollInputException.notFound("신고서를 찾을 수 없어요.");
            }
            return new Doc(kind, docId, h.versionNo(), h.status(), h.periodFrom(), h.periodTo());
        }
        if (SPS.equals(kind)) {
            SimplePayStmtStore.Header h = spsStore.header(enterCd, docId);
            if (h == null) {
                throw PayrollInputException.notFound("명세서를 찾을 수 없어요.");
            }
            return new Doc(kind, docId, h.versionNo(), h.status(), h.periodFrom(), h.periodTo());
        }
        throw new IllegalArgumentException(kind);
    }

    private static String title(Doc d) {
        return WHT.equals(d.kind()) ? "원천징수이행상황신고서" : "근로소득 간이지급명세서";
    }

    /** 출력 시각·작업자는 해시에 넣지 않는다(같은 입력 판정은 내용만으로). */
    private String footer(AuthUser user) {
        return "<p style=\"font-size:8pt\">출력 " + esc(user.loginId()) + " · "
                + java.time.LocalDateTime.now(clock).withNano(0) + "</p>";
    }

    private String reviewBody(AuthUser user, Doc d, String path) {
        StringBuilder b = new StringBuilder();
        b.append("<h2 style=\"border:2px solid #000;padding:4px;text-align:center\">내부 검토용 · 제출 불가</h2>");
        b.append("<p>법정 서식이 아닌 검토 자료예요. 이 출력물로 신고·제출하지 마세요.</p>");
        if (WHT.equals(d.kind())) {
            WithholdingReportService.Detail x = whtService.detail(user, d.id(), path);
            var h = x.report();
            b.append("<h3>").append(title(d)).append("</h3><p>사업장 ").append(esc(h.siteName())).append(" · ")
                    .append(period(h.periodFrom(), h.periodTo())).append(" · ").append(h.cycle()).append(" · ")
                    .append(h.versionNo()).append("번째 버전 · ").append(h.status()).append("</p>");
            b.append("<table border=\"1\"><tr><th>귀속월</th><th>지급월</th><th>소득</th><th>건수</th><th>인원</th>"
                    + "<th>지급액</th><th>비과세</th><th>소득세</th><th>지방소득세</th></tr>");
            for (var l : x.lines()) {
                var s = l.sum();
                b.append("<tr><td>").append(l.payMonth()).append("</td><td>").append(l.paidMonth()).append("</td><td>")
                        .append(esc(l.incomeKind())).append("</td>").append(cells(s.count(), s.empCount(), s.gross(),
                                s.nontax(), s.incomeTax(), s.localTax())).append("</tr>");
            }
            var t = x.total();
            b.append("<tr><th colspan=\"3\">합계</th>").append(cells(t.count(), t.empCount(), t.gross(), t.nontax(),
                    t.incomeTax(), t.localTax())).append("</tr></table>");
            var r = x.reconcile();
            b.append("<h3>대사</h3><table border=\"1\"><tr><th></th><th>지급액</th><th>소득세</th><th>지방소득세</th></tr>")
                    .append("<tr><td>신고서</td>").append(td(r.report().gross())).append(td(r.report().incomeTax()))
                    .append(td(r.report().localTax())).append("</tr><tr><td>현재 원본</td>").append(td(r.source().gross()))
                    .append(td(r.source().incomeTax())).append(td(r.source().localTax()))
                    .append("</tr><tr><td>원본 밖 조정</td><td></td>").append(td(r.adjIncomeTax()))
                    .append(td(r.adjLocalTax())).append("</tr></table>");
            checks(b, x.checks().stream().map(c -> c.level() + " " + c.message()).toList());
        } else {
            SimplePayStmtService.Detail x = spsService.detail(user, d.id(), path);
            var h = x.stmt();
            b.append("<h3>").append(title(d)).append("</h3><p>제출자 ").append(esc(x.submitterName())).append(" · ")
                    .append(period(h.periodFrom(), h.periodTo())).append(" · ").append(h.versionNo())
                    .append("번째 버전 · ").append(h.status()).append("</p>");
            b.append("<table border=\"1\"><tr><th>사번</th><th>이름</th><th>식별정보</th><th>건수</th><th>지급액</th>"
                    + "<th>비과세</th><th>과세</th></tr>");
            for (var e : x.earners()) {
                b.append("<tr><td>").append(esc(e.empNo())).append("</td><td>").append(esc(maskName(e.empName())))
                        .append("</td><td>").append(esc(e.idStatus())).append("</td><td>").append(e.count())
                        .append("</td>").append(td(e.gross())).append(td(e.nontax())).append(td(e.taxable()))
                        .append("</tr>");
            }
            var t = x.total();
            b.append("<tr><th colspan=\"3\">합계(").append(t.empCount()).append("명)</th><td>").append(t.count())
                    .append("</td>").append(td(t.gross())).append(td(t.nontax())).append(td(t.taxable()))
                    .append("</tr></table>");
            checks(b, x.checks().stream().map(c -> c.level() + " " + c.message()).toList());
        }
        return b.toString();
    }

    private static void checks(StringBuilder b, List<String> lines) {
        b.append("<h3>검증 결과</h3>");
        if (lines.isEmpty()) {
            b.append("<p>오류 없음</p>");
            return;
        }
        b.append("<ul>");
        lines.forEach(l -> b.append("<li>").append(esc(l)).append("</li>"));
        b.append("</ul>");
    }

    private static String cells(int count, int emps, long gross, long nontax, long incomeTax, long localTax) {
        return "<td>" + count + "</td><td>" + emps + "</td>" + td(gross) + td(nontax) + td(incomeTax) + td(localTax);
    }

    private static String td(long won) {
        return "<td style=\"text-align:right\">" + String.format("%,d", won) + "</td>";
    }

    private static String period(String from, String to) {
        String f = from.substring(0, 4) + "-" + from.substring(4);
        return from.equals(to) ? f : f + " ~ " + to.substring(0, 4) + "-" + to.substring(4);
    }

    /** 이름 가림: 첫 글자만 남긴다(홍길동 → 홍**). */
    static String maskName(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        return name.charAt(0) + "*".repeat(Math.max(1, name.length() - 1));
    }

    private static String esc(String s) {
        return s == null ? "" : DocTemplateEngine.escape(s);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
