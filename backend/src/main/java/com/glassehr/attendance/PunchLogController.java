package com.glassehr.attendance;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 타각 기록 조회 API(#394). 근태 현황 화면의 한 탭이라 같은 화면 권한({@code attendanceStatus})을 쓴다. 읽기만 한다.
 * <ul>
 *   <li>GET /api/attendance/status/punches?from&amp;to&amp;deptId&amp;empId&amp;source&amp;geo&amp;check&amp;page — 50건씩</li>
 *   <li>GET /api/attendance/status/punches/export?(같은 조건) — CSV</li>
 * </ul>
 * 범위(법인 전체·맡은 부서·본인)는 {@link PunchLogService}가 검사한다. 다른 사람 기록이 보이면 보인 사원마다 개인정보 조회
 * 로그(EMP_LIST·VIEW), 내려받기는 파일을 만들기 전에 대상 사원마다 다운로드 로그(EMP_LIST·DOWNLOAD)를 남긴다.
 * 좌표 원문(위도·경도)은 응답·CSV에 없다.
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/status/punches")
@Screen("attendanceStatus")
public class PunchLogController {

    private final PunchLogService service;
    private final PrivacyAccessLogger privacyLog;

    public PunchLogController(PunchLogService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_LIST, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping
    public PunchLogService.Page search(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long deptId, @RequestParam(required = false) Long empId,
            @RequestParam(required = false) String source, @RequestParam(required = false) List<String> geo,
            @RequestParam(required = false) String check, @RequestParam(defaultValue = "0") int page, AuthUser user,
            HttpServletRequest http) {
        PunchLogService.Page p = service.search(user,
                new PunchLogService.Query(from, to, deptId, empId, source, geo, check), page);
        if (!p.viewedEmpIds().isEmpty()) {
            privacyLog.logEach(user, p.viewedEmpIds(), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.VIEW,
                    http.getRequestURI());
        }
        return p;
    }

    /** 좌표 열람 요청 본문(#395). 본인 타각이면 사유를 안 받아도 된다. */
    public record LocationRequest(String reason) {
    }

    /**
     * 타각 한 건의 좌표 원문(#395). 다른 사람 타각은 PUNCH_LOCATION_VIEW·범위·사유를 서비스가 검사하고, 열 때마다 개인정보 조회
     * 기록(PUNCH_LOCATION·VIEW, 사유·타각 id·접속 IP)을 남긴 뒤 돌려준다. 본인 타각은 기록하지 않는다. 사유가 URL·접속 로그에
     * 남지 않게 POST 본문으로 받는다. 응답은 저장하지 않게(no-store) 한다.
     */
    @RequiresPermission
    @PrivacyAudit(item = PrivacyAccessLog.Item.PUNCH_LOCATION, action = PrivacyAccessLog.Action.VIEW)
    @Screen(value = "attendanceStatus", action = com.glassehr.auth.ScreenAction.VIEW)
    @PostMapping("/{punchId}/location")
    @com.glassehr.auth.ReadOnlyQuery
    public ResponseEntity<PunchLogService.LocationView> location(@PathVariable long punchId,
            @RequestBody(required = false) LocationRequest body, AuthUser user, HttpServletRequest http) {
        PunchLogService.LocationView v = service.location(user, punchId, body == null ? null : body.reason());
        if (v.logEmpId() != null) {
            privacyLog.logWithReason(user, v.logEmpId(), v.punchId(), v.reason(), PrivacyAccessLog.Item.PUNCH_LOCATION,
                    PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v);
    }

    @RequiresPermission
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_LIST, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long deptId, @RequestParam(required = false) Long empId,
            @RequestParam(required = false) String source, @RequestParam(required = false) List<String> geo,
            @RequestParam(required = false) String check, AuthUser user, HttpServletRequest http) {
        PunchLogService.Export x = service.export(user,
                new PunchLogService.Query(from, to, deptId, empId, source, geo, check));
        if (!x.empIds().isEmpty()) {
            privacyLog.logEach(user, x.empIds(), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.DOWNLOAD,
                    http.getRequestURI());
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }
}
