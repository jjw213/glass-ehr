package com.glassehr.auth;

import com.glassehr.tenant.ModuleEndings;
import com.glassehr.tenant.SensitivePurges;
import com.glassehr.tenant.Tenant;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.tenant.TenantRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 권한 API.
 * <ul>
 *   <li>GET /api/auth/me — 내 역할·권한·부서장 범위(화면 메뉴 표시용. 실제 차단은 각 API가 한다)</li>
 *   <li>GET /api/admin/privacy-logs?from=&amp;to=&amp;accessorId=&amp;targetEmpId= — 개인정보 조회 로그(관리자)</li>
 * </ul>
 */
@RestController
public class AuthController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** from 을 비우면 오늘부터 며칠 전까지 볼지(화면 기본값, 법령 기준값 아님). */
    static final int DEFAULT_DAYS = 30;

    private final PrivacyLogService logs;
    private final TenantModuleResolver modules;
    private final ObjectProvider<TenantRepository> tenants;

    private final ObjectProvider<SensitivePurges> purges;
    private final ObjectProvider<ModuleEndings> endings;

    public AuthController(PrivacyLogService logs, TenantModuleResolver modules, ObjectProvider<TenantRepository> tenants) {
        this(logs, modules, tenants, null, null);
    }

    @Autowired
    public AuthController(PrivacyLogService logs, TenantModuleResolver modules, ObjectProvider<TenantRepository> tenants,
            ObjectProvider<SensitivePurges> purges, ObjectProvider<ModuleEndings> endings) {
        this.logs = logs;
        this.modules = modules;
        this.tenants = tenants;
        this.purges = purges;
        this.endings = endings;
    }

    /**
     * tenantId = 현재 고객사(#151, docs/saas-design.md 2.3), enterCd = 현재 법인, homeEnterCd = 로그인한 법인
     * (docs/tenant-design.md 4.2). modules = 고객사가 켠 모듈(대메뉴, #154) — 화면이 꺼진 대메뉴를 숨긴다.
     * trialEndsAt = 무료체험(TRIAL) 고객사의 체험 종료 시각(#178, 화면 배너 안내). 체험이 아니면 null.
     * support = 사용자 지원 전환 중이면 관리자·대상자 이름과 남은 시간(#197). 이때 나머지 값은 대상자 기준. 평소엔 null.
     * screens = 현재 법인에서 화면별로 할 수 있는 동작(#247, 화면 id → VIEW·WRITE·DELETE). 버튼 표시용이며 차단은 서버가 한다.
     * readOnlyModules = 해지 뒤 읽기 전용 기간인 모듈 → 마지막 날(#428). modules(켜짐)에는 없다. 화면은 메뉴에 보이되 쓰기 버튼을 숨긴다.
     * sensitivePurges = 민감정보 삭제 안내 중인 모듈 → 지우는 날(#432). 고객사 관리자(ADMIN·GROUP_ADMIN)에게만, 그 밖은 빈 값.
     * moduleEndings = 해지 예약된 모듈의 종료 예정일·읽기 전용 마지막 날·남은 할 일 건수(#429). 고객사 관리자에게만, 그 밖은 빈 값.
     */
    public record Me(String tenantId, String enterCd, String homeEnterCd, String loginId, Long empId,
            List<String> roles, List<String> permissions, List<Long> managedDeptIds, List<String> modules,
            List<String> options, LocalDateTime trialEndsAt, SupportContext.Status support,
            Map<String, List<String>> screens, boolean passwordMustChange, Map<String, java.time.LocalDate> readOnlyModules,
            Map<String, java.time.LocalDate> sensitivePurges, List<ModuleEndings.Ending> moduleEndings) {
    }

    /**
     * 로그인 직후 화면 데이터의 사용자 부분. 인증 API 라 모듈이 없다(ControllerModuleCoverageTest 제외 목록).
     * passwordMustChange = 비밀번호를 먼저 바꿔야 하는 세션(#256) — 화면은 비밀번호 변경 화면만 보여 준다.
     */
    @GetMapping("/api/auth/me")
    @RequiresPermission
    @ScreenExempt("로그인 직후 내 정보(모든 화면 공통)")
    @AllowedWhilePasswordMustChange
    public Me me(AuthUser user, jakarta.servlet.http.HttpServletRequest req) {
        var readOnly = new java.util.LinkedHashMap<>(modules.readOnlyModules(user.tenantId()));
        var visible = screens(user);
        if (readOnly.containsKey(TenantModules.PAYROLL)) {
            visible.keySet().removeIf(id -> !id.equals("payRuns") && !id.equals("payroll")
                    && com.glassehr.menu.ScreenCatalog.find(id)
                            .map(s -> TenantModules.PAYROLL.equals(s.module())).orElse(false));
        }
        return new Me(user.tenantId(), user.enterCd(), user.homeEnterCd(), user.loginId(), user.empId(), List.copyOf(user.roles()),
                user.permissions().stream().map(Enum::name).sorted().toList(), List.copyOf(user.managedDeptIds()),
                List.copyOf(modules.enabledModules(user.tenantId())), List.copyOf(modules.enabledOptions(user.tenantId())),
                trialEndsAt(user.tenantId()),
                user.support() == null ? null : user.support().status(user.loginId(), LocalDateTime.now(SEOUL)),
                visible, AuthInterceptor.passwordMustChange(req),
                readOnly, sensitivePurges(user),
                moduleEndings(user));
    }

    /** 모듈 해지 예약 안내(#429). 고객사 관리자만. 저장소가 없는 화면 테스트 슬라이스에서는 빈 값. */
    private List<ModuleEndings.Ending> moduleEndings(AuthUser user) {
        ModuleEndings e = endings == null ? null : endings.getIfAvailable();
        if (e == null || !isTenantAdmin(user)) {
            return List.of();
        }
        return e.scheduled(user.tenantId(), LocalDate.now(SEOUL));
    }

    private static boolean isTenantAdmin(AuthUser user) {
        return user.roles().contains(AuthUser.ROLE_ADMIN) || user.roles().contains(AuthUser.ROLE_GROUP_ADMIN);
    }

    /** 민감정보 삭제 안내(#432). 고객사 관리자만. 저장소가 없는 화면 테스트 슬라이스에서는 빈 값. */
    private Map<String, LocalDate> sensitivePurges(AuthUser user) {
        SensitivePurges p = purges == null ? null : purges.getIfAvailable();
        if (p == null || !(user.roles().contains(AuthUser.ROLE_ADMIN) || user.roles().contains(AuthUser.ROLE_GROUP_ADMIN))) {
            return Map.of();
        }
        return p.noticed(user.tenantId());
    }

    private static Map<String, List<String>> screens(AuthUser user) {
        Map<String, List<String>> out = new TreeMap<>();
        user.screens().forEach((k, v) -> out.put(k, v.stream().map(Enum::name).toList()));
        return out;
    }

    /** 세션 고객사가 TRIAL 이면 체험 종료 시각. 고객사 저장소가 없는 화면 테스트 슬라이스에서는 null. */
    private LocalDateTime trialEndsAt(String tenantId) {
        TenantRepository repo = tenants.getIfAvailable();
        if (repo == null || tenantId == null) {
            return null;
        }
        return repo.findById(tenantId).filter(t -> t.getStatus() == Tenant.Status.TRIAL)
                .map(Tenant::getTrialEndsAt).orElse(null);
    }

    @GetMapping("/api/admin/privacy-logs")
    @Screen("privacyLogs")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.PRIVACY_LOG_READ)
    public ResponseEntity<PrivacyLogService.LogPage> privacyLogs(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "accessorId", required = false) String accessorId,
            @RequestParam(name = "targetEmpId", required = false) Long targetEmpId, AuthUser user) {
        LocalDate end = to != null ? to : LocalDate.now(SEOUL);
        LocalDate start = from != null ? from : end.minusDays(DEFAULT_DAYS);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(logs.search(user.enterCd(), start, end, accessorId, targetEmpId));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRange(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Map<String, String>> badParam(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "조회 조건 형식이 올바르지 않아요(날짜는 YYYY-MM-DD)"));
    }
}
