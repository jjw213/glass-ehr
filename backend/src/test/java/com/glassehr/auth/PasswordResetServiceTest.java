package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.EnterCompanyRepository;
import com.glassehr.tenant.Tenant;
import com.glassehr.tenant.TenantRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 비밀번호 찾기(#257): 없는 계정·메일 없는 계정·정상 계정 응답이 같음, 요청 횟수 제한, 토큰 만료·재사용·이전 토큰 무효,
 * 다른 고객사(법인) 토큰으로 변경 불가, SSO 강제, SMTP 미설정 시 꺼짐.
 */
class PasswordResetServiceTest {

    private static final String IP = "10.0.0.1";
    private static final String STRONG = "Newpass#2026";

    /** 시각을 앞으로 돌릴 수 있는 시계. */
    static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-12-22T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Seoul");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** 메모리 저장소(DB 없이). */
    static final class MemStore extends PasswordResetStore {
        record Req(String tenantId, String enterCd, String loginId, String ip, LocalDateTime at) {
        }

        final List<Req> requests = new ArrayList<>();
        final Map<String, TokenRow> tokens = new HashMap<>();
        final Map<Long, String> emails = new HashMap<>();

        MemStore() {
            super(mock(JdbcTemplate.class));
        }

        @Override
        public void recordRequest(String tenantId, String enterCd, String loginId, String clientIp, LocalDateTime now) {
            requests.add(new Req(tenantId, enterCd, loginId, clientIp, now));
        }

        @Override
        public int countAccountRequests(String tenantId, String enterCd, String loginId, LocalDateTime since) {
            return (int) requests.stream().filter(r -> r.tenantId().equals(tenantId) && r.enterCd().equals(enterCd)
                    && r.loginId().equals(loginId) && !r.at().isBefore(since)).count();
        }

        @Override
        public int countIpRequests(String enterCd, String clientIp, LocalDateTime since) {
            return (int) requests.stream().filter(r -> enterCd.equals(r.enterCd()) && clientIp.equals(r.ip())
                    && !r.at().isBefore(since)).count();
        }

        @Override
        public Optional<String> workEmail(String enterCd, Long empId) {
            return Optional.ofNullable(emails.get(empId));
        }

        @Override
        public void replaceToken(String tokenHash, String tenantId, String enterCd, String loginId, LocalDateTime now,
                LocalDateTime expiresAt) {
            revoke(enterCd, loginId);
            tokens.put(tokenHash, new TokenRow(tenantId, enterCd, loginId, expiresAt, false, false));
        }

        @Override
        public Optional<TokenRow> findToken(String tokenHash, boolean forUpdate) {
            return Optional.ofNullable(tokens.get(tokenHash));
        }

        @Override
        public void markUsed(String tokenHash, String enterCd, String loginId, LocalDateTime now) {
            TokenRow r = tokens.get(tokenHash);
            tokens.put(tokenHash, new TokenRow(r.tenantId(), r.enterCd(), r.loginId(), r.expiresAt(), true, r.revoked()));
            revoke(enterCd, loginId);
        }

        private void revoke(String enterCd, String loginId) {
            tokens.replaceAll((h, r) -> r.enterCd().equals(enterCd) && r.loginId().equals(loginId) && !r.used()
                    ? new TokenRow(r.tenantId(), r.enterCd(), r.loginId(), r.expiresAt(), false, true) : r);
        }
    }

    private final AppUserRepository users = mock(AppUserRepository.class);
    private final MemStore store = new MemStore();
    private final EnterCompanyGate companies = mock(EnterCompanyGate.class);
    private final EnterCompanyRepository enterCompanies = mock(EnterCompanyRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final PasswordPolicy policy = mock(PasswordPolicy.class);
    private final LoginAccessLogRepository logs = mock(LoginAccessLogRepository.class);
    private final MovableClock clock = new MovableClock();
    private PasswordResetMailer mailer;
    private PasswordResetService service;
    private AppUser emp1;

    @SuppressWarnings("unchecked")
    private static PasswordResetMailer mailer(String host) {
        ObjectProvider<JavaMailSender> senders = mock(ObjectProvider.class);
        when(senders.getIfAvailable()).thenReturn(mock(JavaMailSender.class));
        return new PasswordResetMailer(senders, host, "noreply@example.com", "https://{slug}.hr.example.com/");
    }

    @BeforeEach
    void setUp() {
        mailer = mailer("smtp.example.com");
        service = new PasswordResetService(users, store, mailer, companies, enterCompanies, tenants, policy, logs, clock);
        for (String ent : new String[] {"C001", "C002"}) {
            when(companies.allows(ent)).thenReturn(true);
            when(companies.tenantOf(ent)).thenReturn("T001");
        }
        when(companies.allows("D001")).thenReturn(true);
        when(companies.tenantOf("D001")).thenReturn("T002");
        when(companies.tenantUsable(anyString())).thenReturn(true);
        Tenant t = mock(Tenant.class);
        when(t.usableAt(any())).thenReturn(true);
        when(t.getTenantName()).thenReturn("데모고객사");
        when(t.getSlug()).thenReturn("demo-a");
        when(tenants.findById("T001")).thenReturn(Optional.of(t));
        when(tenants.findById("T002")).thenReturn(Optional.of(t));
        when(policy.minLength(anyString())).thenReturn(8);
        when(users.find(anyString(), anyString())).thenReturn(Optional.empty());
        emp1 = user("C001", "emp1", 1L);
        user("C001", "nomail", 2L);
        user("D001", "emp9", 9L);
        store.emails.put(1L, "emp1@example.com");
        store.emails.put(9L, "emp9@example.com");
    }

    private AppUser user(String ent, String id, Long empId) {
        AppUser u = new AppUser(ent, id, empId, true, Set.of());
        when(users.find(ent, id)).thenReturn(Optional.of(u));
        when(users.findForUpdate(ent, id)).thenReturn(Optional.of(u));
        return u;
    }

    private static HttpStatus statusOf(Runnable r) {
        try {
            r.run();
        } catch (PasswordResetService.ResetException e) {
            return e.status();
        }
        return null;
    }

    private static String codeOf(Runnable r) {
        try {
            r.run();
        } catch (PasswordResetService.ResetException e) {
            return e.code();
        }
        return null;
    }

    /** 메일 링크에서 토큰을 꺼낸다. */
    private String requestToken(String tenantId, String ent, String id) {
        PasswordResetService.RequestResult r = service.request(tenantId, ent, id, IP);
        String link = r.mail().orElseThrow().link();
        return link.substring(link.indexOf("token=") + "token=".length());
    }

    @Test
    void 없는_계정의_첫_요청도_법인을_잠근_뒤_두_한도를_확인하고_기록한다() {
        MemStore tracked = spy(store);
        PasswordResetService reset = new PasswordResetService(users, tracked, mailer, companies, enterCompanies,
                tenants, policy, logs, clock);
        reset.request("T001", "C001", "ghost", IP);

        LocalDateTime now = LocalDateTime.now(clock);
        InOrder order = inOrder(tracked);
        order.verify(tracked).lockRequestLimits("C001");
        order.verify(tracked).countAccountRequests("T001", "C001", "ghost", now.minusMinutes(15));
        order.verify(tracked).countIpRequests("C001", IP, now.minusMinutes(15));
        order.verify(tracked).recordRequest("T001", "C001", "ghost", IP, now);
    }

    @Test
    void 없는_계정_메일_없는_계정_정상_계정_응답이_같고_메일은_정상_계정만() {
        PasswordResetService.RequestResult none = service.request("T001", "C001", "ghost", "10.0.0.2");
        PasswordResetService.RequestResult noMail = service.request("T001", "C001", "nomail", "10.0.0.3");
        PasswordResetService.RequestResult other = service.request("T001", "D001", "emp9", "10.0.0.4");
        PasswordResetService.RequestResult ok = service.request("T001", "C001", "emp1", "10.0.0.5");

        assertThat(List.of(none, noMail, other, ok)).extracting(PasswordResetService.RequestResult::outcome)
                .containsOnly(PasswordResetService.Outcome.SENT);
        assertThat(none.mail()).isEmpty();
        assertThat(noMail.mail()).isEmpty();
        // 다른 고객사(T002) 법인 계정은 T001 주소에서 요청해도 없는 계정과 같다.
        assertThat(other.mail()).isEmpty();
        verify(users).findForUpdate("C001", "emp1");
        PasswordResetMailer.Mail m = ok.mail().orElseThrow();
        assertThat(m.to()).isEqualTo("emp1@example.com");
        assertThat(m.link()).matches("https://demo-a\\.hr\\.example\\.com/reset-password\\?token=[A-Za-z0-9_-]{43}");
        assertThat(m.validMinutes()).isEqualTo(30);
        assertThat(m.toString()).doesNotContain("token").doesNotContain("example.com");
        // 서버엔 해시만 둔다.
        String token = m.link().substring(m.link().indexOf("token=") + 6);
        assertThat(store.tokens).containsOnlyKeys(PasswordResetService.sha256(token));
        assertThat(store.tokens.keySet().iterator().next()).hasSize(64).isNotEqualTo(token);
    }

    @Test
    void 같은_계정은_15분에_3회_같은_IP는_10회까지() {
        for (int i = 0; i < 3; i++) {
            service.request("T001", "C001", "ghost", "10.0.1." + i);
        }
        assertThat(statusOf(() -> service.request("T001", "C001", "ghost", "10.0.1.9")))
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        clock.now = clock.now.plus(Duration.ofMinutes(15)).plusSeconds(1);
        assertThat(service.request("T001", "C001", "ghost", "10.0.1.9").outcome())
                .isEqualTo(PasswordResetService.Outcome.SENT);

        for (int i = 0; i < 10; i++) {
            service.request("T001", "C001", "u" + i, "10.0.2.1");
        }
        assertThat(statusOf(() -> service.request("T001", "C001", "u99", "10.0.2.1")))
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void 계정_잠금_대기_중_폐기된_토큰으로는_변경하지_않는다() {
        String token = requestToken("T001", "C001", "emp1");
        when(users.findForUpdate("C001", "emp1")).thenAnswer(invocation -> {
            store.revoke("C001", "emp1");
            return Optional.of(emp1);
        });

        assertThat(codeOf(() -> service.confirm("T001", token, STRONG, IP))).isEqualTo("INVALID_TOKEN");
        verify(users, never()).save(any());
    }

    @Test
    void 바꾸면_해시_저장_변경_필요_N_잠금_해제_토큰_사용_처리하고_재사용은_안_된다() {
        emp1.recordFailure(LocalDateTime.of(2026, 12, 22, 8, 0), 1, Duration.ofMinutes(30));
        String token = requestToken("T001", "C001", "emp1");

        assertThat(service.rule("T001", token).minLength()).isEqualTo(8);
        PasswordResetService.Changed c = service.confirm("T001", token, STRONG, IP);

        assertThat(c).isEqualTo(new PasswordResetService.Changed("C001", "emp1"));
        assertThat(new BCryptPasswordEncoder().matches(STRONG, emp1.getPasswordHash())).isTrue();
        assertThat(emp1.isPasswordMustChange()).isFalse();
        assertThat(emp1.getFailedLoginCount()).isZero();
        assertThat(emp1.getLockedUntil()).isNull();
        verify(users).save(emp1);
        verify(logs).save(any(LoginAccessLog.class));
        assertThat(codeOf(() -> service.confirm("T001", token, "Another#2026", IP))).isEqualTo("INVALID_TOKEN");
    }

    @Test
    void 규칙에_안_맞으면_400이고_토큰은_그대로_쓸_수_있다() {
        String token = requestToken("T001", "C001", "emp1");
        assertThat(codeOf(() -> service.confirm("T001", token, "short", IP))).isEqualTo("POLICY_VIOLATION");
        assertThat(codeOf(() -> service.confirm("T001", token, "", IP))).isEqualTo("POLICY_VIOLATION");
        verify(users, never()).save(any());
        service.confirm("T001", token, STRONG, IP);
        verify(users).save(emp1);
    }

    @Test
    void 만료된_토큰과_이전_토큰은_무효() {
        String first = requestToken("T001", "C001", "emp1");
        String second = requestToken("T001", "C001", "emp1");
        assertThat(codeOf(() -> service.rule("T001", first))).isEqualTo("INVALID_TOKEN");
        assertThat(codeOf(() -> service.confirm("T001", first, STRONG, IP))).isEqualTo("INVALID_TOKEN");

        clock.now = clock.now.plus(Duration.ofMinutes(30));
        assertThat(codeOf(() -> service.confirm("T001", second, STRONG, IP))).isEqualTo("INVALID_TOKEN");
        assertThat(codeOf(() -> service.confirm("T001", "not-a-token", STRONG, IP))).isEqualTo("INVALID_TOKEN");
        assertThat(codeOf(() -> service.confirm("T001", null, STRONG, IP))).isEqualTo("INVALID_TOKEN");
        verify(users, never()).save(any());
    }

    @Test
    void 다른_고객사_주소나_다른_고객사로_옮겨진_법인의_토큰으로는_바꿀_수_없다() {
        String token = requestToken("T001", "C001", "emp1");
        assertThat(codeOf(() -> service.confirm("T002", token, STRONG, IP))).isEqualTo("INVALID_TOKEN");
        when(companies.tenantOf("C001")).thenReturn("T002");
        assertThat(codeOf(() -> service.confirm("T001", token, STRONG, IP))).isEqualTo("INVALID_TOKEN");
        assertThat(codeOf(() -> service.confirm(null, token, STRONG, IP))).isEqualTo("INVALID_TOKEN");
        verify(users, never()).save(any());
    }

    @Test
    void SSO_강제_고객사는_계정_존재와_무관하게_SSO_안내() {
        service.setPasswordLogin((t, e, l) -> false);
        PasswordResetService.RequestResult a = service.request("T001", "C001", "emp1", IP);
        PasswordResetService.RequestResult b = service.request("T001", "C001", "ghost", IP);
        assertThat(a).isEqualTo(b);
        assertThat(a.outcome()).isEqualTo(PasswordResetService.Outcome.SSO_REQUIRED);
        assertThat(a.mail()).isEmpty();
        assertThat(store.tokens).isEmpty();
    }

    @Test
    void SSO_강제_고객사의_새_계정에는_쓸_수_없는_설정_링크를_만들지_않고_비상용_계정은_만든다() {
        service.setPasswordLogin((t, e, l) -> "breakglass".equals(l));
        assertThat(service.passwordAllowed("T001", "C001", "newbie")).isFalse();
        assertThat(service.setupMail("T001", "C001", "newbie", 1L)).isEmpty();
        assertThat(store.tokens).isEmpty();
        assertThat(service.passwordAllowed(null, "C001", "newbie")).isTrue();

        assertThat(service.passwordAllowed("T001", "C001", "breakglass")).isTrue();
        assertThat(service.setupMail("T001", "C001", "breakglass", 1L)).isPresent();
        assertThat(store.tokens).hasSize(1);
    }

    @Test
    void SMTP_미설정이면_꺼짐_503() {
        PasswordResetMailer off = mailer("");
        PasswordResetService s = new PasswordResetService(users, store, off, companies, enterCompanies, tenants, policy,
                logs, clock);
        assertThat(s.enabled()).isFalse();
        assertThat(codeOf(() -> s.request("T001", "C001", "emp1", IP))).isEqualTo("MAIL_DISABLED");
        assertThat(statusOf(() -> s.request("T001", "C001", "emp1", IP))).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(store.requests).isEmpty();
    }

    @Test
    void 입력이_없으면_400() {
        assertThatThrownBy(() -> service.request("T001", " ", "emp1", IP))
                .isInstanceOf(PasswordResetService.ResetException.class);
        assertThat(statusOf(() -> service.request("T001", "C001", null, IP))).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void 토큰은_43자_base64url() {
        assertThat(PasswordResetService.newToken()).matches("[A-Za-z0-9_-]{43}");
        assertThat(PasswordResetService.newToken()).isNotEqualTo(PasswordResetService.newToken());
    }
}
