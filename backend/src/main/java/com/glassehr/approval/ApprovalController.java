package com.glassehr.approval;

import com.glassehr.approval.ApprovalDtos.ActionRequest;
import com.glassehr.approval.ApprovalDtos.DocDetail;
import com.glassehr.approval.ApprovalDtos.DocSummary;
import com.glassehr.approval.ApprovalDtos.RequestTypeView;
import com.glassehr.approval.ApprovalDtos.TemplateRequest;
import com.glassehr.approval.ApprovalDtos.TemplateView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 공통 결재 API(#30).
 * <ul>
 *   <li>GET  /api/approvals/request-types — 결재 신청 유형</li>
 *   <li>GET  /api/approvals/inbox — 결재함(지금 내 차례)</li>
 *   <li>GET  /api/approvals/processed — 내가 처리한 문서</li>
 *   <li>GET  /api/approvals/mine — 내가 올린 문서</li>
 *   <li>GET  /api/approvals/{id} — 상세(단계·처리 이력)</li>
 *   <li>POST /api/approvals/{id}/approve · /reject · /withdraw</li>
 *   <li>GET  /api/approvals/templates?requestType= · POST /api/approvals/templates — 결재선 설정</li>
 * </ul>
 * 결재 처리·조회는 차례·본인 여부를 서비스가 문서 스냅샷으로 검사한다. 결재 올리기는 각 모듈 신청 API 가 한다.
 * 화면 권한(#250, docs/menu-permission-design.md 5.1): 결재 문서는 전자결재(approvals) — 승인·반려·회수는 상태 변경이라 저장(3.4).
 * 결재함(내 차례)은 홈 카드·배지도 쓰므로 home 도 나열한다. 결재선 설정은 신청서 양식 관리(forms) 화면에서 하므로
 * 이전 작업 권한 CODE_WRITE 를 forms 화면 조회·저장으로 옮겼다(설계 4장).
 */
@RestController
@RequiresModule(TenantModules.APPROVAL)
@RequestMapping("/api/approvals")
@Screen("approvals")
public class ApprovalController {

    private final ApprovalService service;
    private final ApprovalTemplateService templateService;

    public ApprovalController(ApprovalService service, ApprovalTemplateService templateService) {
        this.service = service;
        this.templateService = templateService;
    }

    @RequiresPermission
    @GetMapping("/request-types")
    @Screen({"approvals", "forms"})
    public List<RequestTypeView> requestTypes(AuthUser user) {
        return service.requestTypes(user.tenantId(), user.enterCd());
    }

    @RequiresPermission
    @Screen({"approvals", "home"})
    @GetMapping("/inbox")
    public List<DocSummary> inbox(AuthUser user) {
        return service.inbox(user);
    }

    @RequiresPermission
    @GetMapping("/processed")
    public List<DocSummary> processed(AuthUser user) {
        return service.processed(user);
    }

    @RequiresPermission
    @GetMapping("/mine")
    public List<DocSummary> mine(AuthUser user) {
        return service.mine(user);
    }

    @RequiresPermission
    @GetMapping("/{id}")
    public DocDetail get(@PathVariable long id, AuthUser user) {
        return service.get(id, user);
    }

    // 결재 승인·반려·회수는 대상자 본인의 결재 의사라 지원 전환 중 막는다(#197, docs/support-login-design.md 3.1).
    @RequiresPermission
    @BlockedDuringSupport
    @Screen(value = "approvals", action = ScreenAction.WRITE)
    @PostMapping("/{id}/approve")
    public DocDetail approve(@PathVariable long id, @Valid @RequestBody(required = false) ActionRequest req,
            AuthUser user) {
        return service.approve(id, user, req == null ? null : req.comment());
    }

    @RequiresPermission
    @BlockedDuringSupport
    @Screen(value = "approvals", action = ScreenAction.WRITE)
    @PostMapping("/{id}/reject")
    public DocDetail reject(@PathVariable long id, @Valid @RequestBody ActionRequest req, AuthUser user) {
        return service.reject(id, user, req.comment());
    }

    @RequiresPermission
    @BlockedDuringSupport
    @Screen(value = "approvals", action = ScreenAction.WRITE)
    @PostMapping("/{id}/withdraw")
    public DocDetail withdraw(@PathVariable long id, AuthUser user) {
        return service.withdraw(id, user);
    }

    @RequiresPermission
    @Screen("forms")
    @GetMapping("/templates")
    public List<TemplateView> templates(@RequestParam String requestType, AuthUser user) {
        return templateService.list(user.enterCd(), requestType);
    }

    @RequiresPermission
    @Screen("forms")
    @PostMapping("/templates")
    @ResponseStatus(HttpStatus.CREATED)
    public TemplateView createTemplate(@Valid @RequestBody TemplateRequest req, AuthUser user) {
        return templateService.create(req, user);
    }
}
