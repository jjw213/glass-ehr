package com.glassehr.overtime;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import com.glassehr.overtime.OvertimeDtos.AuthRequest;
import com.glassehr.overtime.OvertimeDtos.AuthView;
import com.glassehr.overtime.OvertimeDtos.CreateRequest;
import com.glassehr.overtime.OvertimeDtos.ExpiredCompLeaveView;
import com.glassehr.overtime.OvertimeDtos.RequestView;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 연장·휴일근로 신청 API(#30). 결재 처리(승인·반려·회수)는 /api/approvals 를 쓴다.
 * <ul>
 *   <li>POST /api/overtime-requests — 본인 신청(결재 올림)</li>
 *   <li>GET  /api/overtime-requests/mine — 내 신청</li>
 *   <li>GET  /api/comp-leaves/expired — 사용기한 지난 미사용 보상휴가(#161, 수당 지급 대상)</li>
 *   <li>GET·POST /api/special-overtime-auths — 특별연장근로 인가 정보(근로기준법 제53조 제4항)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("overtime")
public class OvertimeController {

    private final OvertimeService service;
    private final OvertimeCompensationService compensation;

    public OvertimeController(OvertimeService service, OvertimeCompensationService compensation) {
        this.service = service;
        this.compensation = compensation;
    }

    /**
     * 사용기한이 asOf(기본 오늘, 서울) 전에 지난 미사용 보상휴가(#161). 세션 법인만. 수당 지급 대상 목록이며,
     * 급여 입력 원장이 생기면 원장으로 넘긴다.
     */
    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/comp-leaves/expired")
    public List<ExpiredCompLeaveView> expiredCompLeaves(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            AuthUser user) {
        return compensation.expiredUnused(user.enterCd(),
                asOf == null ? LocalDate.now(OvertimeService.SEOUL) : asOf);
    }

    @RequiresPermission
    @PostMapping("/api/overtime-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public RequestView create(@Valid @RequestBody CreateRequest req, AuthUser user) {
        return service.create(req, user);
    }

    /** 신청 화면의 사후 신청 허용·기한 안내(#372). 현재 법인 설정만. */
    @RequiresPermission
    @GetMapping("/api/overtime-requests/policy")
    public OvertimeDtos.RequestPolicyView policy(AuthUser user) {
        return service.requestPolicy(user);
    }

    @RequiresPermission
    @GetMapping("/api/overtime-requests/mine")
    public List<RequestView> mine(AuthUser user) {
        return service.mine(user);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/special-overtime-auths")
    public List<AuthView> auths(AuthUser user) {
        return service.auths(user);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/special-overtime-auths")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthView createAuth(@Valid @RequestBody AuthRequest req, AuthUser user) {
        return service.createAuth(req, user);
    }
}
