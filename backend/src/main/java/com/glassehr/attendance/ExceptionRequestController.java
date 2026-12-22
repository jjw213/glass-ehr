package com.glassehr.attendance;

import com.glassehr.attendance.ExceptionRequestDtos.CancelRequest;
import com.glassehr.attendance.ExceptionRequestDtos.CodeOption;
import com.glassehr.attendance.ExceptionRequestDtos.CreateRequest;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근태 예외 신청 API(결근·지각·조퇴·외출, #285·#286). 결재 처리(승인·반려·회수)는 /api/approvals 를 쓴다.
 * <ul>
 *   <li>GET  /api/attendance/exceptions/codes — 고를 수 있는 예외 근태코드</li>
 *   <li>POST /api/attendance/exceptions — 본인 신청(사유 필수, 결재 올림)</li>
 *   <li>GET  /api/attendance/exceptions/mine — 내 신청</li>
 *   <li>POST /api/attendance/exceptions/proxy — 근태 담당자 대리 등록(같은 법인 사원, 다른 법인 404)</li>
 *   <li>GET  /api/attendance/exceptions/proxy?empId= — 근태 담당자가 보는 사원의 신청</li>
 *   <li>POST /api/attendance/exceptions/{id}/cancel — 승인된 신청의 취소 결재(본인·근태 담당자)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("attendanceExceptions")
public class ExceptionRequestController {

    private final ExceptionRequestService service;

    public ExceptionRequestController(ExceptionRequestService service) {
        this.service = service;
    }

    @RequiresPermission
    @GetMapping("/api/attendance/exceptions/codes")
    public List<CodeOption> codes(AuthUser user) {
        return service.codes(user);
    }

    @RequiresPermission
    @PostMapping("/api/attendance/exceptions")
    @ResponseStatus(HttpStatus.CREATED)
    public ExceptionView create(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/exceptions/mine")
    public List<ExceptionView> mine(AuthUser user) {
        return service.mine(user);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/attendance/exceptions/proxy")
    @ResponseStatus(HttpStatus.CREATED)
    public ExceptionView createProxy(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.createProxy(user, req);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping("/api/attendance/exceptions/proxy")
    public List<ExceptionView> ofEmployee(@RequestParam long empId, AuthUser user) {
        return service.ofEmployee(user, empId);
    }

    @RequiresPermission
    @PostMapping("/api/attendance/exceptions/{requestId}/cancel")
    public ExceptionView cancel(@PathVariable long requestId, @Valid @RequestBody CancelRequest req, AuthUser user) {
        return service.cancel(user, requestId, req);
    }
}
