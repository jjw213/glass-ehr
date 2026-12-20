package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.auth.LoginAccessLog.Event;
import com.glassehr.auth.LoginAccessLog.FailReason;
import com.glassehr.auth.LoginService.Outcome;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingTestSupport;
import com.glassehr.tenant.TenantSettingKey;
import com.glassehr.tenant.TenantSettingRepository;
import com.glassehr.tenant.TenantSettingService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 내 비밀번호 변경(#255, DB 없이). 실패 허용 3회·잠금 10분. 같은 아이디 u1 이 법인 C001·C002 에 따로 있다. */
class MyPasswordServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 20, 9, 0);
    private static final String PW = "correct-horse-1";
    private static final String PW_B = "battery-staple-2";
    private static final String NEW_PW = "new-secret-77";
    private static final String A = "C001";
    private static final String B = "C002";
    private static final String T = "T001";

    private AppUserRepository users;
    private LoginAccessLogRepository logs;
    private EnterCompanyGate gate;
    private TenantSettingRepository tenantSettingRepo;
    private final List<LoginAccessLog> saved = new ArrayList<>();
    private AppUser user;
    private AppUser userB;

    @BeforeEach
    void setUp() {
        users = mock(AppUserRepository.class);
        logs = mock(LoginAccessLogRepository.class);
        gate = mock(EnterCompanyGate.class);
        tenantSettingRepo = mock(TenantSettingRepository.class);
        when(tenantSettingRepo.find(anyString(), any())).thenReturn(Optional.empty());
        when(gate.allows(anyString())).thenReturn(true);
        when(gate.tenantOf(anyString())).thenReturn(T);
        when(gate.tenantUsable(T)).thenReturn(true);
        when(logs.save(any())).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        user = new AppUser(A, "u1", 1L, true, Set.of());
        user.changePassword(LoginService.hash(PW), T0.minusDays(30));
        userB = new AppUser(B, "u1", 2L, true, Set.of());
        userB.changePassword(LoginService.hash(PW_B), T0.minusDays(30));
        when(users.findForUpdate(anyString(), anyString())).thenReturn(Optional.empty());
        when(users.findForUpdate(A, "u1")).thenReturn(Optional.of(user));
        when(users.findForUpdate(B, "u1")).thenReturn(Optional.of(userB));
    }

    private Clock clock() {
        return Clock.fixed(T0.atZone(SEOUL).toInstant(), SEOUL);
    }

    private TenantSettingService tenantSettings() {
        return new TenantSettingService(tenantSettingRepo,
                Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, 3, TenantSettingKey.AUTH_LOCK_MINUTES, 10), clock());
    }

    private MyPasswordService service(int minLength) {
        PasswordPolicy policy = new PasswordPolicy(
                EnterSettingTestSupport.defaults(Map.of(EnterSettingKey.PASSWORD_MIN_LENGTH, minLength)));
        return new MyPasswordService(users, logs, tenantSettings(), policy, clock());
    }

    private MyPasswordService service() {
        return service(8);
    }

    private LoginService login() {
        return new LoginService(users, logs, gate, tenantSettings(), clock());
    }

    /** 법인 C001 의 u1 으로 로그인한 세션(법인 전환 중이면 enterCd 가 다르다). */
    private static AuthUser me(String currentEnter) {
        return new AuthUser(T, currentEnter, A, "u1", 1L, Set.of(AuthUser.ROLE_EMPLOYEE), Set.of(), Set.of(), "10.0.0.1");
    }

    private LoginAccessLog last() {
        return saved.get(saved.size() - 1);
    }

    private static HttpStatus statusOf(Runnable r) {
        try {
            r.run();
        } catch (MyPasswordService.ChangeException e) {
            return e.status();
        }
        return null;
    }

    @Test
    void 성공하면_새_비밀번호로_로그인되고_옛_비밀번호는_안_되며_기록이_남는다() {
        service().change(me(A), PW, NEW_PW);
        assertThat(user.getPasswordChangedAt()).isEqualTo(T0);
        assertThat(user.getPasswordHash()).doesNotContain(NEW_PW);
        assertThat(last().getEvent()).isEqualTo(Event.PASSWORD_CHANGE);
        assertThat(last().getFailReason()).isNull();
        assertThat(login().login(T, A, "u1", NEW_PW, "10.0.0.1").outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(login().login(T, A, "u1", PW, "10.0.0.1").outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
    }

    @Test
    void 현재_비밀번호가_틀리면_400이고_실패_횟수가_늘며_허용_횟수에_닿으면_잠긴다() {
        assertThat(statusOf(() -> service().change(me(A), "wrong-pass", NEW_PW))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(user.getFailedLoginCount()).isEqualTo(1);
        assertThat(last().getEvent()).isEqualTo(Event.PASSWORD_CHANGE_FAIL);
        assertThat(last().getFailReason()).isEqualTo(FailReason.BAD_PASSWORD);
        assertThat(statusOf(() -> service().change(me(A), "wrong-pass", NEW_PW))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> service().change(me(A), "wrong-pass", NEW_PW))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(user.getFailedLoginCount()).isEqualTo(3);
        assertThat(last().isLocked()).isTrue();
        // 잠긴 동안은 맞는 비밀번호도 거부하고(423) 로그인도 잠겨 있다(같은 잠금 규칙).
        assertThat(statusOf(() -> service().change(me(A), PW, NEW_PW))).isEqualTo(HttpStatus.LOCKED);
        assertThat(last().getFailReason()).isEqualTo(FailReason.LOCKED);
        assertThat(login().login(T, A, "u1", PW, "10.0.0.1").outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(login().login(T, A, "u1", NEW_PW, "10.0.0.1").outcome()).isEqualTo(Outcome.LOCKED);
    }

    @Test
    void 규칙에_맞지_않는_새_비밀번호는_400이고_바꾸지_않는다() {
        String before = user.getPasswordHash();
        assertThat(statusOf(() -> service().change(me(A), PW, "short7!"))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> service().change(me(A), PW, "u1"))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> service().change(me(A), PW, "가".repeat(24) + "a"))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service().change(me(A), PW, PW)).hasMessage(PasswordPolicy.SAME_AS_CURRENT);
        assertThat(last().getFailReason()).isEqualTo(FailReason.POLICY_VIOLATION);
        // 법인 최소 길이 10 이면 9자 거부.
        assertThat(statusOf(() -> service(10).change(me(A), PW, "abcdefg12"))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(user.getPasswordHash()).isEqualTo(before);
        // 현재 비밀번호는 맞았으니 실패 횟수로 세지 않는다.
        assertThat(user.getFailedLoginCount()).isZero();
        service(10).change(me(A), PW, "abcdefg123");
        assertThat(user.getPasswordHash()).isNotEqualTo(before);
    }

    @Test
    void 지원_전환_세션은_403이고_아무것도_바꾸지_않는다() {
        AuthUser support = me(A).withSupport(new SupportContext(9L, "admin1", 99L, "관리자", "대상자", T0.plusMinutes(30)));
        String before = user.getPasswordHash();
        assertThat(statusOf(() -> service().change(support, PW, NEW_PW))).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(service().available(support)).isFalse();
        assertThat(service().rule(support).available()).isFalse();
        assertThat(user.getPasswordHash()).isEqualTo(before);
        assertThat(user.getFailedLoginCount()).isZero();
    }

    @Test
    void SSO_강제_고객사의_일반_계정은_403_비상용_계정은_허용() {
        MyPasswordService s = service();
        // 비상용 계정은 C002 의 u1 만이라고 둔다(SsoService.passwordAllowed 와 같은 모양).
        s.setPasswordLogin((tenant, ent, id) -> B.equals(ent) && "u1".equals(id));
        assertThat(statusOf(() -> s.change(me(A), PW, NEW_PW))).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(s.available(me(A))).isFalse();
        AuthUser breakGlass = new AuthUser(T, B, B, "u1", 2L, Set.of(AuthUser.ROLE_ADMIN), Set.of(), Set.of(), "10.0.0.1");
        assertThat(s.available(breakGlass)).isTrue();
        s.change(breakGlass, PW_B, NEW_PW);
        assertThat(login().login(T, B, "u1", NEW_PW, "10.0.0.1").outcome()).isEqualTo(Outcome.SUCCESS);
    }

    @Test
    void 법인_전환_중이어도_로그인한_법인_계정만_바뀌고_다른_법인의_같은_아이디는_그대로다() {
        String beforeB = userB.getPasswordHash();
        // C001 로 로그인해 C002 로 전환한 세션: 바뀌는 건 주체 법인 C001 의 u1 이다.
        service().change(me(B), PW, NEW_PW);
        assertThat(userB.getPasswordHash()).isEqualTo(beforeB);
        assertThat(login().login(T, B, "u1", PW_B, "10.0.0.1").outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(login().login(T, A, "u1", NEW_PW, "10.0.0.1").outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(last().getEnterCd()).isEqualTo(A);
        // C002 의 비밀번호를 현재 비밀번호로 넣어도 C001 계정 기준으로 틀린 것이다.
        assertThat(statusOf(() -> service().change(me(A), PW_B, "another-pass-9"))).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void 규칙_안내는_법인_최소_길이를_준다() {
        MyPasswordService.Rule r = service(12).rule(me(A));
        assertThat(r.available()).isTrue();
        assertThat(r.minLength()).isEqualTo(12);
        assertThat(r.maxBytes()).isEqualTo(72);
        assertThat(r.text()).contains("12자 이상");
    }
}
