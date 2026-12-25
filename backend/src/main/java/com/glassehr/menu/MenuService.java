package com.glassehr.menu;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.ScreenAction;
import com.glassehr.menu.ScreenCatalog.GroupDef;
import com.glassehr.menu.ScreenCatalog.ScreenDef;
import com.glassehr.tenant.TenantModuleResolver;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 법인별 메뉴 구성(#245, docs/menu-permission-design.md 2장·3장). 모두 세션의 현재 법인 기준이라 다른 법인의 그룹 id 는 404.
 * 메뉴 관리는 기존 화면({@link ScreenCatalog})의 배치·이름·숨김만 바꾼다. 화면 자체는 만들거나 지우지 않는다.
 *
 * <p>행이 없는 화면(나중에 코드에 생긴 화면)은 기본 대메뉴(icon_key = 화면 모듈, 없으면 첫 그룹) 끝에 둔 것으로 본다.
 * 그룹 행이 하나도 없는 법인(마이그레이션 뒤 시드·테스트로 만든 법인)은 첫 배포 기본값(nav.ts)으로 보여 주고,
 * 관리 API 를 처음 부를 때 기본값 행을 넣는다.
 */
@Service
public class MenuService {

    static final int NAME_MAX = 50;
    static final int SHORT_MAX = 20;

    private final JdbcTemplate jdbc;
    private final TenantModuleResolver modules;
    private final MenuChangeLog changes;

    public MenuService(JdbcTemplate jdbc, TenantModuleResolver modules, MenuChangeLog changes) {
        this.jdbc = jdbc;
        this.modules = modules;
        this.changes = changes;
    }

    // ---- 응답·요청 ----

    /** 사용자 메뉴의 화면. label·shortLabel 은 법인이 바꾼 이름이 있으면 그것, 없으면 코드 기본 이름. */
    public record MenuItemView(String screenId, String label, String shortLabel) {
    }

    /** 사용자 메뉴의 대메뉴. groupId 는 법인 행이 아직 없으면 null. iconKey null = 기본 아이콘. */
    public record MenuGroupView(Long groupId, String name, String iconKey, List<MenuItemView> items) {
    }

    public record MyMenu(List<MenuGroupView> groups) {
    }

    /** 메뉴 관리용 화면. customLabel·customShortLabel 은 법인이 바꾼 이름(없으면 null). */
    public record AdminItemView(String screenId, String label, String shortLabel, String customLabel,
            String customShortLabel, String defaultLabel, String defaultShortLabel, String module, boolean moduleEnabled,
            boolean hidden, boolean required) {
    }

    public record AdminGroupView(Long groupId, String name, String iconKey, List<AdminItemView> items) {
    }

    public record AdminMenu(List<AdminGroupView> groups) {
    }

    public record GroupRequest(String name) {
    }

    /** 화면 이름·짧은 이름·숨김. 이름을 비우면 코드 기본 이름으로 돌아간다. */
    public record ItemRequest(String label, String shortLabel, boolean hidden) {
    }

    /** 끌어 놓기 결과 전체 순서. 그룹 순서도 이 목록 순서다. */
    public record GroupOrder(Long groupId, List<String> screenIds) {
    }

    /** 변경 기록(#252)의 대메뉴 전후. */
    public record GroupSnap(String name) {
    }

    /** 변경 기록(#252)의 화면 전후. label·shortLabel null = 코드 기본 이름. */
    public record ItemSnap(String label, String shortLabel, boolean hidden) {
    }

    public static class MenuException extends RuntimeException {
        private final HttpStatus status;

        MenuException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    // ---- 배치 계산(DB 없이) ----

    record GroupRow(Long groupId, String name, String iconKey, int sortOrder) {
    }

    record ItemRow(String screenId, long groupId, String label, String shortLabel, int sortOrder, boolean hidden) {
    }

    /** 화면 하나의 자리. row 가 null 이면 행이 없어 기본 위치에 둔 화면. */
    record Placed(ScreenDef screen, ItemRow row) {
        boolean hidden() {
            return row != null && row.hidden();
        }

        String label() {
            return row != null && row.label() != null ? row.label() : screen.label();
        }

        String shortLabel() {
            return row != null && row.shortLabel() != null ? row.shortLabel() : screen.shortLabel();
        }
    }

    record Arranged(GroupRow group, List<Placed> items) {
    }

    /**
     * 그룹(순서대로)마다 화면을 순서대로 놓는다. 코드에 없는 화면 행은 버리고, 행이 없는 화면은 기본 대메뉴 끝에
     * nav.ts 순서로 붙인다. 그룹이 없으면 첫 배포 기본값(nav.ts MODULES, groupId null)을 쓴다.
     */
    static List<Arranged> arrange(List<GroupRow> groups, List<ItemRow> items) {
        List<GroupRow> gs = new ArrayList<>(groups);
        if (gs.isEmpty()) {
            int i = 0;
            for (GroupDef d : ScreenCatalog.DEFAULT_GROUPS) {
                gs.add(new GroupRow(null, d.name(), d.iconKey(), (++i) * 10));
            }
        }
        gs.sort(Comparator.comparingInt(GroupRow::sortOrder));
        Map<Long, List<ItemRow>> byGroup = new HashMap<>();
        Set<String> rowScreens = new HashSet<>();
        for (ItemRow r : items) {
            if (ScreenCatalog.contains(r.screenId())) {
                byGroup.computeIfAbsent(r.groupId(), k -> new ArrayList<>()).add(r);
                rowScreens.add(r.screenId());
            }
        }
        Map<GroupRow, List<Placed>> out = new LinkedHashMap<>();
        for (GroupRow g : gs) {
            List<Placed> placed = new ArrayList<>();
            if (g.groupId() != null) {
                byGroup.getOrDefault(g.groupId(), List.of()).stream()
                        .sorted(Comparator.comparingInt(ItemRow::sortOrder))
                        .forEach(r -> placed.add(new Placed(ScreenCatalog.find(r.screenId()).orElseThrow(), r)));
            }
            out.put(g, placed);
        }
        for (ScreenDef s : ScreenCatalog.ALL) {
            if (!rowScreens.contains(s.id())) {
                out.get(defaultGroup(gs, s)).add(new Placed(s, null));
            }
        }
        List<Arranged> result = new ArrayList<>();
        out.forEach((g, p) -> result.add(new Arranged(g, List.copyOf(p))));
        return result;
    }

    private static GroupRow defaultGroup(List<GroupRow> groups, ScreenDef s) {
        return groups.stream().filter(g -> s.module().equals(g.iconKey())).findFirst().orElse(groups.get(0));
    }

    /** 사용자 메뉴: 숨긴 화면·꺼진 모듈의 화면을 빼고, 빈 대메뉴도 뺀다. */
    static MyMenu toMyMenu(List<Arranged> arranged, Set<String> enabledModules) {
        return toMyMenu(arranged, enabledModules, s -> true);
    }

    /** viewable = 사용자가 조회 권한을 가진 화면인가(#247). */
    static MyMenu toMyMenu(List<Arranged> arranged, Set<String> enabledModules, Predicate<String> viewable) {
        List<MenuGroupView> groups = new ArrayList<>();
        for (Arranged a : arranged) {
            List<MenuItemView> items = a.items().stream()
                    .filter(p -> !p.hidden() && enabledModules.contains(p.screen().module()) && viewable.test(p.screen().id()))
                    .map(p -> new MenuItemView(p.screen().id(), p.label(), p.shortLabel()))
                    .toList();
            if (!items.isEmpty()) {
                groups.add(new MenuGroupView(a.group().groupId(), a.group().name(), a.group().iconKey(), items));
            }
        }
        return new MyMenu(List.copyOf(groups));
    }

    static AdminMenu toAdminMenu(List<Arranged> arranged, Set<String> enabledModules) {
        List<AdminGroupView> groups = new ArrayList<>();
        for (Arranged a : arranged) {
            List<AdminItemView> items = a.items().stream().map(p -> new AdminItemView(p.screen().id(), p.label(),
                    p.shortLabel(), p.row() == null ? null : p.row().label(), p.row() == null ? null : p.row().shortLabel(),
                    p.screen().label(), p.screen().shortLabel(), p.screen().module(),
                    enabledModules.contains(p.screen().module()), p.hidden(), p.screen().required())).toList();
            groups.add(new AdminGroupView(a.group().groupId(), a.group().name(), a.group().iconKey(), items));
        }
        return new AdminMenu(List.copyOf(groups));
    }

    // ---- 사용자 API ----

    /** 로그인 사용자의 메뉴(숨김·꺼진 모듈·조회 권한 없는 화면 제외, #247). 읽기 전용 모듈(#428)의 화면은 보인다. */
    @Transactional(readOnly = true)
    public MyMenu myMenu(AuthUser user) {
        return toMyMenu(load(user.enterCd()), modules.visibleModules(user.tenantId()),
                s -> user.can(s, ScreenAction.VIEW));
    }

    // ---- 관리 API ----

    @Transactional
    public AdminMenu adminMenu(AuthUser user) {
        ensureRows(user.enterCd());
        return adminView(user);
    }

    @Transactional
    public AdminMenu addGroup(AuthUser user, GroupRequest req) {
        String enter = user.enterCd();
        ensureRows(enter);
        String name = groupName(req);
        requireUniqueName(enter, name, null);
        Integer max = jdbc.queryForObject("SELECT NVL(MAX(sort_order), 0) FROM menu_group WHERE enter_cd = ?",
                Integer.class, enter);
        jdbc.update("INSERT INTO menu_group (enter_cd, group_name, icon_key, sort_order) VALUES (?, ?, NULL, ?)",
                enter, name, (max == null ? 0 : max) + 10);
        Long id = jdbc.queryForObject("SELECT group_id FROM menu_group WHERE enter_cd = ? AND group_name = ?",
                Long.class, enter, name);
        changes.record(user, MenuChangeLog.MENU_GROUP, String.valueOf(id), null, new GroupSnap(name));
        return adminView(user);
    }

    @Transactional
    public AdminMenu renameGroup(AuthUser user, long groupId, GroupRequest req) {
        String enter = user.enterCd();
        ensureRows(enter);
        requireGroup(enter, groupId);
        String name = groupName(req);
        requireUniqueName(enter, name, groupId);
        String old = groupNameOf(enter, groupId);
        jdbc.update("UPDATE menu_group SET group_name = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND group_id = ?",
                name, enter, groupId);
        changes.record(user, MenuChangeLog.MENU_GROUP, String.valueOf(groupId), new GroupSnap(old), new GroupSnap(name));
        return adminView(user);
    }

    /** 빈 대메뉴만 지운다. 숨긴 화면도 들어 있는 것으로 센다(설계 2장). */
    @Transactional
    public AdminMenu deleteGroup(AuthUser user, long groupId) {
        String enter = user.enterCd();
        ensureRows(enter);
        requireGroup(enter, groupId);
        boolean hasScreens = load(enter).stream()
                .anyMatch(a -> a.group().groupId() == groupId && !a.items().isEmpty());
        if (hasScreens) {
            throw new MenuException(HttpStatus.CONFLICT, "화면이 들어 있는 대메뉴는 지울 수 없어요. 화면을 먼저 옮겨 주세요");
        }
        String old = groupNameOf(enter, groupId);
        // 코드에서 없어진 화면의 남은 행이 있으면 같이 지운다(FK).
        jdbc.update("DELETE FROM menu_item WHERE enter_cd = ? AND group_id = ?", enter, groupId);
        jdbc.update("DELETE FROM menu_group WHERE enter_cd = ? AND group_id = ?", enter, groupId);
        changes.record(user, MenuChangeLog.MENU_GROUP, String.valueOf(groupId), new GroupSnap(old), null);
        return adminView(user);
    }

    /** 화면 이름·짧은 이름·숨김. 필수 화면은 숨길 수 없다(400). */
    @Transactional
    public AdminMenu updateItem(AuthUser user, String screenId, ItemRequest req) {
        ScreenDef screen = ScreenCatalog.find(screenId)
                .orElseThrow(() -> new MenuException(HttpStatus.NOT_FOUND, "화면을 찾을 수 없어요"));
        if (req == null) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요");
        }
        if (req.hidden() && screen.required()) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "'" + screen.label() + "' 화면은 숨길 수 없어요");
        }
        String label = optionalName(req.label(), NAME_MAX, "이름");
        String shortLabel = optionalName(req.shortLabel(), SHORT_MAX, "짧은 이름");
        String enter = user.enterCd();
        ensureRows(enter);
        ItemSnap old = jdbc.queryForObject("SELECT label, short_label, hidden_yn FROM menu_item"
                + " WHERE enter_cd = ? AND screen_id = ?", (rs, i) -> new ItemSnap(rs.getString("label"),
                        rs.getString("short_label"), "Y".equals(rs.getString("hidden_yn"))), enter, screenId);
        jdbc.update("UPDATE menu_item SET label = ?, short_label = ?, hidden_yn = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND screen_id = ?", label, shortLabel, req.hidden() ? "Y" : "N", enter, screenId);
        changes.record(user, MenuChangeLog.MENU_ITEM, screenId, old, new ItemSnap(label, shortLabel, req.hidden()));
        return adminView(user);
    }

    /**
     * 전체 순서 저장. 법인의 모든 대메뉴를 한 번씩, 모든 화면을 한 번씩 적어야 한다(빠지거나 모르는 화면 400).
     * 다른 법인(또는 없는) 대메뉴 id 는 404.
     */
    @Transactional
    public AdminMenu reorder(AuthUser user, List<GroupOrder> req) {
        String enter = user.enterCd();
        ensureRows(enter);
        if (req == null || req.stream().anyMatch(o -> o == null || o.groupId() == null || o.screenIds() == null)) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요");
        }
        Set<Long> own = new HashSet<>(jdbc.queryForList("SELECT group_id FROM menu_group WHERE enter_cd = ?",
                Long.class, enter));
        validateOrder(req, own);
        List<GroupOrder> before = order(load(enter));
        int g = 0;
        for (GroupOrder o : req) {
            jdbc.update("UPDATE menu_group SET sort_order = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND group_id = ?",
                    (++g) * 10, enter, o.groupId());
            int i = 0;
            for (String screenId : o.screenIds()) {
                jdbc.update("UPDATE menu_item SET group_id = ?, sort_order = ?, updated_at = SYSTIMESTAMP"
                        + " WHERE enter_cd = ? AND screen_id = ?", o.groupId(), (++i) * 10, enter, screenId);
            }
        }
        // 순서 변경은 전체 순서 전후 한 줄(설계 6장).
        changes.record(user, MenuChangeLog.MENU_ORDER, "ALL", before, order(load(enter)));
        return adminView(user);
    }

    /** 순서 요청 검사(DB 없이). ownGroups = 현재 법인의 대메뉴 id. */
    static void validateOrder(List<GroupOrder> req, Set<Long> ownGroups) {
        Set<Long> seenGroups = new HashSet<>();
        Set<String> seenScreens = new HashSet<>();
        for (GroupOrder o : req) {
            if (!ownGroups.contains(o.groupId())) {
                throw new MenuException(HttpStatus.NOT_FOUND, "대메뉴를 찾을 수 없어요");
            }
            if (!seenGroups.add(o.groupId())) {
                throw new MenuException(HttpStatus.BAD_REQUEST, "같은 대메뉴가 두 번 있어요");
            }
            for (String s : o.screenIds()) {
                if (!ScreenCatalog.contains(s)) {
                    throw new MenuException(HttpStatus.BAD_REQUEST, "모르는 화면이에요: " + s);
                }
                if (!seenScreens.add(s)) {
                    throw new MenuException(HttpStatus.BAD_REQUEST, "같은 화면이 두 번 있어요: " + s);
                }
            }
        }
        if (!seenGroups.equals(ownGroups)) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "모든 대메뉴를 순서에 넣어 주세요");
        }
        if (seenScreens.size() != ScreenCatalog.ALL.size()) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "모든 화면을 순서에 넣어 주세요");
        }
    }

    // ---- 내부 ----

    /** 배치를 변경 기록용 전체 순서로(그룹 순서대로 그룹 id·화면 id). */
    static List<GroupOrder> order(List<Arranged> arranged) {
        return arranged.stream().map(a -> new GroupOrder(a.group().groupId(),
                a.items().stream().map(p -> p.screen().id()).toList())).toList();
    }

    private String groupNameOf(String enter, long groupId) {
        return jdbc.queryForObject("SELECT group_name FROM menu_group WHERE enter_cd = ? AND group_id = ?",
                String.class, enter, groupId);
    }

    /** 현재 법인의 대메뉴·화면 배치(숨김·모듈 꺼짐 포함)를 읽기만 한다. 역할·권한 화면의 화면별 표가 쓴다(#251). */
    @Transactional(readOnly = true)
    public AdminMenu layout(AuthUser user) {
        return adminView(user);
    }

    private AdminMenu adminView(AuthUser user) {
        return toAdminMenu(load(user.enterCd()), modules.enabledModules(user.tenantId()));
    }

    private List<Arranged> load(String enter) {
        // Oracle READ COMMITTED에서도 그룹과 이동된 화면을 같은 시점에 읽고 빈 그룹도 유지한다.
        Map<Long, GroupRow> groups = new LinkedHashMap<>();
        List<ItemRow> items = new ArrayList<>();
        jdbc.query("""
                SELECT g.group_id, g.group_name, g.icon_key, g.sort_order AS group_order,
                       i.screen_id, i.label, i.short_label, i.sort_order AS item_order, i.hidden_yn
                  FROM menu_group g
                  LEFT JOIN menu_item i ON i.enter_cd = g.enter_cd AND i.group_id = g.group_id
                 WHERE g.enter_cd = ?
                 ORDER BY g.sort_order, g.group_id
                """, rs -> {
            long id = rs.getLong("group_id");
            if (!groups.containsKey(id)) {
                groups.put(id, new GroupRow(id, rs.getString("group_name"), rs.getString("icon_key"),
                        rs.getInt("group_order")));
            }
            String screen = rs.getString("screen_id");
            if (screen != null) {
                items.add(new ItemRow(screen, id, rs.getString("label"), rs.getString("short_label"),
                        rs.getInt("item_order"), "Y".equals(rs.getString("hidden_yn"))));
            }
        }, enter);
        return arrange(List.copyOf(groups.values()), items);
    }

    /**
     * 관리 API 가 다룰 행을 갖춘다: 법인 행을 잠가 동시 편집을 한 줄로 세우고, 그룹이 없으면 첫 배포 기본값 그룹을,
     * 행이 없는 화면은 기본 대메뉴 끝 자리로 넣는다.
     */
    private void ensureRows(String enter) {
        List<String> locked = jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE",
                String.class, enter);
        if (locked.isEmpty()) {
            throw new MenuException(HttpStatus.NOT_FOUND, "법인을 찾을 수 없어요");
        }
        Integer groups = jdbc.queryForObject("SELECT COUNT(*) FROM menu_group WHERE enter_cd = ?", Integer.class, enter);
        if (groups == null || groups == 0) {
            int i = 0;
            for (GroupDef d : ScreenCatalog.DEFAULT_GROUPS) {
                jdbc.update("INSERT INTO menu_group (enter_cd, group_name, icon_key, sort_order) VALUES (?, ?, ?, ?)",
                        enter, d.name(), d.iconKey(), (++i) * 10);
            }
        }
        for (Arranged a : load(enter)) {
            int sort = a.items().stream().filter(p -> p.row() != null).mapToInt(p -> p.row().sortOrder()).max().orElse(0);
            for (Placed p : a.items()) {
                if (p.row() == null) {
                    sort += 10;
                    jdbc.update("INSERT INTO menu_item (enter_cd, screen_id, group_id, sort_order) VALUES (?, ?, ?, ?)",
                            enter, p.screen().id(), a.group().groupId(), sort);
                }
            }
        }
    }

    private void requireGroup(String enter, long groupId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM menu_group WHERE enter_cd = ? AND group_id = ?",
                Integer.class, enter, groupId);
        if (n == null || n == 0) {
            throw new MenuException(HttpStatus.NOT_FOUND, "대메뉴를 찾을 수 없어요");
        }
    }

    private void requireUniqueName(String enter, String name, Long exceptGroupId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM menu_group WHERE enter_cd = ? AND group_name = ?"
                + " AND group_id <> ?", Integer.class, enter, name, exceptGroupId == null ? -1L : exceptGroupId);
        if (n != null && n > 0) {
            throw new MenuException(HttpStatus.CONFLICT, "같은 이름의 대메뉴가 이미 있어요");
        }
    }

    static String groupName(GroupRequest req) {
        String name = req == null || req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "대메뉴 이름을 입력해 주세요");
        }
        if (name.length() > NAME_MAX) {
            throw new MenuException(HttpStatus.BAD_REQUEST, "대메뉴 이름은 " + NAME_MAX + "자까지예요");
        }
        return name;
    }

    /** 비우면 null(코드 기본 이름). */
    static String optionalName(String value, int max, String what) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty()) {
            return null;
        }
        if (v.length() > max) {
            throw new MenuException(HttpStatus.BAD_REQUEST, what + "은 " + max + "자까지예요");
        }
        return v;
    }
}
