package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.auth.RoleScreenPermService.ScreenPerm;
import com.glassehr.auth.TenantRoleService.Account;
import com.glassehr.auth.TenantRoleService.PermissionView;
import com.glassehr.auth.TenantRoleService.RoleException;
import com.glassehr.auth.TenantRoleService.RoleView;
import com.glassehr.auth.TenantRoleService.RolesResponse;
import com.glassehr.auth.TenantRoleService.UserRow;
import com.glassehr.auth.TenantRoleService.UserScreen;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 역할·권한 화면의 화면별 조회·저장·삭제 표(#251): 요청 정리·잠금 방지·바뀐 칸 수·사번별 화면 요약. */
class RoleScreenPermServiceTest {

    private static final ScreenPerm HOME = new ScreenPerm("home", true, false, false);
    private static final ScreenPerm SETTINGS = new ScreenPerm("settings", true, false, false);

    private static List<ScreenPerm> with(ScreenPerm... more) {
        List<ScreenPerm> out = new ArrayList<>(List.of(HOME, SETTINGS));
        out.addAll(List.of(more));
        return out;
    }

    private static HttpStatus status(Throwable e) {
        return ((RoleException) e).status();
    }

    @Test
    void 저장_삭제를_켜면_조회도_켜고_전부_꺼진_칸은_뺀다() {
        Map<String, Set<ScreenAction>> out = RoleScreenPermService.normalize("HR",
                with(new ScreenPerm("people", false, true, false), new ScreenPerm("org", false, false, true),
                        new ScreenPerm("codes", false, false, false)));
        assertThat(out.get("people")).containsExactlyInAnyOrder(ScreenAction.VIEW, ScreenAction.WRITE);
        assertThat(out.get("org")).containsExactlyInAnyOrder(ScreenAction.VIEW, ScreenAction.DELETE);
        assertThat(out).doesNotContainKey("codes");
    }

    @Test
    void 모르는_화면과_중복은_400() {
        assertThatThrownBy(() -> RoleScreenPermService.normalize("HR", with(new ScreenPerm("nope", true, false, false))))
                .isInstanceOf(RoleException.class).satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("nope");
        assertThatThrownBy(() -> RoleScreenPermService.normalize("HR", with(HOME)))
                .isInstanceOf(RoleException.class).hasMessageContaining("두 번");
    }

    @Test
    void 잠금_방지_그룹_관리자의_관리_화면과_홈_설정_조회는_뺄_수_없다() {
        // 그룹 관리자: 메뉴 관리·역할·권한 조회·저장·삭제를 하나라도 빼면 거부
        assertThatThrownBy(() -> RoleScreenPermService.normalize(AuthUser.ROLE_GROUP_ADMIN,
                with(new ScreenPerm("menus", true, true, true), new ScreenPerm("tenantRoles", true, true, false))))
                .isInstanceOf(RoleException.class).satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessage(RoleScreenPermService.LOCK_GROUP_ADMIN);
        assertThat(RoleScreenPermService.normalize(AuthUser.ROLE_GROUP_ADMIN,
                with(new ScreenPerm("menus", true, true, true), new ScreenPerm("tenantRoles", true, true, true))))
                .containsKeys("menus", "tenantRoles");
        // 다른 역할은 자기 관리 화면 권한을 빼도 된다(그룹 관리자가 늘 남는다, 설계 5.2).
        assertThat(RoleScreenPermService.normalize("ADMIN", with())).containsOnlyKeys("home", "settings");
        // 홈·설정 조회는 모든 역할에 필요
        assertThatThrownBy(() -> RoleScreenPermService.normalize("EMPLOYEE", List.of(HOME)))
                .isInstanceOf(RoleException.class).hasMessage(RoleScreenPermService.LOCK_ALWAYS_VIEW);
    }

    @Test
    void 바뀐_칸_수는_화면_곱하기_동작() {
        Map<String, Set<ScreenAction>> before = Map.of("people", EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE, ScreenAction.DELETE),
                "org", EnumSet.of(ScreenAction.VIEW));
        Map<String, Set<ScreenAction>> after = Map.of("people", EnumSet.of(ScreenAction.VIEW),
                "codes", EnumSet.of(ScreenAction.VIEW));
        // people 저장·삭제 꺼짐(2) + org 조회 꺼짐(1) + codes 조회 켜짐(1)
        assertThat(RoleScreenPermService.changedCells(before, after)).isEqualTo(4);
        assertThat(RoleScreenPermService.changedCells(before, before)).isZero();
    }

    @Test
    void 사번별_화면_요약은_역할_합_숨김_제외_고정_권한과_출처_역할() {
        RolesResponse defs = new RolesResponse(List.of(
                new RoleView(AuthUser.ROLE_GROUP_ADMIN, "그룹 관리자", true, false, false, List.of("ROLE_MANAGE"), 1),
                new RoleView("HR", "인사", true, true, false, List.of(), 1),
                new RoleView("EMPLOYEE", "일반 사원", true, false, true, List.of(), null)),
                List.of(new PermissionView("ROLE_MANAGE", "역할·권한 관리")));
        Map<String, Map<String, Set<ScreenAction>>> screens = Map.of(
                "HR", Map.of("people", EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE, ScreenAction.DELETE), "codes", EnumSet.of(ScreenAction.VIEW)),
                "EMPLOYEE", Map.of("people", EnumSet.of(ScreenAction.VIEW), "leaves", EnumSet.of(ScreenAction.VIEW)));
        UserRow hr = TenantRoleService.row(new Account("kim", true, 1L, "E001", "김가짜", 10L), List.of("HR"), false, null,
                defs, screens, Set.of("codes"));
        assertThat(hr.screens()).extracting(UserScreen::screenId).containsExactly("home", "people", "leaves", "settings");
        UserScreen people = hr.screens().get(1);
        assertThat(people.write()).isTrue();
        assertThat(people.delete()).isTrue();
        assertThat(people.fromRoles()).containsExactly("HR", "EMPLOYEE");
        assertThat(hr.screens().get(0).fromRoles()).isEmpty(); // 홈: 모든 사용자 고정

        UserRow admin = TenantRoleService.row(new Account("boss", true, 2L, "E002", "박가짜", 10L),
                List.of(AuthUser.ROLE_GROUP_ADMIN), false, null, defs, screens, Set.of());
        UserScreen roles = admin.screens().stream().filter(s -> s.screenId().equals("tenantRoles")).findFirst().orElseThrow();
        assertThat(roles.write()).isTrue();
        assertThat(roles.fromRoles()).containsExactly(AuthUser.ROLE_GROUP_ADMIN);
    }
}
