package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceRecordPolicyService.Applied;
import com.glassehr.attendance.AttendanceRecordPolicyService.Coverage;
import com.glassehr.attendance.AttendanceRecordPolicyService.CoverageRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.EndCheck;
import com.glassehr.attendance.AttendanceRecordPolicyService.EndRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.PolicyList;
import com.glassehr.attendance.AttendanceRecordPolicyService.PolicyRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.PolicyView;
import com.glassehr.attendance.AttendanceRecordPolicyService.Uncovered;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근태 실적 기준 정책 API(#284). 시스템관리 근태 담당자 전용(ATTENDANCE_RECORD_POLICY_ADMIN). 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET  /api/attendance/record-policies — 정책 목록(오늘 적용 내용·변경 이력)·고를 수 있는 가장 이른 적용 시작일</li>
 *   <li>POST /api/attendance/record-policies — 새 정책</li>
 *   <li>POST /api/attendance/record-policies/{policyId}/versions — 변경(새 적용 시작일 행)</li>
 *   <li>GET  /api/attendance/record-policies/applied?empId=&amp;date= — 사원의 기준일 적용 정책</li>
 *   <li>POST /api/attendance/record-policies/coverage — 정책별 인원·겹침(본문 draft 가 있으면 저장 전 미리보기)</li>
 *   <li>POST /api/attendance/record-policies/default — 기본 정책 만들기(끝나지 않은 기본 정책이 없을 때, #310)</li>
 *   <li>POST /api/attendance/record-policies/{policyId}/end — 적용된 정책 종료(본문 effectiveTo·reason, #310)</li>
 *   <li>DELETE /api/attendance/record-policies/{policyId} — 아직 적용 전인 정책 삭제(적용된 적 있으면 409, #310)</li>
 *   <li>GET  /api/attendance/record-policies/{policyId}/end-check?date= — 종료·삭제 전 점검(안 걸리는 사원, #310)</li>
 *   <li>GET  /api/attendance/record-policies/uncovered?date= — 정책이 없는 재직 사원(#310)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/record-policies")
@Screen("attendanceRecordPolicies")
public class AttendanceRecordPolicyController {

    private final AttendanceRecordPolicyService service;

    public AttendanceRecordPolicyController(AttendanceRecordPolicyService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @GetMapping
    public PolicyList list(AuthUser user) {
        return service.list(user.enterCd());
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PostMapping
    public PolicyView create(@RequestBody PolicyRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PostMapping("/{policyId}/versions")
    public PolicyView change(@PathVariable long policyId, @RequestBody PolicyRequest req, AuthUser user) {
        return service.change(user, policyId, req);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PostMapping("/default")
    public PolicyView createDefault(@RequestBody PolicyRequest req, AuthUser user) {
        return service.createDefault(user, req);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PostMapping("/{policyId}/end")
    public PolicyView end(@PathVariable long policyId, @RequestBody EndRequest req, AuthUser user) {
        return service.end(user, policyId, req);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @DeleteMapping("/{policyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long policyId, AuthUser user) {
        service.delete(user, policyId);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @GetMapping("/{policyId}/end-check")
    public EndCheck endCheck(@PathVariable long policyId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.endCheck(user.enterCd(), policyId, date);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @GetMapping("/uncovered")
    public Uncovered uncovered(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.uncovered(user.enterCd(), date);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PostMapping("/coverage")
    @Screen(value = "attendanceRecordPolicies", action = ScreenAction.VIEW) // 저장 없는 적용 범위 계산(설계 3.4)
    @com.glassehr.auth.ReadOnlyQuery // 읽기 전용 모듈에서도 적용 인원·겹침 조회(#428)
    public Coverage coverage(@RequestBody(required = false) CoverageRequest req, AuthUser user) {
        return service.coverage(user.enterCd(), req);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @GetMapping("/applied")
    public Applied applied(@RequestParam long empId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.resolve(user.enterCd(), empId, date);
    }
}
