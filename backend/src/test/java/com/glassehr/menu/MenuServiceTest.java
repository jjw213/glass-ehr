package com.glassehr.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import com.glassehr.auth.AuthUser;
import com.glassehr.menu.MenuService.Arranged;
import com.glassehr.menu.MenuService.GroupOrder;
import com.glassehr.menu.MenuService.GroupRow;
import com.glassehr.menu.MenuService.ItemRequest;
import com.glassehr.menu.MenuService.ItemRow;
import com.glassehr.menu.MenuService.MenuException;
import com.glassehr.menu.MenuService.MenuGroupView;
import com.glassehr.menu.MenuService.MyMenu;
import com.glassehr.tenant.TenantModules;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

/** 메뉴 배치 계산·검사(#245). DB 없이 돈다. DB 흐름은 MenuServiceOracleTest. */
class MenuServiceTest {

    private static final Set<String> ALL_MODULES = new HashSet<>(TenantModules.ALL);

    private static List<GroupRow> defaultGroups() {
        List<GroupRow> gs = new ArrayList<>();
        long id = 100;
        int sort = 10;
        for (ScreenCatalog.GroupDef d : ScreenCatalog.DEFAULT_GROUPS) {
            gs.add(new GroupRow(id++, d.name(), d.iconKey(), sort));
            sort += 10;
        }
        return gs;
    }

    private static List<String> flatIds(MyMenu menu) {
        return menu.groups().stream().flatMap(g -> g.items().stream()).map(i -> i.screenId()).toList();
    }

    @Test
    void 한_조회에서_빈_그룹과_새_그룹으로_이동한_필수_화면을_함께_읽는다() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("group_id")).thenReturn(1L, 2L, 2L);
        when(rs.getString("screen_id")).thenReturn(null, "home", "settings");
        doAnswer(call -> {
            RowCallbackHandler handler = call.getArgument(1);
            for (int i = 0; i < 3; i++) {
                handler.processRow(rs);
            }
            return null;
        }).when(jdbc).query(contains("LEFT JOIN menu_item"), any(RowCallbackHandler.class), eq("C001"));
        AuthUser user = new AuthUser("T001", "C001", "C001", "admin", null, Set.of(), Set.of(),
                Set.of(), "127.0.0.1");

        MyMenu menu = new MenuService(jdbc, t -> ALL_MODULES, new MenuChangeLog(jdbc)).myMenu(user);

        verify(jdbc).query(contains("LEFT JOIN menu_item"), any(RowCallbackHandler.class), eq("C001"));
        verifyNoMoreInteractions(jdbc);
        assertThat(menu.groups()).extracting(MenuGroupView::groupId).containsExactly(1L, 2L);
        assertThat(menu.groups().get(1).items()).extracting(MenuService.MenuItemView::screenId)
                .containsExactly("home", "settings");
    }

    @Test
    void 행이_없으면_첫_배포_기본값이고_지금_nav_ts_메뉴와_같다() {
        MyMenu menu = MenuService.toMyMenu(MenuService.arrange(List.of(), List.of()), ALL_MODULES);
        assertThat(menu.groups()).extracting(MenuGroupView::iconKey).containsExactlyElementsOf(TenantModules.ALL);
        assertThat(menu.groups()).extracting(MenuGroupView::name).containsExactlyElementsOf(
                ScreenCatalog.DEFAULT_GROUPS.stream().map(ScreenCatalog.GroupDef::name).toList());
        assertThat(flatIds(menu)).containsExactlyElementsOf(ScreenCatalog.ALL.stream().map(s -> s.id()).toList());
        assertThat(menu.groups().get(1).items().get(0).label()).isEqualTo("인사정보");
    }

    @Test
    void 화면_권한_표는_법인_메뉴_행이_없어도_기본_배치를_읽는다() {
        var menu = MenuService.toAdminMenu(MenuService.arrange(List.of(), List.of()), ALL_MODULES);
        assertThat(menu.groups()).isNotEmpty().allMatch(group -> group.groupId() == null);
        assertThat(menu.groups().stream().flatMap(group -> group.items().stream()).map(item -> item.screenId()))
                .containsExactlyElementsOf(ScreenCatalog.ALL.stream().map(screen -> screen.id()).toList());
    }

    @Test
    void 조회_권한이_없는_화면은_내_메뉴에서_빠진다() {
        // 일반 사원(권한 없음)은 nav.ts 처럼 역할·권한 조건이 있는 관리 화면을 보지 못한다(#247).
        AuthUser emp = new AuthUser("T001", "C001", "C001", "emp", 1L, Set.of("EMPLOYEE"), Set.of(), Set.of(), "127.0.0.1");
        MyMenu menu = MenuService.toMyMenu(MenuService.arrange(List.of(), List.of()), ALL_MODULES,
                s -> emp.can(s, com.glassehr.auth.ScreenAction.VIEW));
        assertThat(flatIds(menu)).contains("home", "people", "leaves", "payroll", "settings")
                .doesNotContain("codes", "appointments", "apiKeys", "tenantRoles", "menus", "hrStats", "payrollInputs");
        assertThat(menu.groups()).extracting(MenuGroupView::iconKey).doesNotContain("system");
        // 화면 권한이 있으면 보인다
        AuthUser custom = new AuthUser("T001", "C001", "C001", "c", null, Set.of("CUSTOM"), Set.of(), Set.of(), "127.0.0.1",
                null, java.util.Map.of("codes", java.util.EnumSet.of(com.glassehr.auth.ScreenAction.VIEW)));
        MyMenu customMenu = MenuService.toMyMenu(MenuService.arrange(List.of(), List.of()), ALL_MODULES,
                s -> custom.can(s, com.glassehr.auth.ScreenAction.VIEW));
        assertThat(flatIds(customMenu)).containsExactly("codes");
    }

    @Test
    void 숨긴_화면과_꺼진_모듈의_화면은_사용자_메뉴에서_빠지고_빈_대메뉴도_빠진다() {
        List<GroupRow> gs = defaultGroups();
        long payroll = gs.get(3).groupId();
        List<ItemRow> items = List.of(new ItemRow("people", gs.get(1).groupId(), "직원 정보", null, 10, false),
                new ItemRow("org", gs.get(1).groupId(), null, null, 20, true),
                new ItemRow("payroll", payroll, null, null, 10, true),
                new ItemRow("payrollInputs", payroll, null, null, 20, true),
                new ItemRow("payItems", payroll, null, null, 30, true),
                new ItemRow("payEmpInfo", payroll, null, null, 40, true),
                new ItemRow("payRuns", payroll, null, null, 50, true),
                new ItemRow("socialInsurance", payroll, null, null, 60, true),
                new ItemRow("withholdingTax", payroll, null, null, 70, true),
                new ItemRow("simplePayStmt", payroll, null, null, 80, true),
                new ItemRow("yearEndSettlement", payroll, null, null, 90, true),
                new ItemRow("payLaborCost", payroll, null, null, 100, true));
        Set<String> noAttendance = new HashSet<>(ALL_MODULES);
        noAttendance.remove(TenantModules.ATTENDANCE);
        MyMenu menu = MenuService.toMyMenu(MenuService.arrange(gs, items), noAttendance);
        assertThat(flatIds(menu)).doesNotContain("org", "attendance", "leaves").contains("people", "appointments");
        assertThat(menu.groups()).extracting(MenuGroupView::iconKey).doesNotContain("payroll", "attendance");
        assertThat(menu.groups().get(1).items().get(0).label()).isEqualTo("직원 정보");
        assertThat(menu.groups().get(1).items().get(0).shortLabel()).isEqualTo("인사");
    }

    @Test
    void 다른_대메뉴로_옮긴_화면은_그_자리에_있고_행_없는_화면은_기본_대메뉴_끝에_붙는다() {
        List<GroupRow> gs = new ArrayList<>(defaultGroups());
        gs.add(new GroupRow(900L, "자주 쓰는 메뉴", null, 5));
        List<ItemRow> items = List.of(new ItemRow("leaves", 900L, null, null, 10, false),
                new ItemRow("people", gs.get(1).groupId(), null, null, 10, false),
                new ItemRow("removedScreen", gs.get(1).groupId(), null, null, 5, false));
        List<Arranged> arranged = MenuService.arrange(gs, items);
        assertThat(arranged.get(0).group().name()).isEqualTo("자주 쓰는 메뉴");
        assertThat(arranged.get(0).items()).extracting(p -> p.screen().id()).containsExactly("leaves");
        Arranged hr = arranged.get(2);
        assertThat(hr.items()).extracting(p -> p.screen().id())
                .containsExactly("people", "org", "appointments", "retirements", "hrStats", "certificates");
        assertThat(arranged.stream().flatMap(a -> a.items().stream()).map(p -> p.screen().id()))
                .doesNotContain("removedScreen").hasSize(ScreenCatalog.ALL.size());
    }

    @Test
    void 기본_대메뉴가_지워졌으면_첫_대메뉴_끝에_둔다() {
        List<GroupRow> gs = List.of(new GroupRow(1L, "모두", null, 10));
        List<Arranged> arranged = MenuService.arrange(gs, List.of());
        assertThat(arranged).hasSize(1);
        assertThat(arranged.get(0).items()).hasSize(ScreenCatalog.ALL.size());
    }

    @Test
    void 필수_화면은_숨길_수_없다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        MenuService service = new MenuService(jdbc, t -> ALL_MODULES, new MenuChangeLog(jdbc));
        AuthUser user = new AuthUser("T001", "C001", "C001", "admin", null, Set.of("GROUP_ADMIN"), Set.of(),
                Set.of(), "127.0.0.1");
        for (String id : List.of("home", "settings", "tenantRoles")) {
            assertThatThrownBy(() -> service.updateItem(user, id, new ItemRequest(null, null, true)))
                    .isInstanceOfSatisfying(MenuException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> service.updateItem(user, "noSuchScreen", new ItemRequest(null, null, false)))
                .isInstanceOfSatisfying(MenuException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(jdbc);
    }

    @Test
    void 순서_저장은_모든_대메뉴와_모든_화면을_한_번씩_받는다() {
        List<String> all = ScreenCatalog.ALL.stream().map(s -> s.id()).toList();
        Set<Long> own = Set.of(1L, 2L);
        MenuService.validateOrder(List.of(new GroupOrder(2L, all), new GroupOrder(1L, List.of())), own);

        assertStatus(() -> MenuService.validateOrder(List.of(new GroupOrder(1L, all)), own), HttpStatus.BAD_REQUEST);
        assertStatus(() -> MenuService.validateOrder(List.of(new GroupOrder(1L, all.subList(1, all.size())),
                new GroupOrder(2L, List.of())), own), HttpStatus.BAD_REQUEST);
        List<String> withUnknown = new ArrayList<>(all);
        withUnknown.add("noSuchScreen");
        assertStatus(() -> MenuService.validateOrder(List.of(new GroupOrder(1L, withUnknown),
                new GroupOrder(2L, List.of())), own), HttpStatus.BAD_REQUEST);
        assertStatus(() -> MenuService.validateOrder(List.of(new GroupOrder(1L, all),
                new GroupOrder(2L, List.of("home"))), own), HttpStatus.BAD_REQUEST);
        // 다른 법인(또는 없는) 대메뉴 id 는 404
        assertStatus(() -> MenuService.validateOrder(List.of(new GroupOrder(1L, all), new GroupOrder(2L, List.of()),
                new GroupOrder(77L, List.of())), own), HttpStatus.NOT_FOUND);
    }

    @Test
    void 이름은_앞뒤_공백을_빼고_비우면_기본_이름_길이_제한() {
        assertThat(MenuService.optionalName("  ", 50, "이름")).isNull();
        assertThat(MenuService.optionalName(" 직원 ", 50, "이름")).isEqualTo("직원");
        assertStatus(() -> MenuService.optionalName("가".repeat(21), 20, "짧은 이름"), HttpStatus.BAD_REQUEST);
        assertStatus(() -> MenuService.groupName(new MenuService.GroupRequest(" ")), HttpStatus.BAD_REQUEST);
        assertStatus(() -> MenuService.groupName(new MenuService.GroupRequest("가".repeat(51))), HttpStatus.BAD_REQUEST);
    }

    private static void assertStatus(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, HttpStatus status) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MenuException.class, e -> assertThat(e.status()).isEqualTo(status));
    }
}
