package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveSyncResultService.AnnualLedgerView;
import com.glassehr.attendance.AnnualLeaveSyncResultService.SyncResultPage;
import com.glassehr.attendance.AnnualLeaveSyncResultService.SyncResultView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 법정 연차 원장 조회·반영 결과 API(#346). 법인은 세션에서만 꺼낸다. 모두 LEAVE_GRANT_MANAGE.
 * <ul>
 *   <li>GET /api/attendance/annual-leave-ledger/sync-results?status=&amp;page=&amp;size= — 반영 결과 목록
 *       (기본 status=ISSUES: 보류·불일치·실패)</li>
 *   <li>GET /api/attendance/annual-leave-ledger/{empId} — 한 사원의 원장 행과 발생분별 잔여, 마지막 반영 결과</li>
 *   <li>POST /api/attendance/annual-leave-ledger/{empId}/sync — 한 사원 다시 반영 후 결과</li>
 * </ul>
 * 연차 일수를 손으로 고치는 API 는 없다(원장은 추가만 한다).
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/annual-leave-ledger")
@Screen("leaveGrants") // 근태관리 > 휴가 부여 관리(#343)
public class AnnualLeaveLedgerController {

    private final AnnualLeaveSyncResultService service;

    public AnnualLeaveLedgerController(AnnualLeaveSyncResultService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @GetMapping("/sync-results")
    public SyncResultPage results(@RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size, AuthUser user) {
        return service.results(user, status, page, size);
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @GetMapping("/{empId}")
    public AnnualLedgerView ledger(@PathVariable long empId, AuthUser user) {
        return service.ledger(user, empId);
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @PostMapping("/{empId}/sync")
    public SyncResultView resync(@PathVariable long empId, AuthUser user) {
        return service.resync(user, empId);
    }
}
