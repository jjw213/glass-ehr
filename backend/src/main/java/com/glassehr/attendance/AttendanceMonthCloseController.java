package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceMonthCloseService.CloseView;
import com.glassehr.attendance.AttendanceMonthCloseService.Confirmed;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 월 근태 마감 API(#39). 마감(REVIEW → CLOSED)·해제는 /api/work-periods/ATTENDANCE_MONTH/{month}/advance·revert(#219)가
 * 하고, 마감 때 {@link AttendanceMonthCloseService}가 점검·확정한다.
 * <ul>
 *   <li>GET /api/attendance/month-close/{YYYY-MM} — 점검 목록·마감(재마감) 이력(ATTENDANCE_CLOSE·_REVERT),
 *       payrollExport = 급여 연계 자료 내려받기 허용(#427)</li>
 *   <li>GET /api/attendance/month-close/{YYYY-MM}/confirmed?empId= — 급여 모듈용 확정 데이터, 마감된 월만(PAYROLL_CLOSE·ATTENDANCE_CLOSE)</li>
 *   <li>GET /api/attendance/month-close/{YYYY-MM}/payroll-export?unit=MINUTE|HOUR&amp;externalNo= — 급여 연계 자료 CSV(#427,
 *       ATTENDANCE_CLOSE). 급여 구독이면 항상, 아니면 운영자 정책. 막히면 403, 마감 전 409. 파일에 들어간 사원마다 다운로드
 *       로그(EMP_LIST·DOWNLOAD, 요청 경로에 월·선택 사항)를 남긴다.</li>
 * </ul>
 * 근태 모듈 소속이라 급여 모듈이 꺼진 고객사에서도 동작한다.
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/month-close")
@Screen("attendanceClosing")
public class AttendanceMonthCloseController {

    private final AttendanceMonthCloseService service;
    private final PayrollLinkExportService exports;
    private final PrivacyAccessLogger privacyLog;

    public AttendanceMonthCloseController(AttendanceMonthCloseService service, PayrollLinkExportService exports,
            PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.exports = exports;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT})
    @GetMapping("/{month}")
    public CloseView view(@PathVariable String month, AuthUser user) {
        return service.view(user.enterCd(), month(month)).withPayrollExport(exports.allowed(user.tenantId()));
    }

    // 급여 입력 원장(급여 마감 담당)도 확정 근태를 읽는다(설계 5.1 여러 화면 API, #249).
    @RequiresPermission({Permission.PAYROLL_CLOSE, Permission.ATTENDANCE_CLOSE})
    @Screen({"attendanceClosing", "payrollInputs"})
    @GetMapping("/{month}/confirmed")
    public Confirmed confirmed(@PathVariable String month, @RequestParam(required = false) Long empId,
            AuthUser user) {
        return service.confirmed(user.enterCd(), month(month), empId);
    }

    @RequiresPermission(Permission.ATTENDANCE_CLOSE)
    @GetMapping("/{month}/payroll-export")
    // 로그인 안 함·권한 없음으로 막힌 다운로드 시도도 개인정보 조회 로그(DENIED)로 남긴다(EmployeeController.export 와 같음).
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_LIST, action = PrivacyAccessLog.Action.DOWNLOAD)
    public ResponseEntity<byte[]> payrollExport(@PathVariable String month,
            @RequestParam(defaultValue = "MINUTE") String unit,
            @RequestParam(defaultValue = "false") boolean externalNo, AuthUser user, HttpServletRequest http) {
        PayrollLinkExportService.Unit u;
        try {
            u = PayrollLinkExportService.Unit.valueOf(unit);
        } catch (IllegalArgumentException e) {
            throw AttendanceException.badRequest("시간 표시는 MINUTE 또는 HOUR 로 보내 주세요");
        }
        YearMonth m = month(month);
        PayrollLinkExportService.Export x = exports.export(user.tenantId(), user.enterCd(), m, u, externalNo);
        if (!x.empIds().isEmpty()) {
            privacyLog.logEach(user, x.empIds(), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.DOWNLOAD,
                    http.getRequestURI() + "?unit=" + u + "&externalNo=" + externalNo);
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }

    private static YearMonth month(String s) {
        try {
            return YearMonth.parse(s);
        } catch (DateTimeParseException e) {
            throw AttendanceException.badRequest("월은 YYYY-MM 형식으로 보내 주세요");
        }
    }
}
