package com.glassehr.auth;

import com.glassehr.auth.RoleScreenPermService.SaveResult;
import com.glassehr.auth.RoleScreenPermService.ScreenPerm;
import com.glassehr.auth.RoleScreenPermService.ScreenPermsResponse;
import com.glassehr.auth.TenantRoleService.Member;
import com.glassehr.auth.TenantRoleService.MemberRequest;
import com.glassehr.auth.TenantRoleService.RoleException;
import com.glassehr.auth.TenantRoleService.RoleView;
import com.glassehr.auth.TenantRoleService.RolesResponse;
import com.glassehr.auth.TenantRoleService.SaveRequest;
import com.glassehr.auth.TenantRoleService.UserPage;
import com.glassehr.auth.TenantRoleService.UserQuery;
import com.glassehr.tenant.TenantModules;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객사 역할·권한 관리 API(#180). 권한 {@link Permission#ROLE_MANAGE}(GROUP_ADMIN, V063). 고객사는 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET /api/admin/roles — 세션 고객사의 역할(권한·사용 계정 수)과 고를 수 있는 권한 목록</li>
 *   <li>POST /api/admin/roles — {roleName, permissions, copyFrom?} 새 역할(201). copyFrom 이면 원본 역할의 화면 권한 복사(#251)</li>
 *   <li>GET /api/admin/roles/screen-perms — 역할 × 화면 조회·저장·삭제 표(현재 법인, #251)</li>
 *   <li>PUT /api/admin/roles/{roleCode}/screen-perms — [{screenId, view, write, delete}] 전체 교체(잠금 방지 400·409)</li>
 *   <li>PUT /api/admin/roles/{roleCode} — {roleName, permissions} 이름·권한 수정(권한 수정 불가 역할은 409)</li>
 *   <li>DELETE /api/admin/roles/{roleCode} — 기본 역할·사용 중 역할은 409</li>
 *   <li>GET /api/admin/roles/users — 사번별 권한 목록(현재 법인 계정, 검색·역할·권한 필터·정렬·페이지, #253)</li>
 *   <li>GET /api/admin/roles/{roleCode}/members — 사용처(고객사의 모든 법인 계정)</li>
 *   <li>POST /api/admin/roles/{roleCode}/members — {loginId} 현재 법인 계정에 부여</li>
 *   <li>DELETE /api/admin/roles/{roleCode}/members/{loginId} — 현재 법인 계정에서 회수(마지막 그룹 관리자는 409)</li>
 * </ul>
 * 다른 고객사의 역할 코드는 404.
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/admin/roles")
@Screen("tenantRoles")
public class TenantRoleController {

    private final TenantRoleService service;
    private final RoleScreenPermService screenPerms;

    public TenantRoleController(TenantRoleService service, RoleScreenPermService screenPerms) {
        this.service = service;
        this.screenPerms = screenPerms;
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @GetMapping
    public RolesResponse list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping
    public ResponseEntity<RoleView> create(@RequestBody SaveRequest req, AuthUser user) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(user, req));
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PutMapping("/{roleCode}")
    public RoleView update(@PathVariable String roleCode, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, roleCode, req);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @DeleteMapping("/{roleCode}")
    public ResponseEntity<Void> delete(@PathVariable String roleCode, AuthUser user) {
        service.delete(user, roleCode);
        return ResponseEntity.noContent().build();
    }

    /** 사번별 권한 목록(#253). 현재 법인 계정만. sort: empNo|name|permCount. */
    @RequiresPermission(Permission.ROLE_MANAGE)
    @GetMapping("/users")
    public UserPage users(@RequestParam(required = false) String q, @RequestParam(required = false) String role,
            @RequestParam(required = false) String perm, @RequestParam(defaultValue = "empNo") String sort,
            @RequestParam(defaultValue = "false") boolean desc, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size, AuthUser user) {
        return service.users(user, new UserQuery(q, role, perm, sort, desc, page, size));
    }

    /** 역할 × 화면 조회·저장·삭제 표(현재 법인, #251). */
    @RequiresPermission(Permission.ROLE_MANAGE)
    @GetMapping("/screen-perms")
    public ScreenPermsResponse screenPerms(AuthUser user) {
        return screenPerms.table(user);
    }

    /** 그 역할의 화면 권한 전체 교체(현재 법인, #251). 잠금 방지 칸을 빼면 400, 활성 그룹 관리자가 없으면 409. */
    @RequiresPermission(Permission.ROLE_MANAGE)
    @PutMapping("/{roleCode}/screen-perms")
    public SaveResult saveScreenPerms(@PathVariable String roleCode, @RequestBody List<ScreenPerm> req, AuthUser user) {
        return screenPerms.save(user, roleCode, req);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @GetMapping("/{roleCode}/members")
    public List<Member> members(@PathVariable String roleCode, AuthUser user) {
        return service.members(user, roleCode);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping("/{roleCode}/members")
    public List<Member> addMember(@PathVariable String roleCode, @RequestBody MemberRequest req, AuthUser user) {
        return service.addMember(user, roleCode, req);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @DeleteMapping("/{roleCode}/members/{loginId}")
    public List<Member> removeMember(@PathVariable String roleCode, @PathVariable String loginId, AuthUser user) {
        return service.removeMember(user, roleCode, loginId);
    }

    @ExceptionHandler(RoleException.class)
    ResponseEntity<Map<String, String>> role(RoleException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 형식이 올바르지 않아요"));
    }

    /** 같은 이름·코드를 동시에 만들면 UNIQUE·PK 충돌 — 트랜잭션은 되돌려진다. */
    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Map<String, String>> conflict(DuplicateKeyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "같은 이름의 역할이 이미 있어요. 다시 시도해 주세요"));
    }
}
