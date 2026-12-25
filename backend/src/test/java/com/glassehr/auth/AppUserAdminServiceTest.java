package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.menu.MenuChangeLog;
import com.glassehr.org.OrgDeptService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 로그인 계정 관리(#444) 규칙: 자기 계정·마지막 그룹 관리자 사용 중지 거부, 다른 법인 계정 404, 잠금 풀기, 빈·너무 많은 요청 거부.
 * 실DB 흐름(만들기 두 경로·아이디 중복·사용 중지 계정 로그인 거부)은 AppUserAdminOracleTest.
 */
class AppUserAdminServiceTest {

    private static final AuthUser ADMIN = new AuthUser("T001", "C001", "C001", "admin1", null, Set.of("GROUP_ADMIN"),
            Set.of(Permission.ROLE_MANAGE), Set.of(), "127.0.0.1");

    private final AppUserRepository users = mock(AppUserRepository.class);
    private final TenantRoleService roles = mock(TenantRoleService.class);
    private final MenuChangeLog changes = mock(MenuChangeLog.class);
    private final AppUserAdminService service = new AppUserAdminService(mock(JdbcTemplate.class), users,
            mock(PasswordPolicy.class), mock(PasswordResetService.class), roles, mock(OrgDeptService.class), changes,
            Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneId.of("Asia/Seoul")));

    private static HttpStatus statusOf(Runnable r) {
        try {
            r.run();
        } catch (AppUserAdminService.AccountException e) {
            return e.status();
        }
        return null;
    }

    @Test
    void 자기_계정은_사용_중지할_수_없고_아무것도_바꾸지_않는다() {
        assertThat(statusOf(() -> service.setActive(ADMIN, " admin1 ", false))).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(users, never()).save(any());
        verify(changes, never()).record(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void 법인_전환_중이면_같은_아이디라도_다른_법인_계정이라_자기_자신이_아니다() {
        AuthUser switched = new AuthUser("T001", "C002", "C001", "admin1", null, Set.of("GROUP_ADMIN"),
                Set.of(Permission.ROLE_MANAGE), Set.of(), "127.0.0.1");
        when(users.findForUpdate("C002", "admin1")).thenReturn(Optional.empty());
        assertThat(statusOf(() -> service.setActive(switched, "admin1", false))).isEqualTo(HttpStatus.NOT_FOUND);
        verify(users).findForUpdate("C002", "admin1");
    }

    @Test
    void 마지막_사용_중_그룹_관리자는_사용_중지할_수_없다() {
        AppUser u = new AppUser("C001", "ga2", null, true, Set.of(AuthUser.ROLE_GROUP_ADMIN));
        when(users.findForUpdate("C001", "ga2")).thenReturn(Optional.of(u));
        when(roles.otherActiveGroupAdmins("T001", "C001", "ga2")).thenReturn(0);
        assertThat(statusOf(() -> service.setActive(ADMIN, "ga2", false))).isEqualTo(HttpStatus.CONFLICT);
        assertThat(u.isActive()).isTrue();
        verify(roles).lockTenant("T001");
        verify(users, never()).save(any());

        when(roles.otherActiveGroupAdmins("T001", "C001", "ga2")).thenReturn(1);
        service.setActive(ADMIN, "ga2", false);
        assertThat(u.isActive()).isFalse();
        verify(users).save(u);
        verify(changes).record(eq(ADMIN), eq(MenuChangeLog.APP_USER), eq("ga2"), any(), any());
    }

    @Test
    void 다른_법인이나_없는_계정은_404() {
        when(users.findForUpdate(anyString(), anyString())).thenReturn(Optional.empty());
        assertThat(statusOf(() -> service.setActive(ADMIN, "other", true))).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(statusOf(() -> service.unlock(ADMIN, "other"))).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(statusOf(() -> service.unlock(ADMIN, " "))).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(users, never()).save(any());
    }

    @Test
    void 잠금_풀기는_실패_횟수를_0으로_하고_기록한다() {
        AppUser u = new AppUser("C001", "emp1", 1L, true, Set.of());
        u.recordFailure(LocalDateTime.of(2026, 12, 20, 8, 0), 1, Duration.ofMinutes(30));
        when(users.findForUpdate("C001", "emp1")).thenReturn(Optional.of(u));
        service.unlock(ADMIN, "emp1");
        assertThat(u.getFailedLoginCount()).isZero();
        assertThat(u.getLockedUntil()).isNull();
        verify(users).save(u);
        verify(changes).record(eq(ADMIN), eq(MenuChangeLog.APP_USER), eq("emp1"), any(), any());
    }

    @Test
    void 빈_요청과_한도를_넘는_요청은_400() {
        assertThat(statusOf(() -> service.create(ADMIN, null))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> service.create(ADMIN, new AppUserAdminService.CreateRequest(List.of()))))
                .isEqualTo(HttpStatus.BAD_REQUEST);
        List<AppUserAdminService.CreateItem> many = java.util.stream.LongStream
                .rangeClosed(1, AppUserAdminService.MAX_BATCH + 1)
                .mapToObj(i -> new AppUserAdminService.CreateItem(i, null)).toList();
        assertThat(statusOf(() -> service.create(ADMIN, new AppUserAdminService.CreateRequest(many))))
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void 관리_API_경로로_넘길_수_없는_아이디는_만들지_않는다() {
        assertThat(AppUserAdminService.pathSafe("S01-2026-001")).isTrue();
        assertThat(AppUserAdminService.pathSafe("kim.minsu")).isTrue();
        for (String bad : List.of("a/b", "a\\b", "a;b", "a%2Fb", ".", "..")) {
            assertThat(AppUserAdminService.pathSafe(bad)).as(bad).isFalse();
        }
    }

    @Test
    void 만든_결과_문자열에_임시_비밀번호가_없다() {
        AppUserAdminService.Created c = new AppUserAdminService.Created(1L, "S01-2026-001", "예시", "S01-2026-001",
                AppUserAdminService.Method.TEMP, "Secret-Temp-123");
        assertThat(c.toString()).doesNotContain("Secret-Temp-123");
    }

    @Test
    void SSO_강제_고객사면_설정_링크도_임시_비밀번호도_없이_만들고_SSO로_안내한다() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordResetService resets = mock(PasswordResetService.class);
        AppUserAdminService s = new AppUserAdminService(jdbc, users, mock(PasswordPolicy.class), resets, roles,
                mock(OrgDeptService.class), changes, Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"),
                        ZoneId.of("Asia/Seoul")));
        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
        when(rs.getLong(1)).thenReturn(7L);
        when(rs.getString(2)).thenReturn("S01-2026-007");
        when(rs.getString(3)).thenReturn("가짜사원");
        when(rs.getString(4)).thenReturn("ACTIVE");
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq("C001"), eq(7L)))
                .thenAnswer(inv -> List.of(inv.<org.springframework.jdbc.core.RowMapper<?>>getArgument(1).mapRow(rs, 0)));
        when(resets.passwordAllowed("T001", "C001", "S01-2026-007")).thenReturn(false);

        AppUserAdminService.CreateResult r = s.create(ADMIN,
                new AppUserAdminService.CreateRequest(List.of(new AppUserAdminService.CreateItem(7L, null))));

        assertThat(r.created()).singleElement().satisfies(c -> {
            assertThat(c.method()).isEqualTo(AppUserAdminService.Method.SSO);
            assertThat(c.temporaryPassword()).isNull();
        });
        assertThat(r.mails()).isEmpty();
        verify(resets, never()).setupMail(any(), any(), any(), any());
        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("password_must_change_yn) VALUES"), eq("C001"),
                eq("S01-2026-007"), eq(7L));
    }
}
