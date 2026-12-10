package com.glassehr.document;

import com.glassehr.document.DocTemplateEngine.FieldSpec;
import com.glassehr.document.DocTemplateEngine.TemplateException;
import com.glassehr.document.DocumentDtos.IssueRequest;
import com.glassehr.document.DocumentDtos.IssueView;
import com.glassehr.document.DocumentDtos.KindView;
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

    private final DocumentStore store;
    private final DocPdfRenderer pdf;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public DocumentService(DocumentStore store, DocPdfRenderer pdf) {
        this(store, pdf, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    DocumentService(DocumentStore store, DocPdfRenderer pdf, Clock clock) {
        this.store = store;
        this.pdf = pdf;
        this.clock = clock;
    }

    public List<KindView> kinds() {
        return DocKind.all().stream().map(k -> {
            FieldSpec s = k.spec();
            Map<String, List<String>> lists = new HashMap<>();
            s.lists().forEach((path, items) -> lists.put(path, List.copyOf(new TreeSet<>(items))));
            return new KindView(k.name(), k.label(), List.copyOf(new TreeSet<>(s.fields())), lists,
                    List.copyOf(new TreeSet<>(s.required())), List.copyOf(new TreeSet<>(s.signSlots())));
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
        DocKind kind = kindOf(t);
        LocalDateTime at = now();
        LocalDate today = at.toLocalDate();
        DocumentStore.Version v = store.versionAt(enterCd, templateId, today)
                .orElseThrow(() -> DocumentException.conflict("오늘 적용되는 양식 버전이 없어요"));
        DocumentStore.EmployeeFacts emp = store.employeeFacts(enterCd, req.empId(), today)
                .orElseThrow(() -> DocumentException.notFound("사원이 없어요: " + req.empId()));
        String purpose = req.purpose() == null || req.purpose().isBlank() ? null : req.purpose().strip();
        String docNo = "DOC-" + NO_DATE.format(today) + "-" + randomSuffix();
        Map<String, Object> data = data(kind, emp, docNo, today, purpose);
        byte[] bytes;
        try {
            bytes = pdf.render(kind.label() + " " + docNo, DocTemplateEngine.render(v.bodyHtml(), data, Map.of()));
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
        switch (kind) {
            case EMPLOYMENT_CERT -> {
                d.put("employee.name", emp.name());
                d.put("employee.empNo", emp.empNo());
                d.put("employee.deptName", emp.deptName());
                d.put("employee.hireDate", emp.hireDate());
                d.put("employee.retireDate", emp.retireDate());
                d.put("enter.name", emp.enterName());
                d.put("document.no", docNo);
                d.put("document.issueDate", today);
                d.put("document.purpose", purpose);
            }
        }
        return d;
    }

    public List<IssueView> issues(String enterCd, Long empId) {
        return store.issues(enterCd, empId).stream().map(DocumentService::view).toList();
    }

    /** 내려받기용 발급 기록과 PDF. 다른 법인이면 404. */
    public Download download(String enterCd, long issueId) {
        DocumentStore.Issue i = store.issue(enterCd, issueId)
                .orElseThrow(() -> DocumentException.notFound("발급 문서가 없어요: " + issueId));
        return new Download(view(i), store.issuePdf(enterCd, issueId).orElseThrow());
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

    static String sha256(byte[] bytes) {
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
