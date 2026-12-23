package com.glassehr.attendance;

import com.glassehr.attendance.WorkSummaryBatchService.SettingRequest;
import com.glassehr.attendance.WorkSummaryBatchService.View;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근무 집계 자동 배치 설정 API(#313). 근태 실적 기준 화면과 같은 권한(ATTENDANCE_RECORD_POLICY_ADMIN). 법인은 세션에서만.
 * <ul>
 *   <li>GET /api/attendance/work-summary-batch — 설정(없으면 기본값 켜짐·03:00)과 최근 실행 기록 20건</li>
 *   <li>PUT /api/attendance/work-summary-batch — 설정 저장(본문 enabled·times)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/work-summary-batch")
@Screen("attendanceRecordPolicies")
public class WorkSummaryBatchController {

    private final WorkSummaryBatchService service;

    public WorkSummaryBatchController(WorkSummaryBatchService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @GetMapping
    public View view(AuthUser user) {
        return service.view(user.enterCd());
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PutMapping
    public View save(@RequestBody SettingRequest req, AuthUser user) {
        return service.save(user, req);
    }
}
