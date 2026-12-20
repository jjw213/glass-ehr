package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.menu.MenuChangeLog;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** 관리자 비밀번호 초기화(#256): 현재 법인 계정만, 자기 자신 거부, 해시 저장·변경 필요·잠금 해제, 감사 기록에 비밀번호 없음. */
class AdminPasswordResetServiceTest {

    private static final AuthUser ADMIN = new AuthUser("T001", "C001", "C001", "admin1", null, Set.of("ADMIN"),
            Set.of(Permission.ROLE_MANAGE), Set.of(), "127.0.0.1");

    private final AppUserRepository users = mock(AppUserRepository.class);
    private final PasswordPolicy policy = mock(PasswordPolicy.class);
    private final MenuChangeLog changes = mock(MenuChangeLog.class);
    private final AdminPasswordResetService service = new AdminPasswordResetService(users, policy, changes,
            Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneId.of("Asia/Seoul")));

    private static HttpStatus statusOf(Runnable r) {
        try {
            r.run();
        } catch (AdminPasswordResetService.ResetException e) {
            return e.status();
        }
        return null;
    }

    @Test
    void 초기화하면_해시로_저장하고_변경_필요_잠금_해제_후_기록한다() {
        AppUser u = new AppUser("C001", "emp1", 1L, true, Set.of());
        u.recordFailure(LocalDateTime.of(2026, 12, 20, 8, 0), 1, java.time.Duration.ofMinutes(30));
        when(users.findForUpdate("C001", "emp1")).thenReturn(Optional.of(u));
        when(policy.minLength("C001")).thenReturn(8);

        AdminPasswordResetService.Result r = service.reset(ADMIN, " emp1 ");

        assertThat(r.loginId()).isEqualTo("emp1");
        assertThat(r.temporaryPassword()).hasSize(AdminPasswordResetService.TEMP_MIN_LENGTH);
        assertThat(new BCryptPasswordEncoder().matches(r.temporaryPassword(), u.getPasswordHash())).isTrue();
        assertThat(u.isPasswordMustChange()).isTrue();
        assertThat(u.getFailedLoginCount()).isZero();
        assertThat(u.getLockedUntil()).isNull();
        verify(users).save(u);
        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        verify(changes).record(eq(ADMIN), eq(MenuChangeLog.PASSWORD_RESET), eq("emp1"), eq(null), after.capture());
        assertThat(after.getValue().toString()).doesNotContain(r.temporaryPassword());
        assertThat(r.toString()).doesNotContain(r.temporaryPassword());
    }

    @Test
    void 자기_자신은_400_다른_법인이나_없는_계정은_404이고_아무것도_바꾸지_않는다() {
        assertThat(statusOf(() -> service.reset(ADMIN, "admin1"))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> service.reset(ADMIN, " "))).isEqualTo(HttpStatus.BAD_REQUEST);
        when(users.findForUpdate(anyString(), anyString())).thenReturn(Optional.empty());
        assertThat(statusOf(() -> service.reset(ADMIN, "other"))).isEqualTo(HttpStatus.NOT_FOUND);
        // 법인 전환 중이면 현재 법인(C002) 계정에서 찾는다. 같은 아이디라도 다른 법인 계정은 자기 자신이 아니다.
        AuthUser switched = new AuthUser("T001", "C002", "C001", "admin1", null, Set.of("GROUP_ADMIN"),
                Set.of(Permission.ROLE_MANAGE), Set.of(), "127.0.0.1");
        assertThat(statusOf(() -> service.reset(switched, "admin1"))).isEqualTo(HttpStatus.NOT_FOUND);
        verify(users).findForUpdate("C002", "admin1");
        verify(users, never()).save(any());
        verify(changes, never()).record(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void 임시_비밀번호는_규칙을_지키고_읽기_쉬운_글자만_쓴다() {
        for (int len : new int[] {14, 20, 64}) {
            for (int i = 0; i < 50; i++) {
                String p = AdminPasswordResetService.temporaryPassword(len, "emp1");
                assertThat(p).hasSize(len).doesNotContainPattern("[0O1lIo]").matches("[A-Za-z2-9-]+")
                        .doesNotEndWith("-");
                assertThat(PasswordPolicy.violation(p, len, "emp1")).isNull();
            }
        }
    }
}
