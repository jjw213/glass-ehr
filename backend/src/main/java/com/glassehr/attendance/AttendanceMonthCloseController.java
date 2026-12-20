package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceMonthCloseService.CloseView;
import com.glassehr.attendance.AttendanceMonthCloseService.Confirmed;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 월 근태 마감 API(#39). 마감(REVIEW → CLOSED)·해제는 /api/work-periods/ATTENDANCE_MONTH/{month}/advance·revert(#219)가
 * 하고, 마감 때 {@link AttendanceMonthCloseService}가 점검·확정한다.
 * <ul>
 *   <li>GET /api/attendance/month-close/{YYYY-MM} — 점검 목록·마감(재마감) 이력(ATTENDANCE_CLOSE·_REVERT)</li>
 *   <li>GET /api/attendance/month-close/{YYYY-MM}/confirmed?empId= — 급여 모듈용 확정 데이터, 마감된 월만(PAYROLL_CLOSE·ATTENDANCE_CLOSE)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/month-close")
@Screen("attendanceClosing")
public class AttendanceMonthCloseController {

    private final AttendanceMonthCloseService service;

    public AttendanceMonthCloseController(AttendanceMonthCloseService service) {
        this.service = service;
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT})
    @GetMapping("/{month}")
    public CloseView view(@PathVariable String month, AuthUser user) {
        return service.view(user.enterCd(), month(month));
    }

    // 급여 입력 원장(급여 마감 담당)도 확정 근태를 읽는다(설계 5.1 여러 화면 API, #249).
    @RequiresPermission({Permission.PAYROLL_CLOSE, Permission.ATTENDANCE_CLOSE})
    @Screen({"attendanceClosing", "payrollInputs"})
    @GetMapping("/{month}/confirmed")
    public Confirmed confirmed(@PathVariable String month, @RequestParam(required = false) Long empId,
            AuthUser user) {
        return service.confirmed(user.enterCd(), month(month), empId);
    }

    private static YearMonth month(String s) {
        try {
            return YearMonth.parse(s);
        } catch (DateTimeParseException e) {
            throw AttendanceException.badRequest("월은 YYYY-MM 형식으로 보내 주세요");
        }
    }
}
