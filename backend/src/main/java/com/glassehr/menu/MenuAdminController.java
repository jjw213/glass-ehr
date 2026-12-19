package com.glassehr.menu;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.menu.MenuService.AdminMenu;
import com.glassehr.menu.MenuService.GroupOrder;
import com.glassehr.menu.MenuService.GroupRequest;
import com.glassehr.menu.MenuService.ItemRequest;
import com.glassehr.menu.MenuChangeLog.ChangePage;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 메뉴 관리 API(#245, docs/menu-permission-design.md 3.3). 권한 {@link Permission#ROLE_MANAGE}(역할·권한과 같은 관리자).
 * 법인은 세션에서만 꺼낸다. 다른 법인의 대메뉴 id 는 404. 모든 응답은 바뀐 뒤의 전체 트리다.
 * <ul>
 *   <li>GET    /api/admin/menus — 전체 트리(숨김·모듈 꺼짐·필수 표시 포함)</li>
 *   <li>POST   /api/admin/menus/groups — {name} 대메뉴 추가(201, 같은 이름 409)</li>
 *   <li>PUT    /api/admin/menus/groups/{groupId} — {name} 대메뉴 이름</li>
 *   <li>DELETE /api/admin/menus/groups/{groupId} — 빈 대메뉴 삭제(화면이 있으면 409)</li>
 *   <li>PUT    /api/admin/menus/items/{screenId} — {label, shortLabel, hidden} 화면 이름·숨김(필수 화면 숨김 400, 모르는 화면 404)</li>
 *   <li>PUT    /api/admin/menus/order — [{groupId, screenIds[]}] 대메뉴·화면 전체 순서(빠진·모르는 화면 400)</li>
 *   <li>GET    /api/admin/menus/changes?from=&to=&kind=&page= — 현재 법인 변경 기록(최근순, 50개씩, #252)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/admin/menus")
@Screen("menus")
public class MenuAdminController {

    private final MenuService service;
    private final MenuChangeLog changes;

    public MenuAdminController(MenuService service, MenuChangeLog changes) {
        this.service = service;
        this.changes = changes;
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @GetMapping
    public AdminMenu list(AuthUser user) {
        return service.adminMenu(user);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping("/groups")
    public ResponseEntity<AdminMenu> addGroup(@RequestBody GroupRequest req, AuthUser user) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addGroup(user, req));
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PutMapping("/groups/{groupId}")
    public AdminMenu renameGroup(@PathVariable long groupId, @RequestBody GroupRequest req, AuthUser user) {
        return service.renameGroup(user, groupId, req);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @DeleteMapping("/groups/{groupId}")
    public AdminMenu deleteGroup(@PathVariable long groupId, AuthUser user) {
        return service.deleteGroup(user, groupId);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PutMapping("/items/{screenId}")
    public AdminMenu updateItem(@PathVariable String screenId, @RequestBody ItemRequest req, AuthUser user) {
        return service.updateItem(user, screenId, req);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PutMapping("/order")
    public AdminMenu reorder(@RequestBody List<GroupOrder> req, AuthUser user) {
        return service.reorder(user, req);
    }

    /** 메뉴·화면 권한·역할 변경 기록(#252, 설계 6장). 메뉴 관리와 역할·권한 화면의 "변경 기록" 탭이 같이 쓴다. */
    @RequiresPermission(Permission.ROLE_MANAGE)
    @Screen({"menus", "tenantRoles"})
    @GetMapping("/changes")
    public ChangePage changes(@RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(required = false) String kind, @RequestParam(defaultValue = "0") int page, AuthUser user) {
        return changes.list(user, from, to, kind, page);
    }
}
