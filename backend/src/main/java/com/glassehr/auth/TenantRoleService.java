package com.glassehr.auth;

import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사별 역할·권한(#180, docs/saas-design.md 1장 T5). 테이블: V063 tenant_role·tenant_role_permission.
 * <ul>
 *   <li>권한 목록은 전체 공통·서버 고정({@link Permission}). 고객사는 역할을 만들고 권한을 고른다.</li>
 *   <li>고객사는 세션(AuthUser.tenantId)에서만 꺼낸다. 다른 고객사 역할 코드는 없는 것과 같다(404).</li>
 *   <li>기본 역할(공통 역할 복사본)은 지울 수 없다. 권한 수정 가능 여부는 역할별(perm_editable_yn, GROUP_ADMIN·자동 역할 불가).</li>
 *   <li>사용 중인 역할은 지울 수 없다(사용처는 {@link #members}).</li>
 *   <li>사용자 역할 부여·회수는 세션의 현재 법인 계정만 한다(다른 법인은 법인 전환 후). 자동 역할(DEPT_HEAD·EMPLOYEE)은 부여하지 않는다.</li>
 *   <li>마지막(사용 중인 계정 기준) GROUP_ADMIN 은 회수할 수 없다 — 고객사가 역할·법인 관리를 영영 못 하게 되는 것을 막는다.</li>
 * </ul>
 */
@Service
public class TenantRoleService {

    static final int MAX_NAME = 50;
    static final String CUSTOM_PREFIX = "CUSTOM_";
    /** 직접 부여하지 않고 계산되는 역할(V013 ck_app_user_role_assignable). */
    static final Set<String> COMPUTED = Set.of(AuthUser.ROLE_DEPT_HEAD, AuthUser.ROLE_EMPLOYEE);

    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 200;

    private final JdbcTemplate jdbc;
    private final OrgDeptService org;

    private final com.glassehr.menu.MenuChangeLog changes;

    public TenantRoleService(JdbcTemplate jdbc, OrgDeptService org, com.glassehr.menu.MenuChangeLog changes) {
        this.jdbc = jdbc;
        this.org = org;
        this.changes = changes;
    }

    /** 변경 기록(#252)의 역할 정의 전후: 이름·기능 권한. */
    public record RoleSnap(String roleName, List<String> permissions) {
        static RoleSnap of(RoleView r) {
            return new RoleSnap(r.roleName(), r.permissions().stream().sorted().toList());
        }
    }

    /** 변경 기록(#252)의 역할 부여: 현재 법인의 계정 아이디. */
    public record MemberSnap(String loginId) {
    }

    /** 사번별 권한 목록의 권한 한 줄. fromRoles: 이 권한을 준 역할 코드(역할 표 순서). */
    public record UserPermission(String permCode, String permName, List<String> fromRoles) {
    }

    /**
     * 사번별 권한 목록 한 행(#253). 개인정보는 사번·이름·부서까지만. 사원이 연결되지 않은 계정은 사번·이름·부서가 null.
     * roles 는 자동 역할(EMPLOYEE·DEPT_HEAD)을 포함한 실제 역할(역할 표 순서).
     */
    public record UserRow(String loginId, String empNo, String empName, String deptName, boolean active,
            List<String> roles, List<UserPermission> permissions, List<UserScreen> screens) {
    }

    public record UserPage(List<UserRow> rows, int total, int page, int size) {
    }

    /** 검색·필터·정렬·페이지 조건. sort: empNo|name|permCount, desc 면 내림차순. page 는 0부터. */
    public record UserQuery(String q, String role, String perm, String sort, boolean desc, int page, int size) {
    }

    /** 계정 원본(현재 법인의 app_user + 연결 사원). */
    record Account(String loginId, boolean active, Long empId, String empNo, String empName, Long deptId) {
    }

    /** userCount: 이 역할을 부여받은 계정 수(고객사의 모든 법인). 자동 역할이면 null. */
    public record RoleView(String roleCode, String roleName, boolean builtin, boolean permEditable, boolean computed,
            List<String> permissions, Integer userCount) {
    }

    public record PermissionView(String permCode, String permName) {
    }

    public record RolesResponse(List<RoleView> roles, List<PermissionView> permissions) {
    }

    /**
     * 역할 추가·수정 요청. permissions 가 null 이면(수정 때) 권한은 그대로 둔다.
     * copyFrom(추가 때만): 원본 역할 코드 — 원본의 화면 권한(모든 법인)을 복사하고, permissions 가 null 이면 기능 권한도 복사한다(#251).
     */
    public record SaveRequest(String roleName, List<String> permissions, String copyFrom) {
        public SaveRequest(String roleName, List<String> permissions) {
            this(roleName, permissions, null);
        }
    }

    /** 사번별 권한 목록의 화면 한 줄(#251). fromRoles: 조회 권한을 준 역할 코드. 비면 모든 사용자 고정 권한(홈·설정). */
    public record UserScreen(String screenId, String label, boolean view, boolean write, boolean delete,
            List<String> fromRoles) {
    }

    public record MemberRequest(String loginId) {
    }

    public record Member(String enterCd, String enterName, String loginId, boolean active) {
    }

    public static class RoleException extends RuntimeException {
        private final HttpStatus status;

        RoleException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    /**
     * 새 고객사에 공통 역할(app_role·app_role_permission)을 기본 역할로 복사한다(V063 과 같은 규칙).
     * 고객사를 만드는 곳(운영자 콘솔 고객사 생성 — 후속 이슈)과 테스트가 쓴다.
     */
    public static void copyDefaults(JdbcTemplate jdbc, String tenantId) {
        jdbc.update("INSERT INTO tenant_role (tenant_id, role_code, role_name, sort_order, builtin_yn, perm_editable_yn)"
                + " SELECT ?, role_code, role_name, sort_order, 'Y',"
                + " CASE WHEN role_code IN ('GROUP_ADMIN', 'DEPT_HEAD', 'EMPLOYEE') THEN 'N' ELSE 'Y' END FROM app_role",
                tenantId);
        jdbc.update("INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code)"
                + " SELECT ?, role_code, perm_code FROM app_role_permission", tenantId);
    }

    @Transactional(readOnly = true)
    public RolesResponse list(AuthUser user) {
        Map<String, List<String>> perms = new LinkedHashMap<>();
        jdbc.query("SELECT role_code, perm_code FROM tenant_role_permission WHERE tenant_id = ? ORDER BY perm_code",
                rs -> {
                    perms.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }, user.tenantId());
        Map<String, Integer> counts = new LinkedHashMap<>();
        jdbc.query("SELECT ur.role_code, COUNT(*) FROM app_user_role ur JOIN enter_company e ON e.enter_cd = ur.enter_cd"
                + " WHERE e.tenant_id = ? GROUP BY ur.role_code", rs -> {
                    counts.put(rs.getString(1), rs.getInt(2));
                }, user.tenantId());
        List<RoleView> roles = jdbc.query("SELECT role_code, role_name, builtin_yn, perm_editable_yn FROM tenant_role"
                + " WHERE tenant_id = ? ORDER BY sort_order, role_code", (rs, i) -> {
                    String code = rs.getString(1);
                    boolean computed = COMPUTED.contains(code);
                    return new RoleView(code, rs.getString(2), "Y".equals(rs.getString(3)), "Y".equals(rs.getString(4)),
                            computed, perms.getOrDefault(code, List.of()), computed ? null : counts.getOrDefault(code, 0));
                }, user.tenantId());
        Set<String> known = new TreeSet<>();
        Arrays.stream(Permission.values()).forEach(p -> known.add(p.name()));
        List<PermissionView> all = jdbc.query("SELECT perm_code, perm_name FROM app_permission ORDER BY perm_code",
                (rs, i) -> new PermissionView(rs.getString(1), rs.getString(2)));
        // 서버 코드에 없는 권한은 고를 수 없게 한다.
        return new RolesResponse(roles, all.stream().filter(p -> known.contains(p.permCode()))
                .sorted(Comparator.comparingInt(p -> Permission.valueOf(p.permCode()).ordinal())).toList());
    }

    @Transactional
    public RoleView create(AuthUser user, SaveRequest req) {
        if (req == null) {
            throw new RoleException(HttpStatus.BAD_REQUEST, "요청 본문이 없어요");
        }
        String name = name(req.roleName());
        lockTenant(user.tenantId());
        RolesResponse defs = list(user);
        RoleView source = null;
        if (req.copyFrom() != null && !req.copyFrom().isBlank()) {
            source = defs.roles().stream().filter(r -> r.roleCode().equals(req.copyFrom())).findFirst()
                    .orElseThrow(() -> new RoleException(HttpStatus.NOT_FOUND, "복사할 역할을 찾을 수 없어요"));
        }
        List<String> rawPerms = req.permissions() != null ? req.permissions()
                : source != null ? source.permissions().stream().filter(p -> isKnown(p)).toList() : List.of();
        Set<String> perms = permissions(rawPerms);
        checkNameFree(user.tenantId(), name, null);
        Integer next = jdbc.queryForObject("SELECT NVL(MAX(CASE WHEN REGEXP_LIKE(role_code, '^CUSTOM_[0-9]+$')"
                + " THEN TO_NUMBER(SUBSTR(role_code, 8)) END), 0) + 1 FROM tenant_role WHERE tenant_id = ?",
                Integer.class, user.tenantId());
        Integer sort = jdbc.queryForObject("SELECT NVL(MAX(sort_order), 0) + 10 FROM tenant_role WHERE tenant_id = ?",
                Integer.class, user.tenantId());
        String code = CUSTOM_PREFIX + String.format("%03d", next == null ? 1 : next);
        jdbc.update("INSERT INTO tenant_role (tenant_id, role_code, role_name, sort_order, builtin_yn, perm_editable_yn)"
                + " VALUES (?, ?, ?, ?, 'N', 'Y')", user.tenantId(), code, name, sort == null ? 10 : sort);
        insertPerms(user.tenantId(), code, perms);
        if (source != null) {
            ScreenPermissions.copyRole(jdbc, user.tenantId(), source.roleCode(), code, rolePerms(defs));
        } else {
            ScreenPermissions.resetRole(jdbc, user.tenantId(), code, perms);
        }
        RoleView created = find(user, code);
        changes.record(user, com.glassehr.menu.MenuChangeLog.ROLE, code, null, RoleSnap.of(created));
        return created;
    }

    @Transactional
    public RoleView update(AuthUser user, String roleCode, SaveRequest req) {
        if (req == null) {
            throw new RoleException(HttpStatus.BAD_REQUEST, "요청 본문이 없어요");
        }
        String name = name(req.roleName());
        lockTenant(user.tenantId());
        // 잠금을 기다린 요청은 선행 요청이 커밋한 최신 권한을 기준으로 변경 여부를 판단해야 한다.
        RoleView role = find(user, roleCode);
        checkNameFree(user.tenantId(), name, role.roleCode());
        if (req.permissions() != null) {
            Set<String> perms = permissions(req.permissions());
            if (!perms.equals(new TreeSet<>(role.permissions()))) {
                if (!role.permEditable()) {
                    throw new RoleException(HttpStatus.CONFLICT, "이 역할은 권한을 바꿀 수 없어요");
                }
                jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ? AND role_code = ?",
                        user.tenantId(), role.roleCode());
                insertPerms(user.tenantId(), role.roleCode(), perms);
                // 화면 권한은 역할·권한 화면의 화면별 표에서 직접 정하므로 기능 권한을 바꿔도 다시 만들지 않는다(#251).
            }
        }
        jdbc.update("UPDATE tenant_role SET role_name = ?, updated_at = SYSTIMESTAMP WHERE tenant_id = ? AND role_code = ?",
                name, user.tenantId(), role.roleCode());
        RoleView updated = find(user, role.roleCode());
        changes.record(user, com.glassehr.menu.MenuChangeLog.ROLE, role.roleCode(), RoleSnap.of(role),
                RoleSnap.of(updated));
        return updated;
    }

    @Transactional
    public void delete(AuthUser user, String roleCode) {
        RoleView role = find(user, roleCode);
        if (role.builtin()) {
            throw new RoleException(HttpStatus.CONFLICT, "기본 역할은 지울 수 없어요");
        }
        lockTenant(user.tenantId());
        int used = countUsers(user.tenantId(), role.roleCode());
        if (used > 0) {
            throw new RoleException(HttpStatus.CONFLICT, "사용 중인 역할이에요(" + used + "명). 사용처에서 먼저 빼 주세요");
        }
        jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ? AND role_code = ?", user.tenantId(),
                role.roleCode());
        ScreenPermissions.deleteRole(jdbc, user.tenantId(), role.roleCode());
        jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ? AND role_code = ?", user.tenantId(), role.roleCode());
        changes.record(user, com.glassehr.menu.MenuChangeLog.ROLE, role.roleCode(), RoleSnap.of(role), null);
    }

    /** 사용처: 이 역할을 부여받은 계정(고객사의 모든 법인). */
    @Transactional(readOnly = true)
    public List<Member> members(AuthUser user, String roleCode) {
        RoleView role = find(user, roleCode);
        return jdbc.query("SELECT u.enter_cd, e.enter_name, u.login_id, u.active_yn FROM app_user_role ur"
                + " JOIN app_user u ON u.enter_cd = ur.enter_cd AND u.login_id = ur.login_id"
                + " JOIN enter_company e ON e.enter_cd = ur.enter_cd"
                + " WHERE e.tenant_id = ? AND ur.role_code = ? ORDER BY e.sort_order, u.enter_cd, u.login_id",
                (rs, i) -> new Member(rs.getString(1), rs.getString(2), rs.getString(3), "Y".equals(rs.getString(4))),
                user.tenantId(), role.roleCode());
    }

    /**
     * 사번별 권한 목록(#253): 세션의 현재 법인 계정만. 실제 역할·권한은 {@link EffectiveRoles}(로그인 해석과 같은 규칙)로
     * 계산하고, 부서장 여부는 그 법인의 오늘 조직도에서 본다. 역할 권한은 세션 고객사의 역할 정의에서만 읽는다.
     */
    @Transactional(readOnly = true)
    public UserPage users(AuthUser user, UserQuery query) {
        RolesResponse defs = list(user);
        List<Account> accounts = jdbc.query("SELECT u.login_id, u.active_yn, u.emp_id, e.emp_no, e.emp_name,"
                + " e.current_dept_id FROM app_user u"
                + " LEFT JOIN employee e ON e.enter_cd = u.enter_cd AND e.emp_id = u.emp_id"
                + " WHERE u.enter_cd = ?", (rs, i) -> new Account(rs.getString(1), "Y".equals(rs.getString(2)),
                        longOrNull(rs, 3), rs.getString(4), rs.getString(5), longOrNull(rs, 6)), user.enterCd());
        Map<String, List<String>> grants = new HashMap<>();
        jdbc.query("SELECT login_id, role_code FROM app_user_role WHERE enter_cd = ?",
                rs -> {
                    grants.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }, user.enterCd());
        OrgTree tree = org.tree(user.enterCd(), org.today());
        Map<Long, String> deptNames = new HashMap<>();
        collectNames(tree.roots(), deptNames);
        Map<String, Map<String, Set<ScreenAction>>> screens = ScreenPermissions.roleRows(jdbc, user.enterCd(),
                rolePerms(defs));
        Set<String> hidden = ScreenPermissions.hidden(jdbc, user.enterCd());
        List<UserRow> rows = new ArrayList<>();
        for (Account a : accounts) {
            boolean head = a.empId() != null && !DeptScope.managedBy(tree, a.empId()).isEmpty();
            rows.add(row(a, grants.getOrDefault(a.loginId(), List.of()), head,
                    a.deptId() == null ? null : deptNames.get(a.deptId()), defs, screens, hidden));
        }
        return page(rows, query);
    }

    /** 역할 코드 → 그 역할의 기능 권한 코드(역할 표 순서). */
    static Map<String, List<String>> rolePerms(RolesResponse defs) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        defs.roles().forEach(r -> out.put(r.roleCode(), r.permissions()));
        return out;
    }

    private static boolean isKnown(String perm) {
        return Arrays.stream(Permission.values()).anyMatch(p -> p.name().equals(perm));
    }

    static UserRow row(Account a, List<String> granted, boolean deptHead, String deptName, RolesResponse defs) {
        return row(a, granted, deptHead, deptName, defs, Map.of(), Set.of());
    }

    /**
     * 한 계정의 실제 역할·권한과 권한별 출처 역할. 역할·권한 순서는 역할 표·권한 목록 순서.
     * 화면 권한은 역할 행의 합에서 숨긴 화면을 빼고 고정 권한(홈·설정 조회, 그룹 관리자의 메뉴 관리·역할·권한)을 더한다
     * — {@link ScreenPermissions#load} 와 같은 규칙(#251).
     */
    static UserRow row(Account a, List<String> granted, boolean deptHead, String deptName, RolesResponse defs,
            Map<String, Map<String, Set<ScreenAction>>> roleScreens, Set<String> hidden) {
        Set<String> effective = EffectiveRoles.roles(granted, deptHead);
        List<String> roles = new ArrayList<>();
        Map<String, List<String>> sources = new HashMap<>();
        for (RoleView r : defs.roles()) {
            if (!effective.contains(r.roleCode())) {
                continue;
            }
            roles.add(r.roleCode());
            for (String p : r.permissions()) {
                sources.computeIfAbsent(p, k -> new ArrayList<>()).add(r.roleCode());
            }
        }
        // 고객사 역할 정의에 없는 역할 코드는 아무 권한도 주지 않지만 화면에서 보이도록 뒤에 붙인다.
        effective.stream().filter(c -> !roles.contains(c)).sorted().forEach(roles::add);
        Set<Permission> perms = EffectiveRoles.permissions(sources.keySet());
        List<UserPermission> out = new ArrayList<>();
        for (PermissionView p : defs.permissions()) {
            if (perms.contains(Permission.valueOf(p.permCode()))) {
                out.add(new UserPermission(p.permCode(), p.permName(), List.copyOf(sources.get(p.permCode()))));
            }
        }
        return new UserRow(a.loginId(), a.empNo(), a.empName(), deptName, a.active(), List.copyOf(roles), List.copyOf(out),
                userScreens(roles, roleScreens, hidden));
    }

    static List<UserScreen> userScreens(List<String> roles, Map<String, Map<String, Set<ScreenAction>>> roleScreens,
            Set<String> hidden) {
        Map<String, Set<ScreenAction>> acts = new HashMap<>();
        Map<String, List<String>> from = new HashMap<>();
        for (String role : roles) {
            roleScreens.getOrDefault(role, Map.of()).forEach((screen, a) -> {
                if (hidden.contains(screen) || !a.contains(ScreenAction.VIEW)) {
                    return;
                }
                acts.computeIfAbsent(screen, k -> java.util.EnumSet.noneOf(ScreenAction.class)).addAll(a);
                from.computeIfAbsent(screen, k -> new ArrayList<>()).add(role);
            });
        }
        Map<String, Set<ScreenAction>> fixed = ScreenPermissions.withFixed(acts, Set.copyOf(roles));
        List<UserScreen> out = new ArrayList<>();
        for (com.glassehr.menu.ScreenCatalog.ScreenDef s : com.glassehr.menu.ScreenCatalog.ALL) {
            Set<ScreenAction> a = fixed.get(s.id());
            if (a == null || !a.contains(ScreenAction.VIEW)) {
                continue;
            }
            List<String> src = new ArrayList<>(from.getOrDefault(s.id(), List.of()));
            if (ScreenPermissions.GROUP_ADMIN_ALWAYS.contains(s.id()) && roles.contains(AuthUser.ROLE_GROUP_ADMIN)
                    && !src.contains(AuthUser.ROLE_GROUP_ADMIN)) {
                src.add(AuthUser.ROLE_GROUP_ADMIN);
            }
            out.add(new UserScreen(s.id(), s.label(), true, a.contains(ScreenAction.WRITE), a.contains(ScreenAction.DELETE),
                    List.copyOf(src)));
        }
        return List.copyOf(out);
    }

    /** 검색(이름·사번·아이디, 대소문자 무시)·역할·권한 필터·정렬 후 페이지를 자른다. */
    static UserPage page(List<UserRow> all, UserQuery q) {
        String needle = q.q() == null ? "" : q.q().strip().toLowerCase(Locale.ROOT);
        String role = blankToNull(q.role());
        String perm = blankToNull(q.perm());
        Comparator<UserRow> byLogin = Comparator.comparing(UserRow::loginId);
        Comparator<String> text = Comparator.nullsLast(Comparator.naturalOrder());
        Comparator<UserRow> order = switch (q.sort() == null ? "empNo" : q.sort()) {
            case "name" -> Comparator.comparing(UserRow::empName, text);
            case "permCount" -> Comparator.comparingInt(r -> r.permissions().size());
            default -> Comparator.comparing(UserRow::empNo, text);
        };
        if (q.desc()) {
            order = order.reversed();
        }
        List<UserRow> hit = all.stream()
                .filter(r -> needle.isEmpty() || contains(r.empName(), needle) || contains(r.empNo(), needle)
                        || contains(r.loginId(), needle))
                .filter(r -> role == null || r.roles().contains(role))
                .filter(r -> perm == null || r.permissions().stream().anyMatch(p -> p.permCode().equals(perm)))
                .sorted(order.thenComparing(byLogin)).toList();
        int size = q.size() <= 0 ? DEFAULT_PAGE_SIZE : Math.min(q.size(), MAX_PAGE_SIZE);
        int page = Math.max(q.page(), 0);
        int from = Math.min(page * size, hit.size());
        return new UserPage(hit.subList(from, Math.min(from + size, hit.size())), hit.size(), page, size);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static Long longOrNull(java.sql.ResultSet rs, int col) throws java.sql.SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    /**
     * 그 계정을 뺀, 고객사의 사용 중 GROUP_ADMIN 계정 수(사용 중 법인 기준). 역할 회수와 계정 사용 중지(#444)가 같은 규칙으로
     * 마지막 그룹 관리자를 지킨다. 호출자가 먼저 {@link #lockTenant} 로 고객사 행을 잠근다.
     */
    int otherActiveGroupAdmins(String tenantId, String enterCd, String loginId) {
        Integer others = jdbc.queryForObject("SELECT COUNT(*) FROM app_user_role ur"
                + " JOIN app_user u ON u.enter_cd = ur.enter_cd AND u.login_id = ur.login_id"
                + " JOIN enter_company e ON e.enter_cd = ur.enter_cd"
                + " WHERE e.tenant_id = ? AND ur.role_code = ? AND u.active_yn = 'Y' AND e.use_yn = 'Y'"
                + " AND NOT (ur.enter_cd = ? AND ur.login_id = ?)", Integer.class,
                tenantId, AuthUser.ROLE_GROUP_ADMIN, enterCd, loginId);
        return others == null ? 0 : others;
    }

    static void collectNames(List<DeptNode> nodes, Map<Long, String> out) {
        for (DeptNode n : nodes) {
            out.put(n.deptId(), n.name());
            collectNames(n.children(), out);
        }
    }

    /** 현재 법인 계정에 역할을 준다. 이미 있으면 그대로. */
    @Transactional
    public List<Member> addMember(AuthUser user, String roleCode, MemberRequest req) {
        // 삭제의 사용 여부 검사와 역할 부여가 엇갈리지 않도록 같은 고객사 행으로 직렬화한다.
        lockTenant(user.tenantId());
        RoleView role = assignable(user, roleCode);
        String loginId = loginIdOf(user, req == null ? null : req.loginId());
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM app_user_role WHERE enter_cd = ? AND login_id = ?"
                + " AND role_code = ?", Integer.class, user.enterCd(), loginId, role.roleCode());
        if (has == null || has == 0) {
            jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, ?)", user.enterCd(),
                    loginId, role.roleCode());
            changes.record(user, com.glassehr.menu.MenuChangeLog.ROLE_MEMBER, role.roleCode(), null,
                    new MemberSnap(loginId));
        }
        return members(user, role.roleCode());
    }

    /** 현재 법인 계정에서 역할을 뺀다. 마지막 GROUP_ADMIN 은 뺄 수 없다. */
    @Transactional
    public List<Member> removeMember(AuthUser user, String roleCode, String loginIdRaw) {
        RoleView role = assignable(user, roleCode);
        String loginId = loginIdOf(user, loginIdRaw);
        // 동시에 두 그룹 관리자를 빼는 경우도 막도록 고객사 행을 잠그고 센다.
        lockTenant(user.tenantId());
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM app_user_role WHERE enter_cd = ? AND login_id = ?"
                + " AND role_code = ?", Integer.class, user.enterCd(), loginId, role.roleCode());
        if (has == null || has == 0) {
            throw new RoleException(HttpStatus.NOT_FOUND, "이 역할을 가진 계정이 아니에요");
        }
        if (AuthUser.ROLE_GROUP_ADMIN.equals(role.roleCode())
                && otherActiveGroupAdmins(user.tenantId(), user.enterCd(), loginId) == 0) {
            throw new RoleException(HttpStatus.CONFLICT, "마지막 그룹 관리자는 뺄 수 없어요. 다른 계정에 먼저 주세요");
        }
        jdbc.update("DELETE FROM app_user_role WHERE enter_cd = ? AND login_id = ? AND role_code = ?", user.enterCd(),
                loginId, role.roleCode());
        changes.record(user, com.glassehr.menu.MenuChangeLog.ROLE_MEMBER, role.roleCode(), new MemberSnap(loginId), null);
        return members(user, role.roleCode());
    }

    RoleView find(AuthUser user, String roleCode) {
        if (roleCode == null) {
            throw new RoleException(HttpStatus.NOT_FOUND, "역할을 찾을 수 없어요");
        }
        return list(user).roles().stream().filter(r -> r.roleCode().equals(roleCode)).findFirst()
                .orElseThrow(() -> new RoleException(HttpStatus.NOT_FOUND, "역할을 찾을 수 없어요"));
    }

    private RoleView assignable(AuthUser user, String roleCode) {
        RoleView role = find(user, roleCode);
        if (role.computed()) {
            throw new RoleException(HttpStatus.BAD_REQUEST, "자동으로 붙는 역할은 직접 주거나 뺄 수 없어요");
        }
        return role;
    }

    /** 현재 법인의 계정만. 다른 법인·고객사 계정은 없는 것과 같다(404). */
    private String loginIdOf(AuthUser user, String raw) {
        String loginId = raw == null ? "" : raw.strip();
        if (loginId.isEmpty()) {
            throw new RoleException(HttpStatus.BAD_REQUEST, "아이디를 입력해 주세요");
        }
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enter_cd = ? AND login_id = ?",
                Integer.class, user.enterCd(), loginId);
        if (n == null || n == 0) {
            throw new RoleException(HttpStatus.NOT_FOUND, "지금 법인에서 그 아이디를 찾을 수 없어요");
        }
        return loginId;
    }

    private int countUsers(String tenantId, String roleCode) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM app_user_role ur JOIN enter_company e"
                + " ON e.enter_cd = ur.enter_cd WHERE e.tenant_id = ? AND ur.role_code = ?", Integer.class, tenantId,
                roleCode);
        return n == null ? 0 : n;
    }

    void lockTenant(String tenantId) {
        jdbc.queryForObject("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class, tenantId);
    }

    private void checkNameFree(String tenantId, String name, String exceptCode) {
        Integer n = exceptCode == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM tenant_role WHERE tenant_id = ? AND role_name = ?",
                        Integer.class, tenantId, name)
                : jdbc.queryForObject("SELECT COUNT(*) FROM tenant_role WHERE tenant_id = ? AND role_name = ?"
                        + " AND role_code <> ?", Integer.class, tenantId, name, exceptCode);
        if (n != null && n > 0) {
            throw new RoleException(HttpStatus.CONFLICT, "같은 이름의 역할이 이미 있어요");
        }
    }

    private void insertPerms(String tenantId, String roleCode, Set<String> perms) {
        for (String p : perms) {
            jdbc.update("INSERT INTO tenant_role_permission (tenant_id, role_code, perm_code) VALUES (?, ?, ?)", tenantId,
                    roleCode, p);
        }
    }

    static String name(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > MAX_NAME) {
            throw new RoleException(HttpStatus.BAD_REQUEST, "역할 이름은 1~" + MAX_NAME + "자로 입력해 주세요");
        }
        return name;
    }

    /** 서버가 아는 권한 코드만 받는다. */
    static Set<String> permissions(List<String> raw) {
        Set<String> out = new TreeSet<>();
        for (String p : raw) {
            try {
                out.add(Permission.valueOf(p == null ? "" : p).name());
            } catch (IllegalArgumentException e) {
                throw new RoleException(HttpStatus.BAD_REQUEST, "모르는 권한이에요: " + p);
            }
        }
        return out;
    }
}
