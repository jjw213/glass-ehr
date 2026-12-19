package com.glassehr.attendance;

import com.glassehr.attendance.CorrectionDtos.CorrectionView;
import com.glassehr.attendance.CorrectionDtos.CreateRequest;
import com.glassehr.attendance.CorrectionDtos.DirectRequest;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근태 정정 API(#32). 결재 처리(승인·반려·회수)는 /api/approvals 를 쓴다.
 * <ul>
 *   <li>POST /api/attendance/corrections — 본인 정정 요청(사유 필수, 결재 올림)</li>
 *   <li>POST /api/attendance/corrections/direct — 인사담당 직권 정정(결재 없이 반영, 이력에 남김)</li>
 *   <li>GET  /api/attendance/corrections?empId&amp;from&amp;to — 정정 이력(본인 또는 전체 조회 권한)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen({"attendanceStatus", "attendanceClosing"}) // 본인 근태 확인(근태 현황)·마감 전 직권 정정(근태 마감), #249
public class CorrectionController {

    private final CorrectionService service;

    public CorrectionController(CorrectionService service) {
        this.service = service;
    }

    @RequiresPermission
    @PostMapping("/api/attendance/corrections")
    @ResponseStatus(HttpStatus.CREATED)
    public CorrectionView request(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.request(user, req);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/attendance/corrections/direct")
    @ResponseStatus(HttpStatus.CREATED)
    public CorrectionView direct(@Valid @RequestBody DirectRequest req, AuthUser user) {
        return service.direct(user, req);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/corrections")
    public List<CorrectionView> history(@RequestParam long empId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, AuthUser user) {
        return service.history(user, empId, from, to);
    }
}
