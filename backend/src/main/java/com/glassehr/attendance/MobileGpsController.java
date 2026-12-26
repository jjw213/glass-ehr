package com.glassehr.attendance;

import com.glassehr.attendance.MobileGpsService.ConsentView;
import com.glassehr.attendance.MobileGpsService.GeofenceList;
import com.glassehr.attendance.MobileGpsService.GeofenceRequest;
import com.glassehr.attendance.MobileGpsService.RetentionRequest;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 휴대폰 GPS 출퇴근(#73) 부가 API.
 * <ul>
 *   <li>GET  /api/attendance/location-consent — 내 위치정보 수집 동의 상태·문안·이력(본인)</li>
 *   <li>POST /api/attendance/location-consent — 동의({"agree":true}) 또는 철회(false)(본인)</li>
 *   <li>GET  /api/attendance/geofences — 사업장 기준점·반경(유효기간)과 보관 설정(관리자)</li>
 *   <li>POST /api/attendance/geofences — 사업장 기준점 추가(관리자)</li>
 *   <li>PUT  /api/attendance/geofences/retention — 좌표·동의 이력 보관 기간(관리자)</li>
 * </ul>
 * 관리자 권한은 근태 실적 기준 관리(ATTENDANCE_RECORD_POLICY_ADMIN)와 같다. 법인은 세션에서만 꺼낸다.
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance")
@Screen("workSiteGeofences")
public class MobileGpsController {

    private final MobileGpsService service;

    public MobileGpsController(MobileGpsService service) {
        this.service = service;
    }

    /** version: 사원이 화면에서 읽은 동의 문안 버전(#448). 동의(agree=true)일 때 서버의 현재 문안 버전과 같아야 기록한다. */
    public record ConsentRequest(Boolean agree, String version) {
    }

    // 위치정보 동의는 출퇴근 위젯(오늘 근무·홈)에서 본인이 한다(#249).
    @RequiresPermission
    @Screen({"attendance", "home"})
    @GetMapping("/location-consent")
    public ConsentView consent(AuthUser user) {
        return service.consent(user.enterCd(), user.empId());
    }

    @RequiresPermission
    @Screen({"attendance", "home"})
    @PostMapping("/location-consent")
    public ConsentView setConsent(@RequestBody ConsentRequest req, AuthUser user, HttpServletRequest http) {
        if (req == null || req.agree() == null) {
            throw AttendanceException.badRequest("동의(true)인지 철회(false)인지 보내 주세요");
        }
        return service.setConsent(user.enterCd(), user.empId(), req.agree(), req.version(), http.getRemoteAddr());
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @GetMapping("/geofences")
    public GeofenceList geofences(AuthUser user) {
        return service.geofences(user.enterCd());
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PostMapping("/geofences")
    public GeofenceList saveGeofence(@RequestBody GeofenceRequest req, AuthUser user) {
        return service.saveGeofence(user, req);
    }

    @RequiresPermission(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
    @PutMapping("/geofences/retention")
    public GeofenceList saveRetention(@RequestBody RetentionRequest req, AuthUser user) {
        return service.saveRetention(user, req);
    }
}
