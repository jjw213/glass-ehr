package com.glassehr.form;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.form.FormDtos.AvailableForm;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 신청서 양식 빌더 API(#217, docs/common-parts-design.md 4장).
 * <ul>
 *   <li>GET  /api/forms · POST /api/forms · PUT /api/forms/{id} — 양식(관리자·인사, CODE_WRITE)</li>
 *   <li>GET  /api/forms/{id}/versions · POST /api/forms/{id}/versions — 버전(만든 버전은 고치지 않음)</li>
 *   <li>GET  /api/form-requests/available — 오늘 쓸 수 있는 양식</li>
 *   <li>POST /api/form-requests — 제출(서버 검증 후 결재 올리기)</li>
 *   <li>GET  /api/form-requests/mine · /api/form-requests/{id} — 내 신청서(제출 당시 버전으로 보임)</li>
 * </ul>
 * 결재선 설정은 결재 모듈의 템플릿 API 에 신청 유형 "CUSTOM:" + 양식 키로 한다. 법인은 세션에서만 꺼낸다.
 */
@RestController
@RequiresModule(TenantModules.APPROVAL)
public class FormController {

    private final FormService service;

    public FormController(FormService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @GetMapping("/api/forms")
    public List<FormView> forms(AuthUser user) {
        return service.forms(user);
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @PostMapping("/api/forms")
    @ResponseStatus(HttpStatus.CREATED)
    public FormView create(@RequestBody CreateFormRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @PutMapping("/api/forms/{formId}")
    public FormView update(@PathVariable long formId, @RequestBody UpdateFormRequest req, AuthUser user) {
        return service.update(user, formId, req);
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @GetMapping("/api/forms/{formId}/versions")
    public List<VersionView> versions(@PathVariable long formId, AuthUser user) {
        return service.versions(user, formId);
    }

    @RequiresPermission(Permission.CODE_WRITE)
    @PostMapping("/api/forms/{formId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public VersionView createVersion(@PathVariable long formId, @RequestBody CreateVersionRequest req,
            AuthUser user) {
        return service.createVersion(user, formId, req);
    }

    @RequiresPermission
    @GetMapping("/api/form-requests/available")
    public List<AvailableForm> available(AuthUser user) {
        return service.available(user);
    }

    @RequiresPermission
    @PostMapping("/api/form-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public RequestDetail submit(@RequestBody SubmitRequest req, AuthUser user) {
        return service.submit(user, req);
    }

    @RequiresPermission
    @GetMapping("/api/form-requests/mine")
    public List<RequestSummary> mine(AuthUser user) {
        return service.mine(user);
    }

    @RequiresPermission
    @GetMapping("/api/form-requests/{requestId}")
    public RequestDetail get(@PathVariable long requestId, AuthUser user) {
        return service.get(user, requestId);
    }
}
