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
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 휴가 발생 규칙·회사 휴가 원장 API(#160). 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET·POST /api/attendance/leave-grant-rules, PUT /{ruleId} — 규칙 목록·추가·수정(LEAVE_GRANT_MANAGE)</li>
 *   <li>DELETE /api/attendance/leave-grant-rules/{ruleId} — 원장에 쓰이지 않은 규칙만 삭제, GET /{ruleId}/usages — 사용처(#223)</li>
 *   <li>POST /api/attendance/leave-ledger/grants — 수동 부여, POST .../grants/import — CSV 일괄 부여,
 *       POST .../grants/{grantId}/adjust — 조정(LEAVE_GRANT_MANAGE)</li>
 *   <li>GET /api/attendance/leave-ledger?empId= — 원장(관리자 또는 본인)</li>
 *   <li>GET /api/attendance/leave-ledger/summary — 직원별 부여·사용·잔여·결재 중 목록(#344, LEAVE_GRANT_MANAGE)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance")
@Screen("leaveGrants") // 근태관리 > 휴가 부여 관리(#343). 관리는 LEAVE_GRANT_MANAGE 그대로
public class LeaveGrantController {

    private final LeaveGrantService service;
    private final LeaveLedgerSummaryService summary;

    public LeaveGrantController(LeaveGrantService service, LeaveLedgerSummaryService summary) {
        this.service = service;
        this.summary = summary;
    }

    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @GetMapping("/leave-ledger/summary")
    public LeaveLedgerSummaryService.SummaryPage ledgerSummary(@RequestParam(required = false) String leaveTypeCode,
            @RequestParam(required = false) Long deptId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size, AuthUser user) {
        return summary.summary(user, new LeaveLedgerSummaryService.SummaryQuery(leaveTypeCode, deptId, status, q,
                page, size));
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

    /** 원장에 쓰이지 않은 규칙만 삭제(204), 쓰인 규칙은 409 + 사용처 건수(#223). */
    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @DeleteMapping("/leave-grant-rules/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long ruleId, AuthUser user) {
        service.deleteRule(user, ruleId);
    }

    /** table 이 없으면 테이블별 건수, 있으면 그 테이블의 행 목록(EMP_READ_ALL 필요). 공통코드 사용처와 같은 모양. */
    @RequiresPermission(Permission.LEAVE_GRANT_MANAGE)
    @GetMapping("/leave-grant-rules/{ruleId}/usages")
    public Object usages(@PathVariable long ruleId, @RequestParam(name = "table", required = false) String table,
            @RequestParam(name = "page", defaultValue = "0") int page, AuthUser user) {
        if (table == null || table.isBlank()) {
            return service.ruleUsages(user, ruleId);
        }
        return service.ruleUsageRows(user, ruleId, table, page);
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
    @Screen({"leaveGrants", "leaves"}) // 본인 원장은 휴가 신청 화면에서도 읽는다
    @GetMapping("/leave-ledger")
    public LedgerView ledger(@RequestParam long empId, AuthUser user) {
        return service.ledger(user, empId);
    }
}
