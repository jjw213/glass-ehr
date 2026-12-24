package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceTypeRequestDtos.CancelRequest;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CodeOption;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CreateRequest;
import com.glassehr.attendance.AttendanceTypeRequestDtos.TypeRequestView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
 * 근태 구분 신청 API(출장·외근·재택·교육 등, #374). 근태 예외 신청 화면(attendanceExceptions)에 묶는다.
 * 결재 처리(승인·반려·회수)는 /api/approvals 를 쓴다.
 * <ul>
 *   <li>GET  /api/attendance/type-requests/codes — 고를 수 있는 근태 구분(결재 필요 코드만)</li>
 *   <li>POST /api/attendance/type-requests — 본인 신청(결재 올림)</li>
 *   <li>GET  /api/attendance/type-requests/mine — 내 신청</li>
 *   <li>POST /api/attendance/type-requests/proxy — 근태 담당자 대리 등록</li>
 *   <li>GET  /api/attendance/type-requests/proxy?empId= — 근태 담당자가 보는 사원의 신청</li>
 *   <li>POST /api/attendance/type-requests/{id}/cancel — 승인된 신청의 취소 결재</li>
 *   <li>GET  /api/attendance/type-requests/{id}/proof — 증빙 내려받기</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("attendanceExceptions")
public class AttendanceTypeRequestController {

    private final AttendanceTypeRequestService service;

    public AttendanceTypeRequestController(AttendanceTypeRequestService service) {
        this.service = service;
    }

    @RequiresPermission
    @GetMapping("/api/attendance/type-requests/codes")
    public List<CodeOption> codes(AuthUser user) {
        return service.codes(user);
    }

    @RequiresPermission
    @PostMapping("/api/attendance/type-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public TypeRequestView create(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/type-requests/mine")
    public List<TypeRequestView> mine(AuthUser user) {
        return service.mine(user);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/attendance/type-requests/proxy")
    @ResponseStatus(HttpStatus.CREATED)
    public TypeRequestView createProxy(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.createProxy(user, req);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping("/api/attendance/type-requests/proxy")
    public List<TypeRequestView> ofEmployee(@RequestParam long empId, AuthUser user) {
        return service.ofEmployee(user, empId);
    }

    @RequiresPermission
    @PostMapping("/api/attendance/type-requests/{requestId}/cancel")
    public TypeRequestView cancel(@PathVariable long requestId, @Valid @RequestBody CancelRequest req,
            AuthUser user) {
        return service.cancel(user, requestId, req);
    }

    @RequiresPermission
    @GetMapping("/api/attendance/type-requests/{requestId}/proof")
    public ResponseEntity<byte[]> proof(@PathVariable long requestId, AuthUser user) {
        AttendanceTypeRequest r = service.proofOf(user, requestId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(r.getProofContentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(r.getProofFileName(), StandardCharsets.UTF_8).build().toString())
                .body(r.getProofContent());
    }
}
