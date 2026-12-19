package com.glassehr.attendance;

import com.glassehr.attendance.ExceptionRequestDtos.CreateRequest;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근태 예외 신청 API(결근·지각·조퇴, #285). 결재 처리(승인·반려·회수)는 /api/approvals 를 쓴다.
 * <ul>
 *   <li>POST /api/attendance/exceptions — 본인 신청(사유 필수, 결재 올림)</li>
 *   <li>GET  /api/attendance/exceptions/mine — 내 신청</li>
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
}
