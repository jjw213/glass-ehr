package com.glassehr.support;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 지원 전환 기록 조회 API(#199, docs/support-login-design.md 5.4).
 * <ul>
 *   <li>GET /api/me/support-logins — 내가 대상자인 전환 목록(로그인만)</li>
 *   <li>GET /api/me/support-logins/{id} — 내 전환의 작업 기록. 남의 것은 404</li>
 *   <li>GET /api/admin/support-logins?from=&amp;to=&amp;actorLoginId=&amp;subjectLoginId= — 법인 전체 전환 기록(PRIVACY_LOG_READ)</li>
 *   <li>GET /api/admin/support-logins/{id} — 전환 한 번의 작업 기록(PRIVACY_LOG_READ)</li>
 * </ul>
 * 내 기록은 지원 전환 중에 막는다(관리자가 대상자의 기록을 보지 않게, 3.1). 대상자 법인은 로그인한(주체) 법인이다.
 * 관리자 조회는 세션의 현재 법인 기록만 본다(고객사·법인 격리).
 */
@RestController
public class SupportLoginHistoryController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** from 을 비우면 오늘부터 며칠 전까지 볼지(화면 기본값, 법령 기준값 아님). */
    static final int DEFAULT_DAYS = 30;

    private final SupportLoginHistoryService service;

    public SupportLoginHistoryController(SupportLoginHistoryService service) {
        this.service = service;
    }

    @GetMapping("/api/me/support-logins")
    @Screen("settings")
    @RequiresPermission
    @BlockedDuringSupport
    public ResponseEntity<List<SupportLoginHistoryService.SessionView>> mine(AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.mine(user.homeEnterCd(), user.loginId()));
    }

    @GetMapping("/api/me/support-logins/{id}")
    @Screen("settings")
    @RequiresPermission
    @BlockedDuringSupport
    public ResponseEntity<SupportLoginHistoryService.Detail> myDetail(@PathVariable("id") long id, AuthUser user) {
        return service.myDetail(user.homeEnterCd(), user.loginId(), id)
                .map(d -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(d))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/api/admin/support-logins")
    @Screen("privacyLogs")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.PRIVACY_LOG_READ)
    @BlockedDuringSupport
    public ResponseEntity<SupportLoginHistoryService.SessionPage> search(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "actorLoginId", required = false) String actorLoginId,
            @RequestParam(name = "subjectLoginId", required = false) String subjectLoginId, AuthUser user) {
        LocalDate end = to != null ? to : LocalDate.now(SEOUL);
        LocalDate start = from != null ? from : end.minusDays(DEFAULT_DAYS);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.search(user.enterCd(), start, end, actorLoginId, subjectLoginId));
    }

    @GetMapping("/api/admin/support-logins/{id}")
    @Screen("privacyLogs")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.PRIVACY_LOG_READ)
    @BlockedDuringSupport
    public ResponseEntity<SupportLoginHistoryService.Detail> detail(@PathVariable("id") long id, AuthUser user) {
        return service.detail(user.enterCd(), id)
                .map(d -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(d))
                .orElseGet(() -> ResponseEntity.notFound().build());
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
