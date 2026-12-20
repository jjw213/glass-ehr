package com.glassehr.attendance;

import com.glassehr.attendance.LeaveDtos.BalanceView;
import com.glassehr.attendance.LeaveDtos.CreateRequest;
import com.glassehr.attendance.LeaveDtos.LeaveView;
import com.glassehr.attendance.LeaveDtos.TeamView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 휴가 신청 API(#34). 결재 처리(승인·반려·회수)는 /api/approvals 를 쓴다.
 * <ul>
 *   <li>POST /api/attendance/leaves — 본인 휴가 신청(결재 올림)</li>
 *   <li>GET  /api/attendance/leaves?empId&amp;from&amp;to — 개인 휴가 캘린더(본인 또는 전체 조회 권한)</li>
 *   <li>GET  /api/attendance/leaves/balance?empId — 잔여 조회</li>
 *   <li>GET  /api/attendance/leaves/team?deptId&amp;from&amp;to — 팀 휴가 현황(본인 부서·관리 부서·전체 조회 권한)</li>
 *   <li>GET  /api/attendance/leaves/{id}/proof — 증빙 내려받기(신청자·결재자·전체 조회 권한)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("leaves")
public class LeaveController {

    private final LeaveService service;

    public LeaveController(LeaveService service) {
        this.service = service;
    }

    @RequiresPermission
    @PostMapping("/api/attendance/leaves")
    @ResponseStatus(HttpStatus.CREATED)
    public LeaveView request(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.request(user, req);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/leaves")
    public List<LeaveView> list(@RequestParam long empId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, AuthUser user) {
        return service.list(user, empId, from, to);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/leaves/balance")
    public BalanceView balance(@RequestParam long empId, AuthUser user) {
        return service.balance(user, empId);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/leaves/team")
    public TeamView team(@RequestParam(required = false) Long deptId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, AuthUser user) {
        return service.team(user, deptId, from, to);
    }

    // 결재 문서 상세(전자결재)의 증빙 링크도 쓴다(설계 5.1 여러 화면 API, #249).
    @RequiresPermission
    @Screen({"leaves", "approvals"})
    @GetMapping("/api/attendance/leaves/{requestId}/proof")
    public ResponseEntity<byte[]> proof(@PathVariable long requestId, AuthUser user) {
        LeaveRequest r = service.proofOf(user, requestId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(r.getProofContentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(r.getProofFileName(), StandardCharsets.UTF_8).build().toString())
                .body(r.getProofContent());
    }
}
