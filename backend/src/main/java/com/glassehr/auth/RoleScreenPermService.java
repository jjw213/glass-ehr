package com.glassehr.auth;

import com.glassehr.auth.TenantRoleService.RoleException;
import com.glassehr.auth.TenantRoleService.RoleView;
import com.glassehr.auth.TenantRoleService.RolesResponse;
import com.glassehr.auth.TenantRoleService.UserQuery;
import com.glassehr.menu.MenuChangeLog;
import com.glassehr.menu.MenuService;
import com.glassehr.menu.MenuService.AdminGroupView;
import com.glassehr.menu.ScreenCatalog;
import com.glassehr.menu.ScreenCatalog.ScreenDef;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 역할·권한 화면의 역할 × 화면 조회·저장·삭제 표(#251, docs/menu-permission-design.md 3.3·5.2). 현재 법인 기준.
 * <ul>
 *   <li>저장·삭제는 조회를 포함한다 — 저장·삭제가 켜진 칸은 조회도 켠 것으로 저장한다.</li>
 *   <li>잠금 방지(5.2): 그룹 관리자의 메뉴 관리·역할·권한 화면 조회·저장·삭제와 모든 역할의 홈·설정 조회는 뺄 수 없다(400).
 *       고객사에 활성 그룹 관리자가 한 명도 없으면 변경 자체를 거부한다(409).</li>
 *   <li>권한 변경은 그 역할 사용자의 다음 요청부터 반영된다(캐시 없음, {@link ScreenPermissions#load}).</li>
 * </ul>
 * 바뀐 칸이 있으면 같은 트랜잭션에서 변경 기록(menu_perm_change_log, #252)에 역할의 전후 화면 권한을 남긴다.
 */
@Service
public class RoleScreenPermService {

    static final String LOCK_GROUP_ADMIN = "그룹 관리자의 메뉴 관리·역할·권한 화면 권한은 뺄 수 없어요(관리 화면 잠금 방지)";
    static final String LOCK_ALWAYS_VIEW = "홈·설정 화면 조회는 모든 역할에 있어야 해요";
    static final String LOCK_NO_ADMIN = "활성 그룹 관리자가 없어 권한을 바꿀 수 없어요. 그룹 관리자를 먼저 지정해 주세요";

    private final JdbcTemplate jdbc;
    private final TenantRoleService roles;
    private final MenuService menus;
    private final MenuChangeLog changes;

    public RoleScreenPermService(JdbcTemplate jdbc, TenantRoleService roles, MenuService menus, MenuChangeLog changes) {
        this.jdbc = jdbc;
        this.roles = roles;
        this.menus = menus;
        this.changes = changes;
    }

    /** 화면 한 칸(요청·응답 공용). */
    public record ScreenPerm(String screenId, boolean view, boolean write, boolean delete) {
    }

    public record ScreenInfo(String screenId, String label, boolean moduleEnabled, boolean hidden) {
    }

    /** 대메뉴(메뉴 관리의 배치 순서). */
    public record ScreenGroup(String name, List<ScreenInfo> screens) {
    }

    /**
     * groups: 대메뉴별 화면, roles: 역할 코드 → 조회가 있는 화면 칸(고정 권한 미포함),
     * alwaysView: 모든 역할 고정 조회 화면, groupAdminAlways: 그룹 관리자 고정 조회·저장·삭제 화면.
     */
    public record ScreenPermsResponse(List<ScreenGroup> groups, Map<String, List<ScreenPerm>> roles,
            List<String> alwaysView, List<String> groupAdminAlways) {
    }

    /** changed: 바뀐 칸 수(화면 × 조회·저장·삭제), affectedUsers: 지금 법인에서 이 역할을 가진 계정 수. */
    public record SaveResult(String roleCode, List<ScreenPerm> perms, int changed, int affectedUsers) {
    }

    @Transactional(readOnly = true)
    public ScreenPermsResponse table(AuthUser user) {
        RolesResponse defs = roles.list(user);
        Map<String, Map<String, Set<ScreenAction>>> rows = ScreenPermissions.roleRows(jdbc, user.enterCd(),
                TenantRoleService.rolePerms(defs));
        Map<String, List<ScreenPerm>> byRole = new LinkedHashMap<>();
        for (RoleView r : defs.roles()) {
            byRole.put(r.roleCode(), toList(rows.getOrDefault(r.roleCode(), Map.of())));
        }
        List<ScreenGroup> groups = new ArrayList<>();
        for (AdminGroupView g : menus.layout(user).groups()) {
            groups.add(new ScreenGroup(g.name(), g.items().stream()
                    .map(i -> new ScreenInfo(i.screenId(), i.label(), i.moduleEnabled(), i.hidden())).toList()));
        }
        return new ScreenPermsResponse(List.copyOf(groups), byRole, ScreenPermissions.ALWAYS_VIEW,
                ScreenPermissions.GROUP_ADMIN_ALWAYS);
    }

    /** 그 역할의 현재 법인 화면 권한을 통째로 바꾼다. 요청에 없는 화면은 권한 없음. */
    @Transactional
    public SaveResult save(AuthUser user, String roleCode, List<ScreenPerm> req) {
        if (req == null) {
            throw new RoleException(HttpStatus.BAD_REQUEST, "요청 본문이 없어요");
        }
        roles.lockTenant(user.tenantId());
        RoleView role = roles.find(user, roleCode);
        Map<String, Set<ScreenAction>> next = normalize(role.roleCode(), req);
        if (activeGroupAdmins(user.tenantId()) == 0) {
            throw new RoleException(HttpStatus.CONFLICT, LOCK_NO_ADMIN);
        }
        RolesResponse defs = roles.list(user);
        Map<String, List<String>> rolePerms = TenantRoleService.rolePerms(defs);
        Map<String, Set<ScreenAction>> before = ScreenPermissions.roleRows(jdbc, user.enterCd(), rolePerms)
                .getOrDefault(role.roleCode(), Map.of());
        ScreenPermissions.materialize(jdbc, user.enterCd(), rolePerms);
        jdbc.update("DELETE FROM role_screen_perm WHERE enter_cd = ? AND role_code = ?", user.enterCd(), role.roleCode());
        ScreenPermissions.insert(jdbc, user.enterCd(), role.roleCode(), next);
        int affected = roles.users(user, new UserQuery(null, role.roleCode(), null, "empNo", false, 0, 1)).total();
        changes.record(user, MenuChangeLog.ROLE_SCREEN, role.roleCode(), toList(before), toList(next));
        return new SaveResult(role.roleCode(), toList(next), changedCells(before, next), affected);
    }

    /**
     * 요청 검사·정리(DB 없이). 모르는 화면·중복 400, 저장·삭제가 켜지면 조회도 켠다, 전부 꺼진 칸은 뺀다.
     * 잠금 방지(5.2) 칸을 빼려 하면 400.
     */
    static Map<String, Set<ScreenAction>> normalize(String roleCode, List<ScreenPerm> req) {
        Map<String, Set<ScreenAction>> out = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (ScreenPerm p : req) {
            if (p == null || p.screenId() == null || !ScreenCatalog.contains(p.screenId())) {
                throw new RoleException(HttpStatus.BAD_REQUEST, "모르는 화면이에요: " + (p == null ? null : p.screenId()));
            }
            if (!seen.add(p.screenId())) {
                throw new RoleException(HttpStatus.BAD_REQUEST, "같은 화면이 두 번 있어요: " + p.screenId());
            }
            if (!(p.view() || p.write() || p.delete())) {
                continue;
            }
            Set<ScreenAction> acts = EnumSet.of(ScreenAction.VIEW);
            if (p.write()) {
                acts.add(ScreenAction.WRITE);
            }
            if (p.delete()) {
                acts.add(ScreenAction.DELETE);
            }
            out.put(p.screenId(), acts);
        }
        for (String s : ScreenPermissions.ALWAYS_VIEW) {
            if (!out.containsKey(s)) {
                throw new RoleException(HttpStatus.BAD_REQUEST, LOCK_ALWAYS_VIEW);
            }
        }
        if (AuthUser.ROLE_GROUP_ADMIN.equals(roleCode)) {
            for (String s : ScreenPermissions.GROUP_ADMIN_ALWAYS) {
                if (!out.getOrDefault(s, Set.of()).containsAll(EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE, ScreenAction.DELETE))) {
                    throw new RoleException(HttpStatus.BAD_REQUEST, LOCK_GROUP_ADMIN);
                }
            }
        }
        // 화면 목록 순서로 정렬
        Map<String, Set<ScreenAction>> ordered = new LinkedHashMap<>();
        for (ScreenDef s : ScreenCatalog.ALL) {
            if (out.containsKey(s.id())) {
                ordered.put(s.id(), out.get(s.id()));
            }
        }
        return ordered;
    }

    /** 바뀐 칸 수(화면 × 동작). */
    static int changedCells(Map<String, Set<ScreenAction>> before, Map<String, Set<ScreenAction>> after) {
        int n = 0;
        for (ScreenDef s : ScreenCatalog.ALL) {
            Set<ScreenAction> b = before.getOrDefault(s.id(), Set.of());
            Set<ScreenAction> a = after.getOrDefault(s.id(), Set.of());
            for (ScreenAction act : List.of(ScreenAction.VIEW, ScreenAction.WRITE, ScreenAction.DELETE)) {
                if (b.contains(act) != a.contains(act)) {
                    n++;
                }
            }
        }
        return n;
    }

    static List<ScreenPerm> toList(Map<String, Set<ScreenAction>> acts) {
        List<ScreenPerm> out = new ArrayList<>();
        for (ScreenDef s : ScreenCatalog.ALL) {
            Set<ScreenAction> a = acts.get(s.id());
            if (a != null && a.contains(ScreenAction.VIEW)) {
                out.add(new ScreenPerm(s.id(), true, a.contains(ScreenAction.WRITE), a.contains(ScreenAction.DELETE)));
            }
        }
        return List.copyOf(out);
    }

    /** 고객사의 활성 그룹 관리자 계정 수(사용 중인 법인만, TenantRoleService.removeMember 와 같은 기준). */
    private int activeGroupAdmins(String tenantId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM app_user_role ur"
                + " JOIN app_user u ON u.enter_cd = ur.enter_cd AND u.login_id = ur.login_id"
                + " JOIN enter_company e ON e.enter_cd = ur.enter_cd"
                + " WHERE e.tenant_id = ? AND ur.role_code = ? AND u.active_yn = 'Y' AND e.use_yn = 'Y'", Integer.class,
                tenantId, AuthUser.ROLE_GROUP_ADMIN);
        return n == null ? 0 : n;
    }
}
