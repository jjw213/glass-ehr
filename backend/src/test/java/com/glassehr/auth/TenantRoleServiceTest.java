package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.glassehr.auth.TenantRoleService.RoleException;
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
}
