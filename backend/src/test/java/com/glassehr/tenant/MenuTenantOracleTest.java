package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.menu.MenuService;
import com.glassehr.menu.ScreenCatalog;
import com.glassehr.menu.MenuService.AdminGroupView;
import com.glassehr.menu.MenuService.AdminItemView;
import com.glassehr.menu.MenuService.AdminMenu;
import com.glassehr.menu.MenuService.GroupOrder;
import com.glassehr.menu.MenuService.GroupRequest;
import com.glassehr.menu.MenuService.ItemRequest;
import com.glassehr.menu.MenuService.MenuException;
import com.glassehr.menu.MenuService.MenuGroupView;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 메뉴 구성(#245, V097)을 Oracle 실DB에서 본다: 초기값 = 지금 nav.ts 메뉴, 필수 화면 숨김·비지 않은 대메뉴 삭제 거부,
 * 법인 격리(다른 법인 대메뉴 → 404), 법인 생성 복사 규칙. 실행 조건: {@code ORACLE_IT=true}. 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class MenuTenantOracleTest {

    private static final String A = "C001";
    private static final String B = "ZZMN1";

    @Autowired
    private MenuService service;

    @Autowired
    private TenantModuleResolver modules;

    @Autowired
    private JdbcTemplate jdbc;

    private static AuthUser user(String tenantId, String enterCd) {
        return new AuthUser(tenantId, enterCd, enterCd, "it-menu", null, Set.of("GROUP_ADMIN"), Set.of(), Set.of(),
                "127.0.0.1");
    }

    private static List<String> ids(AdminMenu m) {
        return m.groups().stream().flatMap(g -> g.items().stream()).map(AdminItemView::screenId).toList();
    }

    @Test
    void 기존_법인의_초기값은_지금_nav_ts_메뉴와_같다() {
        // #247 이후 내 메뉴는 VIEW 권한으로 걸러지므로 전체 초기 배치는 모든 업무 권한을 가진 사용자로 검증한다.
        AuthUser a = new AuthUser("T001", A, A, "it-menu", null, Set.of("GROUP_ADMIN", "ADMIN"),
                EnumSet.allOf(Permission.class), Set.of(), "127.0.0.1");
        List<MenuGroupView> groups = service.myMenu(a).groups();
        Set<String> enabled = modules.enabledModules("T001");
        // V097 이 넣은 행 그대로(바꾼 적 없는 C001 기준). 꺼진 모듈이 있으면 그 화면만 빠진다.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM menu_item WHERE enter_cd = ? AND (label IS NOT NULL"
                + " OR hidden_yn = 'Y')", Integer.class, A)).isZero();
        assertThat(groups.stream().flatMap(g -> g.items().stream()).map(i -> i.screenId()).toList())
                .containsExactlyElementsOf(ScreenCatalog.ALL.stream().filter(s -> enabled.contains(s.module()))
                        .map(ScreenCatalog.ScreenDef::id).toList());
        assertThat(ids(service.adminMenu(a))).containsExactlyElementsOf(
                ScreenCatalog.ALL.stream().map(ScreenCatalog.ScreenDef::id).toList());
        assertThat(service.adminMenu(a).groups()).extracting(AdminGroupView::name).containsExactlyElementsOf(
                ScreenCatalog.DEFAULT_GROUPS.stream().map(ScreenCatalog.GroupDef::name).toList());
    }

    @Test
    void 필수_화면은_숨길_수_없고_다른_화면은_숨기면_내_메뉴에서_빠진다() {
        AuthUser a = user("T001", A);
        assertStatus(() -> service.updateItem(a, "home", new ItemRequest(null, null, true)), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.updateItem(a, "tenantRoles", new ItemRequest(null, null, true)), HttpStatus.BAD_REQUEST);
        service.updateItem(a, "home", new ItemRequest("처음 화면", "처음", false));
        service.updateItem(a, "org", new ItemRequest(null, null, true));
        List<MenuGroupView> mine = service.myMenu(a).groups();
        assertThat(mine.stream().flatMap(g -> g.items().stream()).map(i -> i.screenId())).doesNotContain("org");
        assertThat(mine.get(0).items().get(0).label()).isEqualTo("처음 화면");
        AdminItemView org = service.adminMenu(a).groups().stream().flatMap(g -> g.items().stream())
                .filter(i -> i.screenId().equals("org")).findFirst().orElseThrow();
        assertThat(org.hidden()).isTrue();
    }

    @Test
    void 화면이_든_대메뉴는_지울_수_없고_빈_대메뉴만_지운다() {
        AuthUser a = user("T001", A);
        AdminMenu before = service.adminMenu(a);
        long hr = before.groups().get(1).groupId();
        assertStatus(() -> service.deleteGroup(a, hr), HttpStatus.CONFLICT);
        // 숨긴 화면만 남아도 들어 있는 것으로 센다.
        long payroll = before.groups().get(3).groupId();
        service.updateItem(a, "payroll", new ItemRequest(null, null, true));
        service.updateItem(a, "payrollInputs", new ItemRequest(null, null, true));
        assertStatus(() -> service.deleteGroup(a, payroll), HttpStatus.CONFLICT);

        AdminMenu added = service.addGroup(a, new GroupRequest(" 자주 쓰는 메뉴 "));
        assertStatus(() -> service.addGroup(a, new GroupRequest("자주 쓰는 메뉴")), HttpStatus.CONFLICT);
        AdminGroupView fav = added.groups().get(added.groups().size() - 1);
        assertThat(fav.name()).isEqualTo("자주 쓰는 메뉴");
        assertThat(fav.items()).isEmpty();
        // 빈 대메뉴는 사용자 메뉴에 나오지 않는다.
        assertThat(service.myMenu(a).groups()).extracting(MenuGroupView::name).doesNotContain("자주 쓰는 메뉴");

        // 화면을 옮기고(순서 저장) 다시 빼면 지울 수 있다.
        List<GroupOrder> order = new ArrayList<>();
        for (AdminGroupView g : added.groups()) {
            List<String> screens = new ArrayList<>(g.items().stream().map(AdminItemView::screenId).toList());
            if (g.groupId() == fav.groupId()) {
                screens.add("leaves");
            } else {
                screens.remove("leaves");
            }
            order.add(new GroupOrder(g.groupId(), screens));
        }
        AdminMenu moved = service.reorder(a, order);
        assertThat(moved.groups().stream().filter(g -> g.groupId() == fav.groupId()).findFirst().orElseThrow().items())
                .extracting(AdminItemView::screenId).containsExactly("leaves");
        assertStatus(() -> service.deleteGroup(a, fav.groupId()), HttpStatus.CONFLICT);
        service.renameGroup(a, fav.groupId(), new GroupRequest("즐겨찾기"));
        AdminMenu afterRename = service.adminMenu(a);
        assertThat(afterRename.groups()).extracting(AdminGroupView::name).contains("즐겨찾기");

        AdminMenu withEmpty = service.addGroup(a, new GroupRequest("빈 메뉴"));
        long empty = withEmpty.groups().get(withEmpty.groups().size() - 1).groupId();
        AdminMenu afterDelete = service.deleteGroup(a, empty);
        assertThat(afterDelete.groups()).extracting(AdminGroupView::name).doesNotContain("빈 메뉴");
        assertThat(ids(afterDelete)).hasSize(ScreenCatalog.ALL.size());
    }

    @Test
    void 다른_법인의_대메뉴는_404이고_바뀌지_않는다() {
        TenantIsolationTest.insertT002Company(jdbc, B, "IT 메뉴 법인(예시)", "0000000097");
        AuthUser b = user("T002", B);
        AdminMenu bMenu = service.adminMenu(b); // 행이 없던 법인은 첫 관리 때 기본값 행이 생긴다
        assertThat(ids(bMenu)).hasSize(ScreenCatalog.ALL.size());
        long bGroup = bMenu.groups().get(1).groupId();

        AuthUser a = user("T001", A);
        assertStatus(() -> service.renameGroup(a, bGroup, new GroupRequest("남의 메뉴")), HttpStatus.NOT_FOUND);
        assertStatus(() -> service.deleteGroup(a, bGroup), HttpStatus.NOT_FOUND);
        List<GroupOrder> order = new ArrayList<>();
        for (AdminGroupView g : service.adminMenu(a).groups()) {
            order.add(new GroupOrder(g.groupId(), g.items().stream().map(AdminItemView::screenId).toList()));
        }
        order.add(new GroupOrder(bGroup, List.of()));
        assertStatus(() -> service.reorder(a, order), HttpStatus.NOT_FOUND);
        assertThat(jdbc.queryForObject("SELECT group_name FROM menu_group WHERE group_id = ?", String.class, bGroup))
                .isEqualTo("인사관리");
    }

    private static void assertStatus(ThrowingCallable call, HttpStatus status) {
        assertThatThrownBy(call).isInstanceOfSatisfying(MenuException.class, e -> assertThat(e.status()).isEqualTo(status));
    }
}
