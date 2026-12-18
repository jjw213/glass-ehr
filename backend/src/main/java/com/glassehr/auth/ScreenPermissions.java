package com.glassehr.auth;

import com.glassehr.menu.ScreenCatalog;
import com.glassehr.menu.ScreenCatalog.ScreenDef;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 역할별 화면 권한(role_screen_perm, #247, docs/menu-permission-design.md 3.2·3.5·5.2).
 * <ul>
 *   <li>사용자 권한 = 현재 법인에서 사용자 역할 행의 합집합. 숨긴 화면(menu_item.hidden_yn)은 모든 역할에 권한이 없다(2장).</li>
 *   <li>행이 하나도 없는 법인(마이그레이션 뒤 테스트·시드로 만든 법인)은 첫 배포 초기값 규칙({@link ScreenCatalog.Rule})으로
 *       본다(MenuService 의 메뉴 기본값과 같은 방식).</li>
 *   <li>잠금 방지(5.2): 필수 화면 home·settings 조회는 모두, GROUP_ADMIN 은 menus·tenantRoles 조회·저장·삭제를 항상 가진다.</li>
 * </ul>
 * 캐시를 두지 않아 권한 변경은 다음 요청부터 반영된다.
 */
@Component
public class ScreenPermissions {

    private static final Set<ScreenAction> ALL = Collections.unmodifiableSet(
            EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE, ScreenAction.DELETE));
    private static final Set<ScreenAction> VIEW_ONLY = Collections.unmodifiableSet(EnumSet.of(ScreenAction.VIEW));
    /** 모든 역할이 항상 조회하는 필수 화면(5.2). */
    static final List<String> ALWAYS_VIEW = List.of("home", "settings");
    /** GROUP_ADMIN 이 모든 법인에서 항상 조회·저장·삭제하는 화면(5.2). */
    static final List<String> GROUP_ADMIN_ALWAYS = List.of("menus", "tenantRoles");

    private final JdbcTemplate jdbc;

    public ScreenPermissions(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 역할 하나(또는 역할 합)와 권한으로 초기값 규칙을 적용한 화면별 동작. 고정 권한(5.2)은 넣지 않는다. */
    static Map<String, Set<ScreenAction>> byRule(Set<String> roles, Set<Permission> perms) {
        Map<String, Set<ScreenAction>> out = new LinkedHashMap<>();
        for (ScreenDef s : ScreenCatalog.ALL) {
            if (s.rule().write(roles, perms)) {
                out.put(s.id(), ALL);
            } else if (s.rule().view(roles, perms)) {
                out.put(s.id(), VIEW_ONLY);
            }
        }
        return out;
    }

    /**
     * 사용자 역할·권한 합으로 초기값 규칙 + 고정 권한. 역할마다 적용한 뒤 합친 것과 같다(nav.ts navFor 가 사용자 단위로 같은 결과,
     * 설계 3.5). 행이 없는 법인과 DB 를 쓰지 않는 화면 테스트 슬라이스가 쓴다.
     */
    public static Map<String, Set<ScreenAction>> defaultsForUser(Set<String> roles, Set<Permission> perms) {
        return withFixed(byRule(roles, perms), roles);
    }

    static Map<String, Set<ScreenAction>> withFixed(Map<String, Set<ScreenAction>> base, Set<String> roles) {
        Map<String, Set<ScreenAction>> out = new LinkedHashMap<>();
        base.forEach((k, v) -> out.put(k, EnumSet.copyOf(v)));
        for (String s : ALWAYS_VIEW) {
            out.computeIfAbsent(s, k -> EnumSet.noneOf(ScreenAction.class)).add(ScreenAction.VIEW);
        }
        if (roles.contains(AuthUser.ROLE_GROUP_ADMIN)) {
            for (String s : GROUP_ADMIN_ALWAYS) {
                out.computeIfAbsent(s, k -> EnumSet.noneOf(ScreenAction.class)).addAll(ALL);
            }
        }
        return out;
    }

    /** 현재 법인에서 사용자의 화면별 동작(역할 행 합, 숨긴 화면 제외, 고정 권한 포함). */
    public Map<String, Set<ScreenAction>> load(String enterCd, Set<String> roles, Set<Permission> perms) {
        Map<String, Set<ScreenAction>> base = new LinkedHashMap<>();
        if (!roles.isEmpty()) {
            List<Object> args = new ArrayList<>();
            args.add(enterCd);
            args.addAll(roles);
            String marks = String.join(",", Collections.nCopies(roles.size(), "?"));
            jdbc.query("SELECT screen_id, view_yn, write_yn, delete_yn FROM role_screen_perm WHERE enter_cd = ?"
                    + " AND role_code IN (" + marks + ")", rs -> {
                        Set<ScreenAction> acts = base.computeIfAbsent(rs.getString(1), k -> EnumSet.noneOf(ScreenAction.class));
                        if ("Y".equals(rs.getString(2))) {
                            acts.add(ScreenAction.VIEW);
                        }
                        if ("Y".equals(rs.getString(3))) {
                            acts.add(ScreenAction.WRITE);
                        }
                        if ("Y".equals(rs.getString(4))) {
                            acts.add(ScreenAction.DELETE);
                        }
                    }, args.toArray());
        }
        if (base.isEmpty() && !hasRows(enterCd)) {
            base.putAll(byRule(roles, perms));
        }
        for (String hidden : jdbc.queryForList("SELECT screen_id FROM menu_item WHERE enter_cd = ? AND hidden_yn = 'Y'",
                String.class, enterCd)) {
            base.remove(hidden);
        }
        return withFixed(base, roles);
    }

    private boolean hasRows(String enterCd) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM role_screen_perm WHERE enter_cd = ? AND ROWNUM = 1",
                Integer.class, enterCd);
        return n != null && n > 0;
    }

    /**
     * 역할의 기능 권한이 바뀌었을 때(역할 추가·권한 수정) 그 고객사 모든 법인의 그 역할 화면 권한을 초기값 규칙으로 다시 만든다.
     * 역할별 화면 권한을 직접 고치는 화면(메뉴권한 후속 이슈)이 생기기 전까지 지금과 같은 메뉴·API 동작을 지키기 위함이다.
     */
    public static void resetRole(JdbcTemplate jdbc, String tenantId, String roleCode, Set<String> permCodes) {
        Set<Permission> perms = EnumSet.noneOf(Permission.class);
        for (String p : permCodes) {
            try {
                perms.add(Permission.valueOf(p));
            } catch (IllegalArgumentException e) {
                // 코드에 없는 권한은 무시한다(DbAuthUserResolver 와 같은 규칙).
            }
        }
        Map<String, Set<ScreenAction>> rule = byRule(Set.of(roleCode), perms);
        List<String> enters = jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE tenant_id = ?", String.class,
                tenantId);
        for (String enter : enters) {
            jdbc.update("DELETE FROM role_screen_perm WHERE enter_cd = ? AND role_code = ?", enter, roleCode);
            List<Object[]> rows = new ArrayList<>();
            rule.forEach((screen, acts) -> {
                String w = acts.contains(ScreenAction.WRITE) ? "Y" : "N";
                String d = acts.contains(ScreenAction.DELETE) ? "Y" : "N";
                rows.add(new Object[] {enter, roleCode, screen, w, d});
            });
            if (!rows.isEmpty()) {
                jdbc.batchUpdate("INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)"
                        + " VALUES (?, ?, ?, 'Y', ?, ?)", rows);
            }
        }
    }

    /** 역할을 지우면 그 고객사 모든 법인의 화면 권한 행도 지운다(설계 1장). */
    public static void deleteRole(JdbcTemplate jdbc, String tenantId, String roleCode) {
        jdbc.update("DELETE FROM role_screen_perm WHERE role_code = ? AND enter_cd IN"
                + " (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)", roleCode, tenantId);
    }

    /**
     * 새 법인 생성 때 원본 법인의 화면 권한을 복사한다(설계 1장). 대상 법인 고객사의 tenant_role 에 없는 역할 코드는 건너뛴다.
     *
     * @return 복사한 행 수
     */
    public static int copy(JdbcTemplate jdbc, String source, String target) {
        return jdbc.update("INSERT INTO role_screen_perm (enter_cd, role_code, screen_id, view_yn, write_yn, delete_yn)"
                + " SELECT ?, p.role_code, p.screen_id, p.view_yn, p.write_yn, p.delete_yn FROM role_screen_perm p"
                + " WHERE p.enter_cd = ? AND EXISTS (SELECT 1 FROM tenant_role r JOIN enter_company e"
                + " ON e.tenant_id = r.tenant_id WHERE e.enter_cd = ? AND r.role_code = p.role_code)", target, source, target);
    }
}
