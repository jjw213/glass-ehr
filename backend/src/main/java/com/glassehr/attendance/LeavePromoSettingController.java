package com.glassehr.attendance;

import com.glassehr.attendance.LeavePromoSettingService.SaveRequest;
import com.glassehr.attendance.LeavePromoSettingService.Setting;
import com.glassehr.attendance.LeavePromoSettingService.SettingsView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 연차 사용 촉진 설정 API(#303). 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET /api/attendance/annual-leave-promotions/settings — 오늘 설정·적용시작일 이력·변경 기록(근태 담당 조회)</li>
 *   <li>PUT /api/attendance/annual-leave-promotions/settings — 적용시작일 행 저장(근태 담당)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("leavePromotion")
public class LeavePromoSettingController {

    private final LeavePromoSettingService service;

    public LeavePromoSettingController(LeavePromoSettingService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/attendance/annual-leave-promotions/settings")
    public SettingsView view(AuthUser user) {
        return service.view(user);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping("/api/attendance/annual-leave-promotions/settings")
    public Setting save(@Valid @RequestBody SaveRequest req, AuthUser user) {
        return service.save(user, req);
    }
}
