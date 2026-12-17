package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.glassehr.auth.TenantRoleService.Account;
import com.glassehr.auth.TenantRoleService.PermissionView;
import com.glassehr.auth.TenantRoleService.RoleException;
import com.glassehr.auth.TenantRoleService.RoleView;
import com.glassehr.auth.TenantRoleService.RolesResponse;
import com.glassehr.auth.TenantRoleService.UserPage;
import com.glassehr.auth.TenantRoleService.UserPermission;
import com.glassehr.auth.TenantRoleService.UserQuery;
import com.glassehr.auth.TenantRoleService.UserRow;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

class TenantRoleServiceTest {

    @Test
    void 역할_이름은_1자에서_50자() {
        assertThat(TenantRoleService.name("  근태 담당 ")).isEqualTo("근태 담당");
        assertThat(TenantRoleService.name("가".repeat(50))).hasSize(50);
        for (String bad : Arrays.asList(null, "", "   ", "가".repeat(51))) {
            assertThatThrownBy(() -> TenantRoleService.name(bad)).isInstanceOf(RoleException.class)
                    .satisfies(e -> assertThat(((RoleException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Test
    void 서버가_아는_권한_코드만_받는다() {
        assertThat(TenantRoleService.permissions(List.of("EMP_READ_ALL", "EMP_READ_ALL", "CODE_WRITE")))
                .containsExactly("CODE_WRITE", "EMP_READ_ALL");
        assertThatThrownBy(() -> TenantRoleService.permissions(List.of("SUPER_POWER"))).isInstanceOf(RoleException.class)
                .hasMessageContaining("SUPER_POWER");
        assertThatThrownBy(() -> TenantRoleService.permissions(Arrays.asList((String) null)))
                .isInstanceOf(RoleException.class);
    }

    @Test
    void 새_고객사에는_공통_역할을_V063과_같은_규칙으로_복사한다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TenantRoleService.copyDefaults(jdbc, "T009");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).update(sql.capture(), eq("T009"));
        assertThat(sql.getAllValues().get(0)).contains("INSERT INTO tenant_role ").contains("FROM app_role")
                .contains("CASE WHEN role_code IN ('GROUP_ADMIN', 'DEPT_HEAD', 'EMPLOYEE') THEN 'N' ELSE 'Y' END");
        assertThat(sql.getAllValues().get(1)).contains("INSERT INTO tenant_role_permission ").contains("FROM app_role_permission");
    }

    private static final RolesResponse DEFS = new RolesResponse(List.of(
            new RoleView("GROUP_ADMIN", "그룹 관리자", true, false, false, List.of("ROLE_MANAGE", "EMP_READ_ALL"), 1),
            new RoleView("HR", "인사", true, true, false, List.of("EMP_READ_ALL", "EMP_WRITE", "NOT_IN_CODE"), 1),
            new RoleView("DEPT_HEAD", "부서장", true, false, true, List.of("EMP_READ_DEPT"), null),
            new RoleView("EMPLOYEE", "일반 사원", true, false, true, List.of("EMP_READ_SELF"), null)),
            List.of(new PermissionView("EMP_READ_ALL", "전체 사원 조회"), new PermissionView("EMP_READ_DEPT", "부서 사원 조회"),
                    new PermissionView("EMP_READ_SELF", "본인 조회"), new PermissionView("EMP_WRITE", "사원 수정"),
                    new PermissionView("ROLE_MANAGE", "역할·권한 관리")));

    private static Account account(String loginId, String empNo, String name) {
        return new Account(loginId, true, 1L, empNo, name, 10L);
    }

    @Test
    void 여러_역할의_권한을_합치고_권한마다_어느_역할에서_왔는지_적는다() {
        // DB 에 DEPT_HEAD 가 들어 있어도 부서장이 아니면 걸러내고, EMPLOYEE 는 항상 붙인다.
        UserRow r = TenantRoleService.row(account("kim", "E001", "김가짜"), List.of("HR", "GROUP_ADMIN", "DEPT_HEAD"), false,
                "인사팀", DEFS);
        assertThat(r.roles()).containsExactly("GROUP_ADMIN", "HR", "EMPLOYEE");
        assertThat(r.deptName()).isEqualTo("인사팀");
        assertThat(r.permissions()).extracting(UserPermission::permCode)
                .containsExactly("EMP_READ_ALL", "EMP_READ_SELF", "EMP_WRITE", "ROLE_MANAGE");
        assertThat(r.permissions().get(0).fromRoles()).containsExactly("GROUP_ADMIN", "HR");
        assertThat(r.permissions().get(0).permName()).isEqualTo("전체 사원 조회");
        assertThat(r.permissions().get(1).fromRoles()).containsExactly("EMPLOYEE");
        assertThat(r.permissions().get(3).fromRoles()).containsExactly("GROUP_ADMIN");
    }

    @Test
    void 부서장이면_DEPT_HEAD_권한이_붙고_역할이_없어도_EMPLOYEE_권한은_있다() {
        UserRow head = TenantRoleService.row(account("lee", "E002", "이가짜"), List.of(), true, null, DEFS);
        assertThat(head.roles()).containsExactly("DEPT_HEAD", "EMPLOYEE");
        assertThat(head.permissions()).extracting(UserPermission::permCode).containsExactly("EMP_READ_DEPT", "EMP_READ_SELF");
        // 고객사 역할 정의에 없는 역할 코드는 권한을 주지 않는다(로그인 해석과 같음).
        UserRow unknown = TenantRoleService.row(account("park", "E003", "박가짜"), List.of("CUSTOM_999"), false, null, DEFS);
        assertThat(unknown.roles()).containsExactly("EMPLOYEE", "CUSTOM_999");
        assertThat(unknown.permissions()).extracting(UserPermission::permCode).containsExactly("EMP_READ_SELF");
    }

    @Test
    void 검색_필터_정렬_페이지() {
        List<UserRow> all = List.of(
                TenantRoleService.row(account("kim", "E003", "김가짜"), List.of("HR"), false, null, DEFS),
                TenantRoleService.row(account("lee", "E001", "이가짜"), List.of("GROUP_ADMIN", "HR"), false, null, DEFS),
                TenantRoleService.row(new Account("admin", true, null, null, null, null), List.of(), false, null, DEFS),
                TenantRoleService.row(account("park", "E002", "박가짜"), List.of(), true, null, DEFS));

        assertThat(TenantRoleService.page(all, new UserQuery(null, null, null, "empNo", false, 0, 0)).rows())
                .extracting(UserRow::loginId).containsExactly("lee", "park", "kim", "admin");
        assertThat(TenantRoleService.page(all, new UserQuery(null, null, null, "permCount", true, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("lee", "kim", "park", "admin");
        assertThat(TenantRoleService.page(all, new UserQuery(null, null, null, "name", false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("kim", "park", "lee", "admin");
        // 검색: 이름·사번·아이디(대소문자 무시)
        assertThat(TenantRoleService.page(all, new UserQuery("박가", null, null, null, false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("park");
        assertThat(TenantRoleService.page(all, new UserQuery("e003", null, null, null, false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("kim");
        assertThat(TenantRoleService.page(all, new UserQuery("ADM", null, null, null, false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("admin");
        // 역할·권한 필터(자동 역할 포함)
        assertThat(TenantRoleService.page(all, new UserQuery(null, "HR", null, null, false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("lee", "kim");
        assertThat(TenantRoleService.page(all, new UserQuery(null, "DEPT_HEAD", null, null, false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("park");
        assertThat(TenantRoleService.page(all, new UserQuery(null, null, "ROLE_MANAGE", null, false, 0, 50)).rows())
                .extracting(UserRow::loginId).containsExactly("lee");
        // 페이지: 기본 50행, 크기 상한 200
        UserPage p = TenantRoleService.page(all, new UserQuery(null, null, null, null, false, 1, 3));
        assertThat(p.total()).isEqualTo(4);
        assertThat(p.rows()).extracting(UserRow::loginId).containsExactly("admin");
        assertThat(TenantRoleService.page(all, new UserQuery(null, null, null, null, false, 0, 0)).size()).isEqualTo(50);
        assertThat(TenantRoleService.page(all, new UserQuery(null, null, null, null, false, 0, 999)).size()).isEqualTo(200);
        assertThat(TenantRoleService.page(all, new UserQuery(null, null, null, null, false, 5, 50)).rows()).isEmpty();
    }
}
