package com.glassehr.attendance;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 1주 시작 요일 설정 변경 안내(#355).
 * <ul>
 *   <li>GET /api/attendance/week-start/impact?effectiveFrom= — 다시 계산할 기간과 마감돼 건너뛰는 달</li>
 * </ul>
 * 회사 설정 화면에서 WEEK_START_DAY·WEEK_START_TRANSITION 을 저장한 뒤 부른다. 권한은 회사 설정과 같다(메뉴 권한 + EMP_WRITE).
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/week-start")
@Screen("enterSettings")
public class WeekStartController {

    private final WeekStartImpactService impacts;

    public WeekStartController(WeekStartImpactService impacts) {
        this.impacts = impacts;
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping("/impact")
    public WeekStartImpactService.Impact impact(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveFrom, AuthUser user) {
        return impacts.impact(user.enterCd(), effectiveFrom);
    }
}
