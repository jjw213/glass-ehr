package com.glassehr.attendance;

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
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근태 현황 API(#40). 읽기만 한다.
 * <ul>
 *   <li>GET /api/attendance/status/me?month=YYYY-MM — 내 월간 캘린더(로그인 사원 본인)</li>
 *   <li>GET /api/attendance/status/team/today?deptId — 부서 오늘 상태(전체 조회 권한·부서장 범위)</li>
 *   <li>GET /api/attendance/status/team/month?deptId&amp;month — 부서 월간 표</li>
 *   <li>GET /api/attendance/status/team/month/export?deptId&amp;month — 월간 표 CSV. 대상 사원마다 다운로드 로그</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/status")
@Screen("attendanceStatus")
public class AttendanceStatusController {

    private final AttendanceStatusService service;
    private final PrivacyAccessLogger privacyLog;

    public AttendanceStatusController(AttendanceStatusService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission
    @GetMapping("/me")
    public AttendanceStatusService.MyMonth mine(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            AuthUser user) {
        return service.myMonth(user, month);
    }

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @GetMapping("/team/today")
    public AttendanceStatusService.TeamToday teamToday(@RequestParam(required = false) Long deptId,
            AuthUser user) {
        return service.teamToday(user, deptId);
    }

    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @GetMapping("/team/month")
    public AttendanceStatusService.TeamMonth teamMonth(@RequestParam(required = false) Long deptId,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month, AuthUser user) {
        return service.teamMonth(user, deptId, month);
    }

    /**
     * 화면과 같은 범위의 CSV. 파일을 만들기 전에 대상 사원마다 다운로드 로그(EMP_LIST·DOWNLOAD)를 남긴다
     * (로그를 못 남기면 파일도 나가지 않음). 권한 없이 막힌 시도는 {@link PrivacyAudit}로 DENIED 기록.
     */
    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT})
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_LIST, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/team/month/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Long deptId,
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month, AuthUser user,
            HttpServletRequest http) {
        AttendanceStatusService.Export x = service.exportTeamMonth(user, deptId, month);
        privacyLog.logEach(user, x.empIds(), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.DOWNLOAD,
                http.getRequestURI());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }
}
