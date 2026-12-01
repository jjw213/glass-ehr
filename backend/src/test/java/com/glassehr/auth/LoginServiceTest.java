package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.LoginAccessLog.Event;
import com.glassehr.auth.LoginAccessLog.FailReason;
import com.glassehr.auth.LoginService.Outcome;
import com.glassehr.tenant.EnterCompanyGate;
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

/** 로그인 판정·잠금·접속기록(DB 없이). 실패 3회·잠금 10분으로 설정한다. */
class LoginServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 19, 9, 0);
    private static final String PW = "correct-horse-1";
    private static final String PW_B = "battery-staple-2";
    private static final String A = "C001";
    private static final String B = "C002";
    /** 로그인 전에 식별한 고객사(#153). */
    private static final String T = "T001";

    private AppUserRepository users;
    private LoginAccessLogRepository logs;
    private EnterCompanyGate gate;
    private TenantSettingRepository tenantSettings;
    private final List<LoginAccessLog> saved = new ArrayList<>();
    private AppUser user;
    private AppUser userB;

    @BeforeEach
    void setUp() {
        users = mock(AppUserRepository.class);
        logs = mock(LoginAccessLogRepository.class);
        gate = mock(EnterCompanyGate.class);
        // 고객사 설정 값이 없으면 서버 기본값(여기서는 실패 3회·잠금 10분)을 쓴다(#172).
        tenantSettings = mock(TenantSettingRepository.class);
        when(tenantSettings.find(anyString(), any())).thenReturn(Optional.empty());
        when(gate.allows(A)).thenReturn(true);
        when(gate.allows(B)).thenReturn(true);
        // 두 법인 모두 이용 중인 고객사 T001 소속(#151).
        when(gate.tenantOf(A)).thenReturn("T001");
        when(gate.tenantOf(B)).thenReturn("T001");
        when(gate.tenantUsable("T001")).thenReturn(true);
        when(logs.save(any())).thenAnswer(inv -> {
            saved.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        user = new AppUser(A, "u1", null, true, Set.of());
        user.changePassword(LoginService.hash(PW), T0.minusDays(1));
        // 같은 아이디 u1 이 법인 B 에도 있고 비밀번호가 다르다(#119).
        userB = new AppUser(B, "u1", null, true, Set.of());
        userB.changePassword(LoginService.hash(PW_B), T0.minusDays(1));
        when(users.findForUpdate(anyString(), anyString())).thenReturn(Optional.empty());
        when(users.findForUpdate(A, "u1")).thenReturn(Optional.of(user));
        when(users.findForUpdate(B, "u1")).thenReturn(Optional.of(userB));
    }

    private LoginService at(LocalDateTime now) {
        Clock clock = Clock.fixed(now.atZone(SEOUL).toInstant(), SEOUL);
        TenantSettingService settings = new TenantSettingService(tenantSettings,
                Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, 3, TenantSettingKey.AUTH_LOCK_MINUTES, 10), clock);
        return new LoginService(users, logs, gate, settings, clock);
    }

    private LoginAccessLog last() {
        return saved.get(saved.size() - 1);
    }

    @Test
    void 고객사가_이용_불가면_비밀번호가_맞아도_거부하고_실패_횟수는_그대로다() {
        when(gate.tenantUsable("T001")).thenReturn(false);
        at(T0).login(T,A, "u1", "wrong", "10.0.0.1");
        LoginService.Result r = at(T0).login(T,A, "u1", PW, "10.0.0.1");
        assertThat(r.outcome()).isEqualTo(Outcome.TENANT_UNAVAILABLE);
        assertThat(r.tenantId()).isNull();
        assertThat(user.getFailedLoginCount()).isEqualTo(1);
        assertThat(last().getEvent()).isEqualTo(Event.LOGIN_FAILURE);
        assertThat(last().getFailReason()).isEqualTo(FailReason.TENANT_UNAVAILABLE);
        // 비밀번호가 틀리면 고객사 상태를 알리지 않는다.
        assertThat(at(T0).login(T,A, "u1", "wrong", "10.0.0.1").outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
    }

    @Test
    void 맞는_비밀번호면_성공하고_실패_횟수를_지운다() {
        at(T0).login(T,A, "u1", "wrong", "10.0.0.1");
        LoginService.Result r = at(T0).login(T," C001 ", "  u1 ", PW, "10.0.0.1");
        assertThat(r.outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(r.enterCd()).isEqualTo(A);
        assertThat(r.loginId()).isEqualTo("u1");
        assertThat(user.getFailedLoginCount()).isZero();
        assertThat(last().getEvent()).isEqualTo(Event.LOGIN_SUCCESS);
        assertThat(last().getEnterCd()).isEqualTo(A);
        assertThat(last().getFailReason()).isNull();
        assertThat(last().getClientIp()).isEqualTo("10.0.0.1");
        assertThat(last().getOccurredAt()).isEqualTo(T0);
    }

    @Test
    void 같은_아이디가_두_법인에_있으면_법인마다_자기_비밀번호로_로그인한다() {
        LoginService.Result a = at(T0).login(T,A, "u1", PW, null);
        assertThat(a.outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(a.enterCd()).isEqualTo(A);
        LoginService.Result b = at(T0).login(T,B, "u1", PW_B, null);
        assertThat(b.outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(b.enterCd()).isEqualTo(B);
        assertThat(last().getEnterCd()).isEqualTo(B);
    }

    @Test
    void 다른_법인의_비밀번호로는_실패하고_그_법인_계정만_실패를_센다() {
        assertThat(at(T0).login(T,A, "u1", PW_B, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(last().getFailReason()).isEqualTo(FailReason.BAD_PASSWORD);
        assertThat(last().getEnterCd()).isEqualTo(A);
        assertThat(at(T0).login(T,B, "u1", PW, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(user.getFailedLoginCount()).isEqualTo(1);
        assertThat(userB.getFailedLoginCount()).isEqualTo(1);
    }

    @Test
    void 잠금은_법인_아이디_단위다() {
        for (int i = 0; i < 3; i++) {
            at(T0).login(T,A, "u1", "bad", null);
        }
        assertThat(at(T0).login(T,A, "u1", PW, null).outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(at(T0).login(T,B, "u1", PW_B, null).outcome()).isEqualTo(Outcome.SUCCESS);
    }

    @Test
    void 없는_법인_사용중지_법인은_없는_아이디와_같은_응답이다() {
        when(gate.allows("C999")).thenReturn(false);
        LoginService.Result r = at(T0).login(T,"C999", "u1", PW, null);
        assertThat(r.outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(r.lockedUntil()).isNull();
        assertThat(last().getFailReason()).isEqualTo(FailReason.UNKNOWN_USER);
        assertThat(last().getEnterCd()).isEqualTo("C999");
        // 형식이 맞지 않는 법인 코드는 접속기록에 NULL 로 남긴다.
        assertThat(at(T0).login(T,"bad-code!", "u1", PW, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(last().getEnterCd()).isNull();
        verify(users, never()).findForUpdate("C999", "u1");
    }

    @Test
    void 식별된_고객사_밖의_법인은_비밀번호가_맞아도_없는_아이디와_같은_응답이다() {
        // 법인 B 를 다른 고객사(T002) 소속으로 바꾼다(#153). 고객사 T001 로 식별된 로그인 화면에서 B 로 로그인할 수 없다.
        when(gate.tenantOf(B)).thenReturn("T002");
        LoginService.Result r = at(T0).login(T, B, "u1", PW_B, null);
        assertThat(r.outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(r.tenantId()).isNull();
        assertThat(last().getFailReason()).isEqualTo(FailReason.UNKNOWN_USER);
        verify(users, never()).findForUpdate(B, "u1");
        // 고객사를 정하지 못한 로그인도 같은 응답.
        assertThat(at(T0).login(null, A, "u1", PW, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        // 그 고객사(T002)로 식별했으면 로그인된다.
        when(gate.tenantUsable("T002")).thenReturn(true);
        LoginService.Result ok = at(T0).login("T002", B, "u1", PW_B, null);
        assertThat(ok.outcome()).isEqualTo(Outcome.SUCCESS);
        assertThat(ok.tenantId()).isEqualTo("T002");
    }

    @Test
    void 없는_아이디_사용중지_비밀번호_미설정은_같은_응답이고_사유만_기록한다() {
        assertThat(at(T0).login(T,A, "nobody", PW, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(last().getFailReason()).isEqualTo(FailReason.UNKNOWN_USER);
        assertThat(last().getLoginId()).isEqualTo("nobody");

        AppUser off = new AppUser(A, "off", null, false, Set.of());
        off.changePassword(LoginService.hash(PW), T0);
        when(users.findForUpdate(A, "off")).thenReturn(Optional.of(off));
        assertThat(at(T0).login(T,A, "off", PW, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(last().getFailReason()).isEqualTo(FailReason.INACTIVE);

        when(users.findForUpdate(A, "nopw")).thenReturn(Optional.of(new AppUser(A, "nopw", null, true, Set.of())));
        assertThat(at(T0).login(T,A, "nopw", PW, null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(last().getFailReason()).isEqualTo(FailReason.NO_PASSWORD);
        verify(users, never()).save(any());
    }

    @Test
    void 설정한_횟수만큼_틀리면_잠기고_잠긴_동안은_맞는_비밀번호도_거부한다() {
        assertThat(at(T0).login(T,A, "u1", "x1", null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(at(T0).login(T,A, "u1", "x2", null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(last().isLocked()).isFalse();
        LoginService.Result third = at(T0).login(T,A, "u1", "x3", null);
        assertThat(third.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(third.lockedUntil()).isEqualTo(T0.plusMinutes(10));
        assertThat(last().getFailReason()).isEqualTo(FailReason.BAD_PASSWORD);
        assertThat(last().isLocked()).isTrue();

        LoginService.Result during = at(T0.plusMinutes(9).plusSeconds(59)).login(T,A, "u1", PW, null);
        assertThat(during.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(last().getFailReason()).isEqualTo(FailReason.LOCKED);
        assertThat(user.getFailedLoginCount()).isEqualTo(3);
    }

    @Test
    void 잠금_시각이_지나면_풀리고_실패_횟수를_다시_센다() {
        for (int i = 0; i < 3; i++) {
            at(T0).login(T,A, "u1", "bad", null);
        }
        // 잠금 종료 시각 정각에는 풀린 것으로 본다.
        assertThat(at(T0.plusMinutes(10)).login(T,A, "u1", "bad", null).outcome()).isEqualTo(Outcome.BAD_CREDENTIALS);
        assertThat(user.getFailedLoginCount()).isEqualTo(1);
        assertThat(user.getLockedUntil()).isNull();
        assertThat(at(T0.plusMinutes(10)).login(T,A, "u1", PW, null).outcome()).isEqualTo(Outcome.SUCCESS);
    }

    @Test
    void 로그아웃을_기록한다() {
        at(T0).logout(A, "u1", "10.0.0.2");
        assertThat(last().getEvent()).isEqualTo(Event.LOGOUT);
        assertThat(last().getEnterCd()).isEqualTo(A);
        assertThat(last().isLocked()).isFalse();
    }

    @Test
    void 해시는_BCrypt_형식이고_원문과_다르다() {
        String h = LoginService.hash(PW);
        assertThat(h).startsWith("$2").hasSize(60).doesNotContain(PW);
    }

    @Test
    void 잘못된_설정값은_거부한다() {
        assertThatThrownBy(() -> new TenantSettingService(tenantSettings,
                Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, 0, TenantSettingKey.AUTH_LOCK_MINUTES, 10),
                Clock.systemUTC())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TenantSettingService(tenantSettings,
                Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, 3, TenantSettingKey.AUTH_LOCK_MINUTES, 0),
                Clock.systemUTC())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 고객사_설정의_실패_허용_횟수와_잠금_시간을_쓴다() {
        // 법인 B 는 다른 고객사 T002 소속이고 T002 는 5회·60분으로 정했다(#172). 법인 A(T001)는 기본값 3회·10분.
        when(gate.tenantOf(B)).thenReturn("T002");
        when(gate.tenantUsable("T002")).thenReturn(true);
        when(tenantSettings.find("T002", TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS)).thenReturn(Optional.of(5));
        when(tenantSettings.find("T002", TenantSettingKey.AUTH_LOCK_MINUTES)).thenReturn(Optional.of(60));
        for (int i = 0; i < 3; i++) {
            at(T0).login(T, A, "u1", "wrong", null);
            at(T0).login("T002", B, "u1", "wrong", null);
        }
        assertThat(user.getLockedUntil()).isEqualTo(T0.plusMinutes(10));
        assertThat(userB.getLockedUntil()).isNull();
        at(T0).login("T002", B, "u1", "wrong", null);
        assertThat(at(T0).login("T002", B, "u1", "wrong", null).outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(userB.getLockedUntil()).isEqualTo(T0.plusMinutes(60));
    }
}
