package com.glassehr.appointment;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentDtos.BulkAppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.BulkAppointmentResult;
import com.glassehr.appointment.AppointmentDtos.CancelRequest;
import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentDtos.NewHireRequest;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 인사발령 API. 사유는 필수다(근로기준법 제23조 제1항).
 * 등록·수정·일반 발령 확정·일괄 발령은 인사발령 저장 권한, 취소 발령 등록·확정과 삭제는 삭제 권한이 필요하다.
 * 사원별 발령 이력은 일반 사원도 본인 것만, 확정된 발령만 볼 수 있다(#60).
 * 법인은 로그인 세션의 현재 법인({@link AuthUser#enterCd()})으로만 정한다(#124). 다른 법인 사원·발령 ID 는 404.
 * <ul>
 *   <li>GET    /api/employees/{empId}/appointments — 사원의 발령 이력(발령일 순, 본인은 확정분만)</li>
 *   <li>POST   /api/employees/{empId}/appointments — 발령 등록(미확정)</li>
 *   <li>POST   /api/appointments/new-hire — 신규 입사자 사원 + 입사 발령(미확정) 한 묶음 등록(#446)</li>
 *   <li>POST   /api/appointments/bulk —일괄 발령(사원별 결과, 실패한 사원만 되돌림. 다른 법인 사원은 그 사원만 실패)</li>
 *   <li>GET    /api/appointments?confirmed=&amp;type=&amp;from=&amp;to=&amp;deptId= — 발령 목록</li>
 *   <li>GET    /api/appointments/{apptId} — 발령 1건</li>
 *   <li>PUT    /api/appointments/{apptId} — 발령 수정(미확정만)</li>
 *   <li>POST   /api/appointments/{apptId}/confirm — 발령 확정</li>
 *   <li>DELETE /api/appointments/{apptId} — 발령 삭제(미확정만)</li>
 *   <li>POST   /api/appointments/{apptId}/cancel — 확정 발령을 되돌리는 취소 발령 등록(미확정, 확정은 confirm)</li>
 *   <li>GET    /api/employees/{empId}/assignment?date= — 기준일 소속·직급·직책·재직상태</li>
 *   <li>GET    /api/employees/{empId}/leave-periods?from=&amp;to= — 사원 휴직 기간</li>
 *   <li>GET    /api/leave-periods?from=&amp;to= — 그 법인 전체 사원 휴직 기간(근태 집계용)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.HR)
@Screen("appointments")
public class AppointmentController {
    // 화면 권한(#248): 등록·수정·일반 발령 확정은 인사발령 화면 저장, 미확정 삭제·취소 발령은 삭제(설계 3.4).
    // 조회는 지금 EMP_READ_ALL(급여 담당 포함)·본인 이력이면 되므로 인사정보 화면 조회로도 허용한다(설계 5.1).

    private final AppointmentService service;
    private final AppointmentBulkService bulk;

    public AppointmentController(AppointmentService service, AppointmentBulkService bulk) {
        this.service = service;
        this.bulk = bulk;
    }

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_SELF})
    @Screen({"appointments", "people"})
    @GetMapping("/api/employees/{empId}/appointments")
    public List<AppointmentView> listByEmployee(@PathVariable long empId, AuthUser user) {
        if (user.has(Permission.EMP_READ_ALL)) {
            return service.listByEmployee(user.enterCd(), empId);
        }
        if (!user.isSelf(empId)) {
            throw new AppointmentException(HttpStatus.FORBIDDEN, "본인 발령 이력만 볼 수 있어요");
        }
        // 미확정 발령은 인사담당이 작성 중인 문서라 본인에게도 보이지 않는다
        return service.listByEmployee(user.enterCd(), empId).stream().filter(AppointmentView::confirmed).toList();
    }

    @RequiresPermission()
    @PostMapping("/api/appointments/bulk")
    public BulkAppointmentResult bulk(@Valid @RequestBody BulkAppointmentRequest req, AuthUser user) {
        return bulk.createAll(user.enterCd(), req);
    }

    @RequiresPermission()
    @PostMapping("/api/employees/{empId}/appointments")
    @ResponseStatus(HttpStatus.CREATED)
    public AppointmentView create(@PathVariable long empId, @Valid @RequestBody AppointmentRequest req,
            AuthUser user) {
        return service.create(user.enterCd(), empId, req);
    }

    /** 신규 입사자 입사 발령(#446): 사원(입사예정, 소속 없음)과 미확정 입사 발령을 함께 만든다. 법인은 세션에서만. */
    @RequiresPermission()
    @PostMapping("/api/appointments/new-hire")
    @ResponseStatus(HttpStatus.CREATED)
    public AppointmentView createNewHire(@Valid @RequestBody NewHireRequest req, AuthUser user) {
        return service.createNewHire(user.enterCd(), req, user.toActor());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"appointments", "people"})
    @GetMapping("/api/appointments")
    public List<AppointmentView> search(@RequestParam(name = "confirmed", required = false) Boolean confirmed,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "from", required = false) LocalDate from,
            @RequestParam(name = "to", required = false) LocalDate to,
            @RequestParam(name = "deptId", required = false) Long deptId, AuthUser user) {
        return service.search(user.enterCd(), confirmed, type, from, to, deptId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"appointments", "people"})
    @GetMapping("/api/appointments/{apptId}")
    public AppointmentView get(@PathVariable long apptId, AuthUser user) {
        return service.get(user.enterCd(), apptId);
    }

    @RequiresPermission()
    @PutMapping("/api/appointments/{apptId}")
    public AppointmentView update(@PathVariable long apptId, @Valid @RequestBody AppointmentRequest req,
            AuthUser user) {
        return service.update(user.enterCd(), apptId, req);
    }

    @RequiresPermission()
    @Screen(value = "appointments", action = {ScreenAction.WRITE, ScreenAction.DELETE})
    @PostMapping("/api/appointments/{apptId}/confirm")
    public AppointmentView confirm(@PathVariable long apptId, AuthUser user) {
        boolean write = user.can("appointments", ScreenAction.WRITE);
        boolean delete = user.can("appointments", ScreenAction.DELETE);
        if (!write || !delete) {
            boolean cancellation = service.get(user.enterCd(), apptId).cancelOfApptId() != null;
            if (!(cancellation ? delete : write)) {
                throw new AppointmentException(HttpStatus.FORBIDDEN, "이 발령을 확정할 권한이 없어요");
            }
        }
        return service.confirm(user.enterCd(), apptId);
    }

    @RequiresPermission()
    @Screen(value = "appointments", action = ScreenAction.DELETE)
    @PostMapping("/api/appointments/{apptId}/cancel")
    @ResponseStatus(HttpStatus.CREATED)
    public AppointmentView cancel(@PathVariable long apptId, @Valid @RequestBody CancelRequest req,
            AuthUser user) {
        return service.cancel(user.enterCd(), apptId, req);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"appointments", "people"})
    @GetMapping("/api/employees/{empId}/assignment")
    public AssignmentView assignment(@PathVariable long empId, @RequestParam(name = "date") LocalDate date,
            AuthUser user) {
        return service.assignmentOn(user.enterCd(), empId, date);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"appointments", "people"})
    @GetMapping("/api/employees/{empId}/leave-periods")
    public List<LeavePeriodView> leavePeriods(@PathVariable long empId, @RequestParam(name = "from") LocalDate from,
            @RequestParam(name = "to") LocalDate to, AuthUser user) {
        return service.leavePeriods(user.enterCd(), empId, from, to);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen({"appointments", "people"})
    @GetMapping("/api/leave-periods")
    public List<LeavePeriodView> allLeavePeriods(@RequestParam(name = "from") LocalDate from,
            @RequestParam(name = "to") LocalDate to, AuthUser user) {
        return service.leavePeriods(user.enterCd(), from, to);
    }

    @RequiresPermission()
    @DeleteMapping("/api/appointments/{apptId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long apptId, AuthUser user) {
        service.delete(user.enterCd(), apptId);
    }
}
