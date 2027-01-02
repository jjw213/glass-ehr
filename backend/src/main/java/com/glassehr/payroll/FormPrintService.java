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
import java.time.ZoneId;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 원천세·간이지급명세서 서식 출력과 출력 이력·접수 근거(#557, docs/withholding-design.md 3장 버전과 출력·4장·5장 5번).
 * <ul>
 *   <li>내부 검토본: 이름을 가린 대사표·오류 목록에 '내부 검토용 · 제출 불가'를 찍는다. 작성 중인 본도 출력할 수 있다.</li>
 *   <li>공식 인쇄본: 승인된 판본({@link FormEdition#approved}) + 적용 시기 + 마감본에서만. 칸 값은 정답 자료로 대조한
 *       {@link Form21Cells}·{@link Form24_4Cells} 로 만든다. 원천세는 칸을 가를 근거가 없는 자료(비과세 세부 구분, 중도퇴사,
 *       원본 밖 조정, 세액 미확인)가 있으면 막는다. 간이지급은 내·외국인·거주자 자료와 주민번호 제출용 열람 절차가 없어 막는다.</li>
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

    @Autowired
    public FormPrintService(FormPrintStore store, WithholdingReportService whtService, WithholdingReportStore whtStore,
            SimplePayStmtService spsService, SimplePayStmtStore spsStore, DocPdfRenderer pdf) {
        this(store, whtService, whtStore, spsService, spsStore, pdf, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    FormPrintService(FormPrintStore store, WithholdingReportService whtService, WithholdingReportStore whtStore,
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

    private record Doc(String kind, long id, int versionNo, String status, String periodFrom, String periodTo,
            FormPrintStore.Withholder withholder) {
        FormEdition official() {
            return FormEdition.officialFor(kind, periodFrom, periodTo);
        }
    }

    public Forms forms(AuthUser user, String kind, long docId) {
        Doc d = doc(user.enterCd(), kind, docId);
        FormEdition official = d.official();
        List<EditionView> editions = List.of(view(FormEdition.INTERNAL_REVIEW, REVIEW), view(official, OFFICIAL));
        String block = officialBlock(d, official, LocalDate.now(clock));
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
        boolean official = OFFICIAL.equals(purpose);
        FormEdition edition = official ? d.official() : FormEdition.INTERNAL_REVIEW;
        if (official) {
            String block = officialBlock(d, edition, LocalDate.now(clock));
            if (block != null) {
                store.insertLog(enterCd, null, kind, docId, d.versionNo(), purpose, edition.name(), false, false, block,
                        user.loginId());
                throw PayrollInputException.conflict(block);
            }
        }
        String body;
        byte[] content;
        try {
            body = official ? whtOfficialBody(user, d, edition, path) : reviewBody(user, d, path);
            content = pdf.render(title(d) + (official ? " " + edition.revision : " 내부 검토본"), body + footer(user));
        } catch (OfficialBlocked e) {
            store.insertLog(enterCd, null, kind, docId, d.versionNo(), purpose, edition.name(), false, false,
                    e.getMessage(), user.loginId());
            throw PayrollInputException.conflict(e.getMessage());
        } catch (PayrollInputException e) {
            throw e;
        } catch (RuntimeException e) {
            store.insertLog(enterCd, null, kind, docId, d.versionNo(), purpose, edition.name(), false, false,
                    "출력물을 만들지 못했어요.", user.loginId());
            throw e;
        }
        String hash = sha256(edition.name() + "\n" + body);
        boolean reprint = recordSuccess(user, d, purpose, edition.name(), hash);
        String fileName = (WHT.equals(kind) ? "withholding-report-" : "simple-pay-stmt-") + docId + "-v" + d.versionNo()
                + (official ? "-official.pdf" : "-review.pdf");
        return new Printed(fileName, content, reprint);
    }

    /** 성공 이력: 같은 입력(해시)이면 작성본을 새로 만들지 않고 재출력으로 적는다. 재출력이면 true. */
    private boolean recordSuccess(AuthUser user, Doc d, String purpose, String edition, String hash) {
        String enterCd = user.enterCd();
        Long printId = store.findPrint(enterCd, d.kind(), d.id(), purpose, edition, hash).orElse(null);
        boolean reprint = printId != null;
        if (!reprint) {
            try {
                printId = store.insertPrint(enterCd, d.kind(), d.id(), d.versionNo(), purpose, edition, hash,
                        user.loginId());
            } catch (DuplicateKeyException race) {
                // 같은 입력을 동시에 출력한 경우: 먼저 만든 작성본을 쓴다.
                printId = store.findPrint(enterCd, d.kind(), d.id(), purpose, edition, hash).orElseThrow();
                reprint = true;
            }
        }
        store.insertLog(enterCd, printId, d.kind(), d.id(), d.versionNo(), purpose, edition, reprint, true, null,
                user.loginId());
        return reprint;
    }

    // ---- 홈택스 전자신고 파일(#559) ----

    static final String EFILE = "EFILE";
    static final String LATE = "LATE";
    static final String REGULAR = "REGULAR";

    /**
     * @param filingType    REGULAR(정기) 또는 LATE(기한후). 접수된 이전 버전이 있으면 수정신고(02)로 만든다.
     * @param hometaxUserId 홈택스 사용자ID(Header 항목 11). 파일에만 쓰고 저장·기록하지 않는다.
     */
    public record EfileReq(String filingType, String hometaxUserId) {
    }

    /** 내려받을 전자신고 파일. sha256 은 내려받는 바이트 그대로의 해시(출력 이력 input_hash 와 같다). */
    public record Efile(String fileName, byte[] content, boolean reprint, String sha256) {
    }

    /**
     * 원천세 홈택스 전자신고 파일(docs/withholding-design.md 5장 7번). 공식 인쇄본과 같은 조건(승인 판본·적용 시기·마감본·
     * 원천징수의무자 기본사항·칸을 가를 근거)을 지나야 하고, 파일 규격은 {@link WhtEfileWriter} 판본(2026.5.16. 적용) 안에서만 만든다.
     * 생성·재생성·실패마다 출력 이력(purpose EFILE)을 남기고 파일 해시를 적는다. 금액 상세는 상세 조회를 거쳐 조회 로그가 남는다.
     * 트랜잭션으로 묶지 않는다(실패 기록이 예외와 함께 되돌려지지 않게).
     */
    public Efile efile(AuthUser user, long docId, EfileReq req, String path) {
        if (req == null || (!REGULAR.equals(req.filingType()) && !LATE.equals(req.filingType()))) {
            throw PayrollInputException.badRequest("신고 구분은 REGULAR(정기) 또는 LATE(기한후)예요.");
        }
        String userId = req.hometaxUserId() == null ? "" : req.hometaxUserId().trim();
        // Header 항목 11 사용자ID: 문자 20바이트. 영문·숫자만 받는다(값은 메시지·로그에 넣지 않는다).
        if (!userId.matches("[A-Za-z0-9]{1,20}")) {
            throw PayrollInputException.badRequest("홈택스 사용자ID는 영문·숫자 20자 안으로 입력해 주세요.");
        }
        String enterCd = user.enterCd();
        Doc d = doc(enterCd, WHT, docId);
        String edition = WhtEfileWriter.EDITION;
        LocalDate today = LocalDate.now(clock);
        String block = officialBlock(d, d.official(), today);
        if (block == null && !WhtEfileWriter.appliesOn(today)) {
            block = WhtEfileWriter.EDITION_LABEL + "은 " + WhtEfileWriter.APPLIES_FROM
                    + " 작성분부터 써요. 그 전 판본은 미확인이라 파일을 만들지 않아요.";
        }
        if (block != null) {
            store.insertLog(enterCd, null, WHT, docId, d.versionNo(), EFILE, edition, false, false, block,
                    user.loginId());
            throw PayrollInputException.conflict(block);
        }
        WhtEfileWriter.Efile file;
        try {
            WithholdingReportService.Detail x = whtService.detail(user, docId, path);
            boolean correction = receiptedAncestor(enterCd, x.report()) != null;
            if (correction && LATE.equals(req.filingType())) {
                throw new OfficialBlocked("접수된 이전 버전이 있어 수정신고(02) 파일로 만들어요. 기한후(03)로 고를 수 없어요.");
            }
            String detailCode = correction ? WhtEfileWriter.CORRECTION
                    : LATE.equals(req.filingType()) ? WhtEfileWriter.LATE : WhtEfileWriter.REGULAR;
            Map<String, String> cells = new java.util.LinkedHashMap<>(Form21Cells.cells(whtInput(enterCd, x, correction)));
            var w = d.withholder();
            // 별지 제21호서식 본표 H1~H8 → Header 항목 17~21·26·27, 납세자ID 는 사업자등록번호 숫자만(수록요령).
            cells.put("H1", w.company());
            cells.put("H2", w.representative());
            cells.put("H3", w.collective() ? "Y" : "N");
            cells.put("H4", w.businessUnit() ? "Y" : "N");
            cells.put("H5", w.businessNo() == null ? null : w.businessNo().replaceAll("[^0-9]", ""));
            cells.put("H6", w.address());
            cells.put("H7", w.phone());
            cells.put("H8", w.email());
            cells.put("사용자ID", userId);
            cells.put("제출연월", today.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM")));
            String cycle = WithholdingReportService.SEMIANNUAL.equals(x.report().cycle()) ? "02" : "01";
            file = WhtEfileWriter.write(new WhtEfileWriter.Input(detailCode, cycle, today, cells));
        } catch (OfficialBlocked | WhtEfileWriter.Rejected e) {
            store.insertLog(enterCd, null, WHT, docId, d.versionNo(), EFILE, edition, false, false, e.getMessage(),
                    user.loginId());
            throw PayrollInputException.conflict(e.getMessage());
        } catch (PayrollInputException e) {
            throw e;
        } catch (RuntimeException e) {
            store.insertLog(enterCd, null, WHT, docId, d.versionNo(), EFILE, edition, false, false,
                    "전자신고 파일을 만들지 못했어요.", user.loginId());
            throw e;
        }
        String hash = sha256(file.content());
        boolean reprint = recordSuccess(user, d, EFILE, edition, hash);
        return new Efile(file.fileName(), file.content(), reprint, hash);
    }

    /** 전자신고 파일 내려받기(캐시 금지). 파일명은 규격대로 작성일자+C103900.신고구분상세코드(개인정보 없음). */
    public static org.springframework.http.ResponseEntity<byte[]> download(Efile f) {
        return org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM)
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        org.springframework.http.ContentDisposition.attachment().filename(f.fileName()).build().toString())
                .header("X-Reprint", String.valueOf(f.reprint()))
                .header("X-File-Sha256", f.sha256())
                .body(f.content());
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

    /** 공식본을 막는 자료 부족(출력 이력에 실패로 남긴다). */
    private static final class OfficialBlocked extends RuntimeException {
        OfficialBlocked(String message) {
            super(message);
        }
    }

    static final String SPS_DATA_MISSING = "소득자 내·외국인·거주자 구분 자료와 제출용 주민등록번호 열람 절차가 없어 "
            + "공식 인쇄본을 만들 수 없어요(미확보). 칸 정의와 출력 대조는 승인됐어요.";

    private static String officialBlock(Doc d, FormEdition edition, LocalDate today) {
        if (!edition.approved) {
            return edition.title + " " + edition.revision + ": " + edition.blockReason;
        }
        if (!edition.appliesOn(today)) {
            return edition.title + " " + edition.revision + "은 " + edition.filedFrom
                    + " 이후 신고분부터 써요. 그 전 신고용 종전 서식 판본은 미확보예요.";
        }
        if (!CLOSED.equals(d.status())) {
            return "공식 인쇄본은 마감본에서만 출력할 수 있어요.";
        }
        if (SPS.equals(d.kind())) {
            // 별지 제24호의4서식(1) ⑭⑮(반기)·⑩⑪(월별) 내·외국인·거주자 칸과 ⑫/⑨ 주민등록번호는 필수 칸이다.
            // 사원 원본에 내·외국인·거주자 구분이 없고, 제출용 복호화 절차(docs/rrn-design.md)가 없어 지어내지 않는다.
            return SPS_DATA_MISSING;
        }
        if (d.withholder() == null) {
            return "원천징수의무자 기본사항(H1~H8)이 확인되지 않아 공식 인쇄본을 만들 수 없어요.";
        }
        return null;
    }

    private Long receiptedAncestor(String enterCd, WithholdingReportStore.Header report) {
        Set<Long> seen = new HashSet<>();
        seen.add(report.reportId());
        Long id = report.parentId();
        while (id != null) {
            if (!seen.add(id)) {
                throw new OfficialBlocked("신고서 이전 버전 연결이 순환해요.");
            }
            if (store.receipt(enterCd, WHT, id).isPresent()) {
                return id;
            }
            var parent = whtStore.header(enterCd, id);
            if (parent == null) {
                throw new OfficialBlocked("신고서 이전 버전을 확인할 수 없어요.");
            }
            id = parent.parentId();
        }
        return null;
    }

    /**
     * 원천세 공식 인쇄본 본문(별지 제21호서식 칸 값). 원본은 정기 급여(근로소득 간이세액 A01)뿐이라,
     * 서식 칸으로 가를 근거가 없는 자료가 있으면 지어내지 않고 막는다.
     * 수정신고: 가장 가까운 홈택스 접수본을 수정 전 기준으로 쓴다 — 수정 전(상단 빨강)·수정 후(하단 검정).
     */
    private String whtOfficialBody(AuthUser user, Doc d, FormEdition edition, String path) {
        WithholdingReportService.Detail x = whtService.detail(user, d.id(), path);
        Long parentId = receiptedAncestor(user.enterCd(), x.report());
        boolean correction = parentId != null;
        Map<String, String> after = Form21Cells.cells(whtInput(user.enterCd(), x, correction));
        StringBuilder b = new StringBuilder();
        var h = x.report();
        b.append("<h3>").append(esc(edition.title)).append(" · ").append(esc(edition.revision)).append("</h3><p>사업장 ")
                .append(esc(h.siteName())).append(" · ").append(period(h.periodFrom(), h.periodTo())).append(" · ")
                .append(h.versionNo()).append("번째 버전</p>");
        var w = d.withholder();
        // 소득세법 시행규칙 별지 제21호서식 본표 H1~H8 (승인 자료 form21_20260522_fields.csv).
        b.append("<table border=\"1\"><tr><th>법인명(상호)</th><td>").append(esc(w.company()))
                .append("</td><th>대표자(성명)</th><td>").append(esc(w.representative()))
                .append("</td></tr><tr><th>일괄납부여부</th><td>").append(w.collective() ? "여" : "부")
                .append("</td><th>사업자단위과세여부</th><td>").append(w.businessUnit() ? "여" : "부")
                .append("</td></tr><tr><th>사업자(주민)등록번호</th><td>").append(esc(w.businessNo()))
                .append("</td><th>사업장소재지</th><td>").append(esc(w.address()))
                .append("</td></tr><tr><th>전화번호</th><td>").append(esc(w.phone()))
                .append("</td><th>전자우편주소</th><td>").append(esc(w.email())).append("</td></tr></table>");
        if (correction) {
            Map<String, String> before = Form21Cells.cells(
                    whtInput(user.enterCd(), whtService.detail(user, parentId, path), true));
            cellTable(b, "수정 전", before, "#c00");
            cellTable(b, "수정 후", after, "#000");
        } else {
            cellTable(b, null, after, "#000");
        }
        return b.toString();
    }

    private Form21Cells.Input whtInput(String enterCd, WithholdingReportService.Detail x, boolean correction) {
        var h = x.report();
        var t = x.total();
        if (t.taxUnknown() > 0) {
            throw new OfficialBlocked("세액이 확인되지 않은 지급 건이 있어 공식 인쇄본을 만들 수 없어요.");
        }
        if (!x.adjustments().isEmpty()) {
            throw new OfficialBlocked("원본 밖 조정은 서식의 어느 칸에 적을지 근거가 없어 공식 인쇄본에 넣지 않아요.");
        }
        if (t.nontax() > 0) {
            // 작성방법: ⑤ 총지급액은 비과세 포함, 다만 시행령 제214조 제1항 제2호의2·제2호의3 해당분은 제외.
            throw new OfficialBlocked("비과세 중 소득세법 시행령 제214조 제1항 제2호의2·제2호의3 해당분을 가를 자료가 없어 "
                    + "⑤ 총지급액을 확정할 수 없어요.");
        }
        boolean half = WithholdingReportService.SEMIANNUAL.equals(h.cycle());
        var lines = x.lines();
        if (!half && lines.stream().map(l -> l.payMonth() + "/" + l.paidMonth()).distinct().count() > 1) {
            throw new OfficialBlocked("귀속연월·지급연월이 다른 지급 건이 섞여 있어 한 장의 ②·③ 칸에 적을 수 없어요.");
        }
        Set<Long> empIds = new HashSet<>();
        x.sources().forEach(s -> empIds.add(s.empId()));
        LocalDate from = LocalDate.parse(h.periodFrom() + "01", YMD);
        LocalDate to = LocalDate.parse(h.periodTo() + "01", YMD).plusMonths(1).minusDays(1);
        if (!empIds.isEmpty() && spsStore.empInfos(enterCd, empIds).stream().anyMatch(e -> e.retireDate() != null
                && !e.retireDate().isBefore(from) && !e.retireDate().isAfter(to))) {
            throw new OfficialBlocked("기간 중 퇴사자가 있어요. 중도퇴사 연말정산(A02)을 간이세액(A01)과 가를 자료가 없어 "
                    + "공식 인쇄본을 만들 수 없어요.");
        }
        // ④ 인원: 매월은 소득자 수, 반기는 마지막 달 인원(작성방법 2).
        int count = half
                ? (int) x.sources().stream().filter(s -> h.periodTo().equals(s.payMonth())).map(s -> s.empId())
                        .distinct().count()
                : empIds.size();
        String payMonth = ym(half ? h.periodFrom() : lines.isEmpty() ? h.periodFrom() : lines.get(0).payMonth());
        String paidMonth = ym(half ? h.periodTo() : lines.isEmpty() ? h.periodTo() : lines.get(0).paidMonth());
        return new Form21Cells.Input(half, false, correction, payMonth, paidMonth,
                Map.of("A01", new Form21Cells.Row(count, t.gross(), t.incomeTax(), 0, 0)), null);
    }

    private static final java.time.format.DateTimeFormatter YMD = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    private static String ym(String yyyymm) {
        return yyyymm.length() == 6 ? yyyymm.substring(0, 4) + "-" + yyyymm.substring(4) : yyyymm;
    }

    private static void cellTable(StringBuilder b, String caption, Map<String, String> cells, String color) {
        if (caption != null) {
            b.append("<h4 style=\"color:").append(color).append("\">").append(caption).append("</h4>");
        }
        b.append("<table border='1' style='color:").append(color).append(";font-size:8pt'><tr>");
        for (String code : List.of("01.1", "01.2", "01.3", "01.4", "02", "03")) {
            if (cells.containsKey(code)) {
                b.append("<th colspan='3'>").append(Form21Cells.label(code)).append(" ").append(esc(cells.get(code)))
                        .append("</th>");
            }
        }
        b.append("</tr><tr><th>소득 구분</th>");
        var columns = Form21Cells.COL_NAMES.keySet().stream().sorted().toList();
        for (String col : columns) {
            b.append("<th>").append(Form21Cells.COL_NAMES.get(col)).append("</th>");
        }
        b.append("</tr>");
        for (String row : Form21Cells.ROW_NAMES.keySet().stream().sorted().toList()) {
            b.append("<tr><th>").append(Form21Cells.ROW_NAMES.get(row)).append(" ").append(row).append("</th>");
            for (String col : columns) {
                String code = row + "." + col;
                b.append("<td title='").append(Form21Cells.label(code)).append("' style='text-align:right'>")
                        .append(esc(cells.get(code))).append("</td>");
            }
            b.append("</tr>");
        }
        b.append("</table>");
        if (cells.containsKey("15")) {
            b.append("<p>⑮ 일반환급 ").append(esc(cells.get("15"))).append("</p>");
        }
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
            return new Doc(kind, docId, h.versionNo(), h.status(), h.periodFrom(), h.periodTo(),
                    CLOSED.equals(h.status()) ? store.withholder(enterCd, h.siteCode()).orElse(null) : null);
        }
        if (SPS.equals(kind)) {
            SimplePayStmtStore.Header h = spsStore.header(enterCd, docId);
            if (h == null) {
                throw PayrollInputException.notFound("명세서를 찾을 수 없어요.");
            }
            return new Doc(kind, docId, h.versionNo(), h.status(), h.periodFrom(), h.periodTo(), null);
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
            checks(b, x.checks().stream().map(c -> c.level() + " " + c.reviewMessage()).toList());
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
            checks(b, x.checks().stream().map(c -> c.level() + " " + c.reviewMessage()).toList());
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
        return sha256(s.getBytes(StandardCharsets.UTF_8));
    }

    /** 파일 해시(전자신고 파일은 내려받는 바이트 그대로). */
    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
