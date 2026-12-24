package com.glassehr.document;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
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
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 문서 양식 엔진 API(#221, docs/common-parts-design.md 6장). 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET /api/document-kinds — 문서 종류·쓸 수 있는 필드·필수 필드·서명 칸</li>
 *   <li>GET·POST /api/document-templates, PUT /api/document-templates/{id} — 양식(이름·사용 여부)</li>
 *   <li>GET·POST /api/document-templates/{id}/versions — 양식 버전(HTML 본문·적용시작일). 저장 때 필드·필수·안전 검사</li>
 *   <li>POST /api/document-templates/{id}/issues — 발급(PDF·문서 번호·SHA-256 보관)</li>
 *   <li>GET /api/document-issues?empId= — 발급 기록, GET /api/document-issues/{id}/pdf — 내려받기(개인정보 조회 로그)</li>
 *   <li>POST /api/document-issues/verify — 올린 PDF 진위 확인(SHA-256)</li>
 *   <li>POST·GET /api/document-issues/mine, GET /api/document-issues/mine/{id}/pdf — 사원 셀프 발급(재직·경력증명서,
 *       용도 선택)·내 발급 기록·내려받기(#222). 로그인한 사원 본인 것만.</li>
 * </ul>
 * 권한: 양식 관리 CODE_WRITE(신청서 양식과 같음), 발급 EMP_WRITE(사용증명서 발급과 같음), 조회·내려받기·진위 확인 EMP_READ_ALL.
 */
@RestController
@RequiresModule(TenantModules.HR)
// 증명서 발급 화면. 발급·발급 기록·PDF 는 퇴직 처리의 사용증명서에서도 쓴다(#252).
@Screen("certificates")
public class DocumentController {

    private final DocumentService service;
    private final PrivacyAccessLogger privacyLog;

    public DocumentController(DocumentService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @GetMapping("/api/document-kinds")
    public List<KindView> kinds() {
        return service.kinds();
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @GetMapping("/api/document-templates")
    public List<TemplateView> templates(AuthUser user) {
        return service.templates(user.enterCd());
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @PostMapping("/api/document-templates")
    @ResponseStatus(HttpStatus.CREATED)
    public TemplateView create(@Valid @RequestBody TemplateCreateRequest req, AuthUser user) {
        return service.createTemplate(user.enterCd(), req, user.loginId());
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @PutMapping("/api/document-templates/{templateId}")
    public TemplateView update(@PathVariable long templateId, @Valid @RequestBody TemplateUpdateRequest req,
            AuthUser user) {
        return service.updateTemplate(user.enterCd(), templateId, req, user.loginId());
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @GetMapping("/api/document-templates/{templateId}/versions")
    public List<VersionView> versions(@PathVariable long templateId, AuthUser user) {
        return service.versions(user.enterCd(), templateId);
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @PostMapping("/api/document-templates/{templateId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public VersionView createVersion(@PathVariable long templateId, @Valid @RequestBody VersionRequest req,
            AuthUser user) {
        return service.createVersion(user.enterCd(), templateId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen({"certificates", "retirements"})
    @PostMapping("/api/document-templates/{templateId}/issues")
    @ResponseStatus(HttpStatus.CREATED)
    public IssueView issue(@PathVariable long templateId, @Valid @RequestBody IssueRequest req, AuthUser user) {
        return service.issue(user.enterCd(), templateId, req, user.loginId());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"certificates", "retirements"})
    @GetMapping("/api/document-issues")
    public List<IssueView> issues(@RequestParam(required = false) Long empId, AuthUser user) {
        return service.issues(user.enterCd(), empId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_PERSONAL, action = PrivacyAccessLog.Action.DOWNLOAD)
    @Screen({"certificates", "retirements"})
    @GetMapping("/api/document-issues/{issueId}/pdf")
    public ResponseEntity<byte[]> download(@PathVariable long issueId, AuthUser user, HttpServletRequest http) {
        DocumentService.Download d;
        try {
            d = service.download(user.enterCd(), issueId);
        } catch (DocumentException e) {
            privacyLog.log(user, null, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                    PrivacyAccessLog.Result.NOT_FOUND, http.getRequestURI());
            throw e;
        }
        privacyLog.log(user, d.issue().empId(), PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return pdf(d);
    }

    // ---------------------------------------------------------------- 사원 셀프 발급(#222)

    /** 내 재직·경력증명서 신청 → 바로 발급. 사원은 세션 계정에 연결된 사원(요청으로 받지 않는다). */
    @RequiresPermission
    @PostMapping("/api/document-issues/mine")
    @ResponseStatus(HttpStatus.CREATED)
    public IssueView selfIssue(@Valid @RequestBody SelfIssueRequest req, AuthUser user) {
        return service.selfIssue(user.enterCd(), requireEmp(user), req, user.loginId());
    }

    @RequiresPermission
    @GetMapping("/api/document-issues/mine")
    public List<IssueView> myIssues(AuthUser user) {
        return service.myIssues(user.enterCd(), requireEmp(user));
    }

    /** 내 문서 내려받기. 다른 사원 문서는 404. 본인 조회도 개인정보 조회 로그를 남긴다(6.3). */
    @RequiresPermission
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_PERSONAL, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/api/document-issues/mine/{issueId}/pdf")
    public ResponseEntity<byte[]> myDownload(@PathVariable long issueId, AuthUser user, HttpServletRequest http) {
        long empId = requireEmp(user);
        DocumentService.Download d;
        try {
            d = service.myDownload(user.enterCd(), empId, issueId);
        } catch (DocumentException e) {
            privacyLog.log(user, null, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                    PrivacyAccessLog.Result.NOT_FOUND, http.getRequestURI());
            throw e;
        }
        privacyLog.log(user, empId, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return pdf(d);
    }

    private static long requireEmp(AuthUser user) {
        if (user.empId() == null) {
            throw new DocumentException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 증명서를 발급받을 수 있어요");
        }
        return user.empId();
    }

    private static ResponseEntity<byte[]> pdf(DocumentService.Download d) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(d.issue().docNo() + ".pdf").build().toString())
                .cacheControl(CacheControl.noStore())
                .body(d.pdf());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @PostMapping(value = "/api/document-issues/verify", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @com.glassehr.auth.ReadOnlyQuery
    public VerifyView verify(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return service.verify(user.enterCd(), file.getBytes());
    }
}
