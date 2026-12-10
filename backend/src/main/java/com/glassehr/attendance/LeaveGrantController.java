package com.glassehr.attendance;

import com.glassehr.attendance.LeaveGrantService.AdjustRequest;
import com.glassehr.attendance.LeaveGrantService.EntryView;
import com.glassehr.attendance.LeaveGrantService.GrantRequest;
import com.glassehr.attendance.LeaveGrantService.ImportResult;
import com.glassehr.attendance.LeaveGrantService.LedgerView;
import com.glassehr.attendance.LeaveGrantService.RuleRequest;
import com.glassehr.attendance.LeaveGrantService.RuleView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.tenant.TenantModules;
import java.io.IOException;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 휴가 발생 규칙·회사 휴가 원장 API(#160). 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET·POST /api/attendance/leave-grant-rules, PUT /{ruleId} — 규칙 목록·추가·수정(LEAVE_GRANT_MANAGE)</li>
 *   <li>POST /api/attendance/leave-ledger/grants — 수동 부여, POST .../grants/import — CSV 일괄 부여,
 *       POST .../grants/{grantId}/adjust — 조정(LEAVE_GRANT_MANAGE)</li>
 *   <li>GET /api/attendance/leave-ledger?empId= — 원장(관리자 또는 본인)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance")
public class LeaveGrantController {

    private final LeaveGrantService service;

    public LeaveGrantController(LeaveGrantService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @GetMapping("/leave-grant-rules")
    public List<RuleView> rules(AuthUser user) {
        return service.rules(user.enterCd());
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @PostMapping("/leave-grant-rules")
    public RuleView create(@RequestBody RuleRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @PutMapping("/leave-grant-rules/{ruleId}")
    public RuleView update(@PathVariable long ruleId, @RequestBody RuleRequest req, AuthUser user) {
        return service.update(user, ruleId, req);
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @PostMapping("/leave-ledger/grants")
    public EntryView grant(@RequestBody GrantRequest req, AuthUser user) {
        return service.grant(user, req);
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @PostMapping("/leave-ledger/grants/import")
    public ImportResult importGrants(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return service.importGrants(user, file.getBytes());
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @PostMapping("/leave-ledger/grants/{grantId}/adjust")
    public EntryView adjust(@PathVariable long grantId, @RequestBody AdjustRequest req, AuthUser user) {
        return service.adjust(user, grantId, req);
    }

    @RequiresPermission
    @GetMapping("/leave-ledger")
    public LedgerView ledger(@RequestParam long empId, AuthUser user) {
        return service.ledger(user, empId);
    }
}
