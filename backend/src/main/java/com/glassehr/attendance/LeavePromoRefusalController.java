package com.glassehr.attendance;

import com.glassehr.attendance.LeavePromoRefusalService.DayRow;
import com.glassehr.attendance.LeavePromoRefusalService.ManualRequest;
import com.glassehr.attendance.LeavePromoRefusalService.NoticeView;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 연차 촉진 지정일 노무수령 거부 통지 API(#291, 근로기준법 제61조). 통지 기록 수정·삭제 API는 두지 않는다(증빙).
 * <ul>
 *   <li>GET  /api/attendance/leave-promotion-refusals/mine — 오늘 내 통지(출퇴근 위젯이 출근 뒤 띄운다)</li>
 *   <li>POST /api/attendance/leave-promotion-refusals/{id}/ack — 사원 본인 확인</li>
 *   <li>GET  /api/attendance/leave-promotion-refusals?date — 근태 담당: 그날 지정일 사원·출근·통지·확인 현황</li>
 *   <li>POST /api/attendance/leave-promotion-refusals/manual — 근태 담당 수동 통지(오늘)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
public class LeavePromoRefusalController {

    private final LeavePromoRefusalService service;

    public LeavePromoRefusalController(LeavePromoRefusalService service) {
        this.service = service;
    }

    /** 오늘 내 통지. 없으면 notice = null. */
    public record MineView(NoticeView notice) {
    }

    @RequiresPermission
    @Screen({"attendance", "home"}) // 출퇴근 위젯이 있는 화면(PunchController 와 같음)
    @GetMapping("/api/attendance/leave-promotion-refusals/mine")
    public MineView mine(AuthUser user) {
        return new MineView(service.mineToday(user).orElse(null));
    }

    @RequiresPermission
    @Screen({"attendance", "home"})
    @PostMapping("/api/attendance/leave-promotion-refusals/{refusalId}/ack")
    public NoticeView acknowledge(@PathVariable long refusalId, AuthUser user) {
        return service.acknowledge(user, refusalId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @Screen("leavePromotion")
    @GetMapping("/api/attendance/leave-promotion-refusals")
    public List<DayRow> day(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.day(user, date);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen("leavePromotion")
    @PostMapping("/api/attendance/leave-promotion-refusals/manual")
    @ResponseStatus(HttpStatus.CREATED)
    public NoticeView manual(@Valid @RequestBody ManualRequest req, AuthUser user) {
        return service.manual(user, req.empId());
    }
}
