package com.glassehr.document;

import com.glassehr.document.DocTemplateEngine.FieldSpec;
import com.glassehr.document.DocTemplateEngine.TemplateException;
import com.glassehr.document.DocumentDtos.IssueRequest;
import com.glassehr.document.DocumentDtos.IssueView;
import com.glassehr.document.DocumentDtos.KindView;
import com.glassehr.document.DocumentDtos.SelfIssueRequest;
import com.glassehr.document.DocumentDtos.TemplateCreateRequest;
import com.glassehr.document.DocumentDtos.TemplateUpdateRequest;
import com.glassehr.document.DocumentDtos.TemplateView;
import com.glassehr.document.DocumentDtos.VerifyView;
import com.glassehr.document.DocumentDtos.VersionRequest;
import com.glassehr.document.DocumentDtos.VersionView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 문서 양식 엔진(#221, docs/common-parts-design.md 6장).
 * <ul>
 *   <li>양식: 문서 종류(코드 등록)별 HTML 양식. 버전은 적용시작일 이력이고 만든 뒤 고치지 않는다.</li>
 *   <li>저장 검사: 등록 필드만·필수 필드 포함·스크립트·외부 자원 금지·XHTML({@link DocTemplateEngine#validate}).</li>
 *   <li>발급: 발급일(Asia/Seoul) 버전으로 치환 → PDF → SHA-256 과 함께 보관. 원본 데이터가 바뀌어도 발급본은 그대로.</li>
 *   <li>진위 확인: 올린 PDF 의 SHA-256 이 이 법인 발급 기록과 같은지.</li>
 * </ul>
 * 법인은 세션 값만 받는다. 다른 법인의 양식·발급·사원 ID 는 404(존재 여부를 드러내지 않음).
 */
@Service
public class DocumentService {

    private static final DateTimeFormatter NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final char[] NO_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    /** 자동으로 만드는 기본 양식 버전의 적용시작일(과거 어느 날 발급해도 적용되게). */
    static final LocalDate DEFAULT_FROM = LocalDate.of(1900, 1, 1);

    /**
     * 문서에 넣을 법인 로고·직인(#371). 이미지 칸 이름(logo·seal) → 이미지, 넣지 않을 칸은 빠진다.
     * selfIssued 는 사원 셀프 발급인지(셀프 발급 직인 포함 설정), date 는 발급일(설정 적용일).
     */
    @FunctionalInterface
    public interface CompanyImages {
        Map<String, DocTemplateEngine.ImageMark> of(String enterCd, DocKind kind, boolean selfIssued, LocalDate date);
    }

    private final DocumentStore store;
    private final DocPdfRenderer pdf;
    private final CompanyImages companyImages;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public DocumentService(DocumentStore store, DocPdfRenderer pdf, CompanyImages companyImages) {
        this(store, pdf, companyImages, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    /** 테스트용: 법인 이미지가 없는 법인. */
    DocumentService(DocumentStore store, DocPdfRenderer pdf, Clock clock) {
        this(store, pdf, (enterCd, kind, selfIssued, date) -> Map.of(), clock);
    }

    DocumentService(DocumentStore store, DocPdfRenderer pdf, CompanyImages companyImages, Clock clock) {
        this.store = store;
        this.pdf = pdf;
        this.companyImages = companyImages;
        this.clock = clock;
    }

    /** 문서 종류별 쓸 수 있는 변수 목록(양식 편집용). 법인 이미지 칸은 {@code company.logo} 처럼 템플릿 이름으로 준다. */
    public List<KindView> kinds() {
        return DocKind.all().stream().map(k -> {
            FieldSpec s = k.spec();
            Map<String, List<String>> lists = new HashMap<>();
            s.lists().forEach((path, items) -> lists.put(path, List.copyOf(new TreeSet<>(items))));
            return new KindView(k.name(), k.label(), List.copyOf(new TreeSet<>(s.fields())), lists,
                    List.copyOf(new TreeSet<>(s.required())), List.copyOf(new TreeSet<>(s.signSlots())),
                    s.imageSlots().stream().map(slot -> "company." + slot).sorted().toList());
        }).toList();
    }

    // ---------------------------------------------------------------- 양식

    public List<TemplateView> templates(String enterCd) {
        return store.templates(enterCd).stream().map(DocumentService::view).toList();
    }

    @Transactional
    public TemplateView createTemplate(String enterCd, TemplateCreateRequest req, String actor) {
        DocKind kind = DocKind.parse(req.kind());
        if (kind == null) {
            throw DocumentException.badRequest("등록되지 않은 문서 종류예요: " + req.kind());
        }
        long id = store.insertTemplate(enterCd, kind.name(), req.name().strip(), actor, now());
        return view(load(enterCd, id));
    }

    @Transactional
    public TemplateView updateTemplate(String enterCd, long templateId, TemplateUpdateRequest req, String actor) {
        DocumentStore.Template t = load(enterCd, templateId);
        store.updateTemplate(enterCd, t.templateId(), req.name().strip(), req.use() == null ? t.use() : req.use(),
                actor, now());
        return view(load(enterCd, templateId));
    }

    public List<VersionView> versions(String enterCd, long templateId) {
        load(enterCd, templateId);
        return store.versions(enterCd, templateId).stream().map(DocumentService::view).toList();
    }

    @Transactional
    public VersionView createVersion(String enterCd, long templateId, VersionRequest req, String actor) {
        DocumentStore.Template t = load(enterCd, templateId);
        DocKind kind = kindOf(t);
        try {
            DocTemplateEngine.validate(req.bodyHtml(), kind.spec());
        } catch (TemplateException e) {
            throw DocumentException.badRequest(e.getMessage());
        }
        if (store.versionFromExists(enterCd, templateId, req.effectiveFrom())) {
            throw DocumentException.conflict("같은 적용시작일 버전이 이미 있어요: " + req.effectiveFrom());
        }
        long versionId = store.insertVersion(enterCd, templateId, req.bodyHtml(), req.effectiveFrom(), actor, now());
        return store.versions(enterCd, templateId).stream().filter(v -> v.versionId() == versionId)
                .map(DocumentService::view).findFirst().orElseThrow();
    }

    // ---------------------------------------------------------------- 발급

    @Transactional
    public IssueView issue(String enterCd, long templateId, IssueRequest req, String actor) {
        DocumentStore.Template t = load(enterCd, templateId);
        if (!t.use()) {
            throw DocumentException.conflict("사용 안 함으로 바꾼 양식이라 발급할 수 없어요");
        }
        if (kindOf(t) == DocKind.USE_CERT) {
            throw DocumentException.badRequest("사용증명서는 퇴직 처리에서 기재 항목을 선택해 발급해 주세요");
        }
        if (kindOf(t) == DocKind.LABOR_CONTRACT) {
            throw DocumentException.badRequest("근로계약서는 사원 근로계약에서 전자 교부로 발급해 주세요");
        }
        if (kindOf(t) == DocKind.HR_CARD) {
            throw DocumentException.badRequest("인사기록카드는 인사정보 화면에서 출력해 주세요");
        }
        if (kindOf(t) == DocKind.LEAVE_PROMO_FIRST || kindOf(t) == DocKind.LEAVE_PROMO_SECOND) {
            throw DocumentException.badRequest("연차 사용 촉진 통지문은 연차 사용 촉진 화면에서 통지를 보낼 때 만들어져요");
        }
        if (kindOf(t) == DocKind.PAYSLIP) {
            throw DocumentException.badRequest("임금명세서는 급여 차수에서 공개하면 직원이 급여명세서 화면에서 내려받아요");
        }
        return issueWith(enterCd, t, req.empId(), req.purpose(), Map.of(), false, actor, now());
    }

    /**
     * 사원 셀프 발급(#222). 사원 ID 는 세션 계정에 연결된 사원만 받는다(요청으로 받지 않는다).
     * 셀프 발급 종류(재직·경력증명서)만, 재직증명서는 오늘 재직 중인 사원만. 양식은 그 종류의 사용 중 양식,
     * 법인에 그 종류 양식이 아직 없으면 기본 양식을 만들어 쓴다.
     */
    @Transactional
    public IssueView selfIssue(String enterCd, long empId, SelfIssueRequest req, String actor) {
        DocKind kind = DocKind.parse(req.kind());
        if (kind == null || !kind.selfIssue()) {
            throw DocumentException.badRequest("직접 발급할 수 없는 문서 종류예요: " + req.kind());
        }
        LocalDateTime at = now();
        DocumentStore.EmployeeFacts emp = store.employeeFacts(enterCd, empId, at.toLocalDate())
                .orElseThrow(() -> DocumentException.notFound("사원이 없어요: " + empId));
        if (emp.hireDate().isAfter(at.toLocalDate())) {
            throw DocumentException.conflict("입사일부터 증명서를 발급할 수 있어요");
        }
        if (kind == DocKind.EMPLOYMENT_CERT && emp.retireDate() != null && emp.retireDate().isBefore(at.toLocalDate())) {
            throw DocumentException.conflict("퇴직한 사원은 재직증명서를 발급할 수 없어요. 경력증명서를 골라 주세요");
        }
        return issueWith(enterCd, activeTemplate(enterCd, kind, actor, at), empId, req.purpose(), Map.of(), true, actor,
                at);
    }

    /**
     * 사용증명서(근로기준법 제39조) PDF 발급. 퇴직 처리의 사용증명서 발급({@code RetirementService#issueCertificate})이
     * 같은 트랜잭션에서 부른다. rows 는 근로자가 요구한 기재 항목만(제39조 제2항) 담아 넘긴다.
     */
    @Transactional
    public IssueView issueUseCertificate(String enterCd, long empId, LocalDate requestedOn, List<CertRow> rows,
            String purpose, String actor) {
        LocalDateTime at = now();
        List<Map<String, Object>> list = rows.stream()
                .<Map<String, Object>>map(r -> Map.of("label", r.label(), "value", r.value() == null ? "" : r.value()))
                .toList();
        return issueWith(enterCd, activeTemplate(enterCd, DocKind.USE_CERT, actor, at), empId, purpose,
                Map.of("cert.requestedOn", requestedOn, "cert.rows", list), false, actor, at);
    }

    /**
     * 근로계약서 PDF 발급(#296). 근로계약 전자 교부({@code ContractEDeliveryService#deliver})가 같은 트랜잭션에서 부른다.
     * contract 는 {@link DocKind#LABOR_CONTRACT} 의 {@code contract.*} 치환 값.
     */
    @Transactional
    public IssueView issueLaborContract(String enterCd, long empId, Map<String, Object> contract, String actor) {
        LocalDateTime at = now();
        return issueWith(enterCd, activeTemplate(enterCd, DocKind.LABOR_CONTRACT, actor, at), empId, null, contract,
                false, actor, at);
    }

    /**
     * 연차 사용 촉진 통지문 PDF 발급·보관(#303). 통지 발송({@code AnnualLeavePromotionService})이 같은 트랜잭션에서 부른다.
     * templateId 는 회사 설정에서 고른 양식(null = 그 종류의 사용 중 양식, 없으면 기본 양식). 고른 양식이 다른 종류이거나
     * 사용 안 함이면 409(다른 양식으로 몰래 바꾸지 않는다). promo 는 {@code promo.*} 치환 값.
     */
    @Transactional
    public IssueView issueLeavePromoNotice(String enterCd, DocKind kind, Long templateId, long empId,
            Map<String, Object> promo, String actor) {
        if (kind != DocKind.LEAVE_PROMO_FIRST && kind != DocKind.LEAVE_PROMO_SECOND) {
            throw new IllegalArgumentException("연차 사용 촉진 통지문 종류가 아니에요: " + kind);
        }
        LocalDateTime at = now();
        DocumentStore.Template t;
        if (templateId == null) {
            t = activeTemplate(enterCd, kind, actor, at);
        } else {
            t = load(enterCd, templateId);
            if (kindOf(t) != kind || !t.use()) {
                throw DocumentException.conflict("설정에서 고른 " + kind.label() + " 양식을 쓸 수 없어요(종류가 다르거나 사용 안 함)."
                        + " 연차 사용 촉진 설정에서 양식을 다시 골라 주세요");
            }
        }
        return issueWith(enterCd, t, empId, null, promo, false, actor, at);
    }

    /** 그 종류의 법인 양식 목록(사용 안 함 포함). 설정 화면의 양식 선택용. */
    public List<TemplateView> templatesOf(String enterCd, DocKind kind) {
        return store.templates(enterCd).stream().filter(t -> kind.name().equals(t.kind()))
                .map(DocumentService::view).toList();
    }

    /** 발급본 PDF 원문. 다른 법인이면 빈 값. */
    public java.util.Optional<byte[]> pdfOf(String enterCd, long issueId) {
        return store.issuePdf(enterCd, issueId);
    }

    /**
     * 보관하지 않는 문서 PDF(#295 인사기록카드). 그 종류의 사용 중 양식(없으면 기본 양식을 만든다)의 오늘 버전으로
     * 문서마다 치환하고, 여러 문서는 쪽을 나눠 한 PDF 로 만든다. 발급 기록·문서 번호·PDF 를 남기지 않으므로
     * 출력 기록은 부르는 쪽이 남긴다.
     */
    @Transactional
    public byte[] renderUnstored(String enterCd, DocKind kind, List<Map<String, Object>> docs, String title,
            String actor) {
        if (docs.isEmpty()) {
            throw DocumentException.badRequest("출력할 문서가 없어요");
        }
        LocalDateTime at = now();
        DocumentStore.Template t = activeTemplate(enterCd, kind, actor, at);
        DocumentStore.Version v = currentVersion(enterCd, t.templateId(), kind, actor, at);
        Map<String, DocTemplateEngine.ImageMark> images = companyImages.of(enterCd, kind, false, at.toLocalDate());
        StringBuilder body = new StringBuilder();
        try {
            for (int i = 0; i < docs.size(); i++) {
                body.append(i == 0 ? "<div>" : "<div style=\"page-break-before: always;\">")
                        .append(DocTemplateEngine.render(v.bodyHtml(), docs.get(i), Map.of(), images)).append("</div>");
            }
        } catch (TemplateException e) {
            throw DocumentException.conflict("양식을 치환하지 못했어요: " + e.getMessage());
        }
        return pdf.render(title, body.toString());
    }

    /** 사용증명서 기재 항목 한 줄(항목 이름·값). */
    public record CertRow(String label, String value) {
    }

    /**
     * 그 종류의 사용 중 양식. 법인에 그 종류 양식이 하나도 없으면 기본 양식('기본 …', 적용시작일 1900-01-01)을 만든다.
     * 고객사가 양식을 모두 사용 안 함으로 바꿨으면 409(기본 양식을 몰래 되살리지 않는다).
     */
    private DocumentStore.Template activeTemplate(String enterCd, DocKind kind, String actor, LocalDateTime at) {
        Long id = store.activeTemplateId(enterCd, kind.name()).orElse(null);
        if (id == null) {
            store.lockEnter(enterCd);
            id = store.activeTemplateId(enterCd, kind.name()).orElse(null);
        }
        if (id == null) {
            if (store.templateOfKindExists(enterCd, kind.name())) {
                throw DocumentException.conflict(kind.label() + " 양식이 모두 사용 안 함이에요. 문서 양식 화면에서 하나를 사용으로 바꿔 주세요");
            }
            id = store.insertTemplate(enterCd, kind.name(), "기본 " + kind.label(), actor, at);
            store.insertVersion(enterCd, id, kind.defaultBody(), DEFAULT_FROM, actor, at);
        }
        return load(enterCd, id);
    }

    /**
     * 오늘 적용되는 양식 버전. 이미지 칸을 넣기 전(#371 이전) 기본 양식을 고치지 않고 쓰는 양식이면 이미지 칸이 든
     * 지금 기본 양식을 오늘부터 적용하는 새 버전으로 넣는다. 고객사가 고친 양식·지난 버전·과거 발급본은 그대로 둔다.
     */
    private DocumentStore.Version currentVersion(String enterCd, long templateId, DocKind kind, String actor,
            LocalDateTime at) {
        LocalDate today = at.toLocalDate();
        DocumentStore.Version v = versionToday(enterCd, templateId, today);
        String legacy = kind.legacyDefaultBody();
        if (legacy == null || !legacy.equals(v.bodyHtml())) {
            return v;
        }
        store.lockEnter(enterCd); // 같은 법인의 동시 발급이 새 버전을 둘 넣지 않게
        v = versionToday(enterCd, templateId, today);
        if (!legacy.equals(v.bodyHtml()) || store.versionFromExists(enterCd, templateId, today)) {
            return v;
        }
        store.insertVersion(enterCd, templateId, kind.defaultBody(), today, actor, at);
        return versionToday(enterCd, templateId, today);
    }

    private DocumentStore.Version versionToday(String enterCd, long templateId, LocalDate today) {
        return store.versionAt(enterCd, templateId, today)
                .orElseThrow(() -> DocumentException.conflict("오늘 적용되는 양식 버전이 없어요"));
    }

    private IssueView issueWith(String enterCd, DocumentStore.Template t, long empId, String rawPurpose,
            Map<String, Object> extra, boolean selfIssued, String actor, LocalDateTime at) {
        DocKind kind = kindOf(t);
        long templateId = t.templateId();
        LocalDate today = at.toLocalDate();
        DocumentStore.Version v = currentVersion(enterCd, templateId, kind, actor, at);
        DocumentStore.EmployeeFacts emp = store.employeeFacts(enterCd, empId, today)
                .orElseThrow(() -> DocumentException.notFound("사원이 없어요: " + empId));
        String purpose = rawPurpose == null || rawPurpose.isBlank() ? null : rawPurpose.strip();
        String docNo = "DOC-" + NO_DATE.format(today) + "-" + randomSuffix();
        Map<String, Object> data = data(kind, emp, docNo, today, purpose);
        data.putAll(extra);
        byte[] bytes;
        try {
            // 발급 당시 로고·직인이 PDF 에 그대로 들어가 보관된다(나중에 이미지를 바꿔도 이 발급본은 바뀌지 않음, #371).
            bytes = pdf.render(kind.label() + " " + docNo, DocTemplateEngine.render(v.bodyHtml(), data, Map.of(),
                    companyImages.of(enterCd, kind, selfIssued, today)));
        } catch (TemplateException e) {
            throw DocumentException.conflict("양식을 치환하지 못했어요: " + e.getMessage());
        }
        String sha = sha256(bytes);
        long issueId = store.insertIssue(enterCd, docNo, templateId, v.versionId(), kind.name(), emp.empId(), purpose,
                bytes, sha, actor, at);
        return view(store.issue(enterCd, issueId).orElseThrow());
    }

    /** 문서 종류별 치환 값. 새 종류를 더하면 여기에 그 종류의 값을 채운다. */
    private static Map<String, Object> data(DocKind kind, DocumentStore.EmployeeFacts emp, String docNo,
            LocalDate today, String purpose) {
        Map<String, Object> d = new HashMap<>();
        d.put("employee.name", emp.name());
        d.put("employee.empNo", emp.empNo());
        d.put("enter.name", emp.enterName());
        d.put("document.no", docNo);
        d.put("document.issueDate", today);
        d.put("document.purpose", purpose);
        switch (kind) {
            case EMPLOYMENT_CERT -> {
                d.put("employee.deptName", emp.deptName());
                d.put("employee.position", emp.position());
                d.put("employee.hireDate", emp.hireDate());
                d.put("employee.retireDate", emp.retireDate());
            }
            case CAREER_CERT -> {
                d.put("employee.deptName", emp.deptName());
                d.put("employee.position", emp.position());
                d.put("employee.jobType", emp.jobType());
                d.put("employee.hireDate", emp.hireDate());
                // 오늘 이후 퇴직 예정이거나 재직 중이면 근무 기간 끝을 '현재'로 적는다
                d.put("employee.retireDate", emp.retireDate() != null && !emp.retireDate().isAfter(today)
                        ? emp.retireDate() : "현재");
            }
            case LABOR_CONTRACT -> {
                // 계약 내용(contract.*)은 부르는 쪽이 넘긴다
            }
            case USE_CERT -> {
                // 기재 항목(cert.rows)·청구일은 부르는 쪽이 넘긴다(근로기준법 제39조 제2항: 요구한 사항만)
            }
            case LEAVE_PROMO_FIRST, LEAVE_PROMO_SECOND -> {
                // 미사용 일수·기한·지정일(promo.*)은 연차 사용 촉진 통지 발송이 넘긴다
            }
            case HR_CARD -> {
                // 발급하지 않는다(issue 에서 막음). 값은 인사기록카드 출력(HrCardService)이 채운다.
            }
            case PAYSLIP -> {
                // 발급하지 않는다(issue 에서 막음). 값은 급여 확정본에서 PaySlipService 가 채운다(renderUnstored).
            }
        }
        return d;
    }

    public List<IssueView> issues(String enterCd, Long empId) {
        return store.issues(enterCd, empId).stream().map(DocumentService::view).toList();
    }

    /** 내 발급 기록(셀프 발급과 인사 담당자 발급 모두). */
    public List<IssueView> myIssues(String enterCd, long empId) {
        // 계약서는 전용 경로에서만 교부 상태를 검사하고 첫 열람을 기록한다.
        return store.issues(enterCd, empId).stream()
                .filter(i -> !DocKind.LABOR_CONTRACT.name().equals(i.kind()))
                .map(DocumentService::view).toList();
    }

    /** 내 문서 내려받기. 다른 사원·다른 법인 문서는 404(존재 여부를 드러내지 않음). */
    public Download myDownload(String enterCd, long empId, long issueId) {
        DocumentStore.Issue issue = store.issue(enterCd, issueId)
                .filter(i -> i.empId() == empId && !DocKind.LABOR_CONTRACT.name().equals(i.kind()))
                .orElseThrow(() -> DocumentException.notFound("발급 문서가 없어요: " + issueId));
        return download(enterCd, issue);
    }

    /** 내려받기용 발급 기록과 PDF. 다른 법인이면 404. */
    public Download download(String enterCd, long issueId) {
        DocumentStore.Issue i = store.issue(enterCd, issueId)
                .orElseThrow(() -> DocumentException.notFound("발급 문서가 없어요: " + issueId));
        return download(enterCd, i);
    }

    private Download download(String enterCd, DocumentStore.Issue i) {
        return new Download(view(i), store.issuePdf(enterCd, i.issueId()).orElseThrow());
    }

    public record Download(IssueView issue, byte[] pdf) {
    }

    /** 올린 PDF 가 이 법인에서 발급한 원본 그대로인지(SHA-256 비교, 6.4). */
    public VerifyView verify(String enterCd, byte[] uploaded) {
        if (uploaded == null || uploaded.length == 0) {
            throw DocumentException.badRequest("확인할 PDF 파일을 올려 주세요");
        }
        String sha = sha256(uploaded);
        return store.issueBySha(enterCd, sha).map(i -> new VerifyView(true, sha, view(i)))
                .orElse(new VerifyView(false, sha, null));
    }

    // ---------------------------------------------------------------- 공통

    private DocumentStore.Template load(String enterCd, long templateId) {
        return store.template(enterCd, templateId)
                .orElseThrow(() -> DocumentException.notFound("문서 양식이 없어요: " + templateId));
    }

    private static DocKind kindOf(DocumentStore.Template t) {
        DocKind kind = DocKind.parse(t.kind());
        if (kind == null) {
            throw DocumentException.conflict("지원하지 않는 문서 종류예요: " + t.kind());
        }
        return kind;
    }

    private String randomSuffix() {
        StringBuilder b = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            b.append(NO_CHARS[random.nextInt(NO_CHARS.length)]);
        }
        return b.toString();
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static TemplateView view(DocumentStore.Template t) {
        DocKind k = DocKind.parse(t.kind());
        return new TemplateView(t.templateId(), t.kind(), k == null ? t.kind() : k.label(), t.name(), t.use(),
                t.updatedAt());
    }

    private static VersionView view(DocumentStore.Version v) {
        return new VersionView(v.versionId(), v.versionNo(), v.bodyHtml(), v.effectiveFrom(), v.createdBy(),
                v.createdAt());
    }

    private static IssueView view(DocumentStore.Issue i) {
        DocKind k = DocKind.parse(i.kind());
        return new IssueView(i.issueId(), i.docNo(), i.templateId(), i.versionId(), i.kind(),
                k == null ? i.kind() : k.label(), i.empId(), i.empNo(), i.empName(), i.purpose(), i.sha256(),
                i.issuedBy(), i.issuedAt());
    }
}
