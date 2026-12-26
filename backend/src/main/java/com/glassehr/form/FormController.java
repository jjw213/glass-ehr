package com.glassehr.form;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.form.FormDtos.AvailableForm;
import com.glassehr.form.FormDtos.ChecksRequest;
import com.glassehr.form.FormDtos.CreateFormRequest;
import com.glassehr.form.FormDtos.CreateVersionRequest;
import com.glassehr.form.FormDtos.FormView;
import com.glassehr.form.FormDtos.RequestDetail;
import com.glassehr.form.FormDtos.RequestSummary;
import com.glassehr.form.FormDtos.SubmitRequest;
import com.glassehr.form.FormDtos.UpdateFormRequest;
import com.glassehr.form.FormDtos.VersionView;
import com.glassehr.tenant.TenantModules;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 신청서 양식 빌더 API(#217, docs/common-parts-design.md 4장).
 * <ul>
 *   <li>GET  /api/forms · POST /api/forms · PUT /api/forms/{id} — 양식(신청서 양식 관리 화면)</li>
 *   <li>DELETE /api/forms/{id} — 신청서 없는 양식만 삭제, GET /api/forms/{id}/usages — 사용처(#223)</li>
 *   <li>GET  /api/forms/{id}/versions · POST /api/forms/{id}/versions — 버전(만든 버전은 고치지 않음)</li>
 *   <li>GET  /api/forms/pay-items — 급여 연계 항목, GET /api/forms/{id}/requests · POST .../requests/{rid}/cancel —
 *       신청서 목록과 승인 후 취소(#298)</li>
 *   <li>GET  /api/form-requests/available — 오늘 쓸 수 있는 양식</li>
 *   <li>POST /api/form-requests — 제출(서버 검증 후 결재 올리기)</li>
 *   <li>GET  /api/form-requests/mine · /api/form-requests/{id} — 내 신청서(제출 당시 버전으로 보임)</li>
 * </ul>
 * 화면 권한(#250, docs/menu-permission-design.md 4장): 양식·버전·사용처는 신청서 양식 관리(forms) 화면의 조회·저장·삭제 —
 * 이전 작업 권한 CODE_WRITE 를 화면 권한으로 옮겼다(초기값이 CODE_WRITE 보유 역할에 같은 저장·삭제를 준다). 신청서는 formRequests.
 * 결재선 설정은 결재 모듈의 템플릿 API 에 신청 유형 "CUSTOM:" + 양식 키로 한다. 법인은 세션에서만 꺼낸다.
 */
@RestController
@RequiresModule(TenantModules.APPROVAL)
@Screen("forms")
public class FormController {

    private final FormService service;
    private final FormPayrollLinkService payrollLink;

    public FormController(FormService service, FormPayrollLinkService payrollLink) {
        this.service = service;
        this.payrollLink = payrollLink;
    }

    @RequiresPermission
    @GetMapping("/api/forms")
    public List<FormView> forms(AuthUser user) {
        return service.forms(user);
    }

    @RequiresPermission
    @PostMapping("/api/forms")
    @ResponseStatus(HttpStatus.CREATED)
    public FormView create(@RequestBody CreateFormRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission
    @PutMapping("/api/forms/{formId}")
    public FormView update(@PathVariable long formId, @RequestBody UpdateFormRequest req, AuthUser user) {
        return service.update(user, formId, req);
    }

    /** 신청서가 없는 양식만 삭제(204), 쓰인 양식은 409 + 사용처 건수(#223). */
    @RequiresPermission
    @DeleteMapping("/api/forms/{formId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long formId, AuthUser user) {
        service.delete(user, formId);
    }

    /** table 이 없으면 테이블별 건수, 있으면 그 테이블의 행 목록(EMP_READ_ALL 필요). 공통코드 사용처와 같은 모양. */
    @RequiresPermission
    @GetMapping("/api/forms/{formId}/usages")
    public Object usages(@PathVariable long formId, @RequestParam(name = "table", required = false) String table,
            @RequestParam(name = "page", defaultValue = "0") int page, AuthUser user) {
        if (table == null || table.isBlank()) {
            return service.usages(user, formId);
        }
        return service.usageRows(user, formId, table, page);
    }

    @RequiresPermission
    @GetMapping("/api/forms/{formId}/versions")
    public List<VersionView> versions(@PathVariable long formId, AuthUser user) {
        return service.versions(user, formId);
    }

    @RequiresPermission
    @PostMapping("/api/forms/{formId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public VersionView createVersion(@PathVariable long formId, @RequestBody CreateVersionRequest req,
            AuthUser user) {
        return service.createVersion(user, formId, req);
    }

    /** 급여 연계에서 고를 급여항목(오늘 적용 버전, #298). */
    @RequiresPermission
    @GetMapping("/api/forms/pay-items")
    public List<FormPayrollLinkService.PayItemOption> payItems(AuthUser user) {
        return payrollLink.payItems(user);
    }

    /** 양식 하나의 신청서(최근 200건, 승인 후 취소용, #298). */
    @RequiresPermission
    @GetMapping("/api/forms/{formId}/requests")
    public List<FormPayrollLinkService.ManagedRequest> requests(@PathVariable long formId, AuthUser user) {
        return payrollLink.requests(user, formId);
    }

    /** 승인 후 취소(#298): 원장 줄 취소 또는 다음 열린 급여 월에 반대 금액 정산 줄. */
    @RequiresPermission
    @BlockedDuringSupport
    @Screen(value = "forms", action = ScreenAction.WRITE)
    @PostMapping("/api/forms/{formId}/requests/{requestId}/cancel")
    public FormPayrollLinkService.ManagedRequest cancel(@PathVariable long formId, @PathVariable long requestId,
            @RequestBody FormPayrollLinkService.CancelRequest req, AuthUser user) {
        return payrollLink.cancel(user, formId, requestId, req);
    }

    @RequiresPermission
    @Screen("formRequests")
    @GetMapping("/api/form-requests/available")
    public List<AvailableForm> available(AuthUser user) {
        return service.available(user);
    }

    @RequiresPermission
    @Screen("formRequests")
    @PostMapping("/api/form-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public RequestDetail submit(@RequestBody SubmitRequest req, AuthUser user) {
        return service.submit(user, req);
    }

    @RequiresPermission
    @Screen("formRequests")
    @GetMapping("/api/form-requests/mine")
    public List<RequestSummary> mine(AuthUser user) {
        return service.mine(user);
    }

    @RequiresPermission
    @Screen("formRequests")
    @GetMapping("/api/form-requests/{requestId}")
    public RequestDetail get(@PathVariable long requestId, AuthUser user) {
        return service.get(user, requestId);
    }

    /**
     * 결재자 확인 칸 체크(#294). 결재 처리와 같은 결재자 행위라 전자결재(approvals) 저장 권한이고, 지원 전환 중에는 막는다.
     * 지금 결재 차례가 아니면 403, 결재에 관계없거나 다른 법인 신청서면 404.
     */
    @RequiresPermission
    @BlockedDuringSupport
    @Screen(value = "approvals", action = ScreenAction.WRITE)
    @PutMapping("/api/form-requests/{requestId}/checks")
    public RequestDetail check(@PathVariable long requestId, @RequestBody ChecksRequest req, AuthUser user) {
        return service.check(user, requestId, req);
    }
}
