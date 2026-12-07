package com.glassehr.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.tenant.TenantModules;
import com.glassehr.webhook.SlackService.SaveRequest;
import com.glassehr.webhook.SlackStore.Config;
import com.glassehr.webhook.SlackStore.LeaveInfo;
import com.glassehr.webhook.SlackStore.Pending;
import com.glassehr.webhook.WebhookService.WebhookException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 슬랙 알림(#208): 설정 입력 검사·민감 휴가 표시 이름·연동 끄면 전송 안 함·가짜 슬랙 서버 전송·재시도.
 * 슬랙 서버는 받은 요청을 기록하고 정한 HTTP 상태를 돌려주는 가짜 {@link WebhookTransport} 로 대신한다.
 * DB 는 SlackStore 목. 고객사 격리는 TenantIsolationTest(Oracle).
 */
class SlackServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-05T00:00:00Z"), SEOUL);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 5, 9, 0);
    private static final String URL = "https://hooks.slack.com/services/T000/B000/fakefakefake";

    /** 가짜 슬랙 서버: 받은 주소·본문을 남기고 status 를 돌려준다. */
    static class FakeSlack extends WebhookTransport {
        final List<String> bodies = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        int status = 200;

        @Override
        public int post(WebhookUrlGuard.CheckedUrl checked, java.util.Map<String, String> headers, String body) {
            urls.add(checked.uri().toString());
            bodies.add(body);
            return status;
        }
    }

    /** 테스트 안에서 만든 고정 바이트 키(실제 키 아님). */
    private static String key(int fill) {
        byte[] b = new byte[32];
        java.util.Arrays.fill(b, (byte) fill);
        return java.util.Base64.getEncoder().encodeToString(b);
    }

    private final SlackStore store = mock(SlackStore.class);
    private final FakeSlack slack = new FakeSlack();
    private final RrnCrypto crypto = new RrnCrypto("1:" + key(1), "1", key(9));
    private final WebhookUrlGuard guard = new WebhookUrlGuard(host -> {
        if (host.equals("hooks.slack.com")) {
            return new InetAddress[] {InetAddress.getByName("203.0.113.10")};
        }
        return new InetAddress[] {InetAddress.getByName(host)};
    });
    private Set<String> modules = Set.of(TenantModules.HR, TenantModules.ATTENDANCE);
    private final SlackService service = new SlackService(store, crypto, guard, slack, t -> modules, 3,
            Duration.ofMinutes(1), CLOCK);
    private final AuthUser admin = new AuthUser("T001", "C001", "C001", "admin", null, Set.of("GROUP_ADMIN"),
            Set.of(), Set.of(), "127.0.0.1");

    private Config config(boolean enabled, String events, String label) {
        RrnCrypto.Sealed s = crypto.sealSecret(URL.getBytes(StandardCharsets.UTF_8), SlackService.urlContext("T001"));
        return new Config("T001", s.cipherText(), s.keyVersion(), events, label, enabled, "admin", NOW);
    }

    private void rejects(SaveRequest req, String message) {
        assertThatThrownBy(() -> service.save(admin, req)).isInstanceOf(WebhookException.class)
                .hasMessageContaining(message);
    }

    @Test
    void 설정_입력을_검사하고_주소는_암호화해_저장한다() {
        when(store.config("T001")).thenReturn(Optional.empty());
        List<String> ev = List.of("leave.requested");
        rejects(new SaveRequest(null, ev, null, true), "주소를 입력");
        rejects(new SaveRequest("https://example.com/hook", ev, null, true), "hooks.slack.com");
        rejects(new SaveRequest("http://hooks.slack.com/services/T/B/x", ev, null, true), "hooks.slack.com");
        rejects(new SaveRequest(URL, List.of(), null, true), "하나 이상");
        rejects(new SaveRequest(URL, List.of("employee.updated"), null, true), "보낼 수 없는");
        rejects(new SaveRequest(URL, ev, "가".repeat(31), true), "30자");
        verify(store, never()).save(any());

        service.save(admin, new SaveRequest(URL, List.of("leave.approved", "leave.requested"), " ", true));
        ArgumentCaptor<Config> saved = ArgumentCaptor.forClass(Config.class);
        verify(store).save(saved.capture());
        Config c = saved.getValue();
        assertThat(c.tenantId()).isEqualTo("T001");
        assertThat(c.sensitiveLeaveLabel()).isEqualTo("휴가");
        assertThat(c.events()).isEqualTo("leave.requested,leave.approved");
        assertThat(new String(c.urlEnc(), StandardCharsets.ISO_8859_1)).doesNotContain("hooks.slack.com");
        assertThat(new String(crypto.openSecret(c.urlEnc(), c.urlKeyVersion(), SlackService.urlContext("T001")),
                StandardCharsets.UTF_8)).isEqualTo(URL);
    }

    @Test
    void 휴가_알림은_종류_대신_민감_휴가_표시_이름으로만_만든다() {
        when(store.tenantOf("C001")).thenReturn(Optional.of("T001"));
        when(store.config("T001")).thenReturn(Optional.of(config(true, "leave.requested", "개인 일정")));
        when(store.leave("C001", 7L)).thenReturn(Optional.of(
                new LeaveInfo("홍<길>동", LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 8))));

        service.enqueue(WebhookEvent.of("C001", WebhookEventType.LEAVE_REQUESTED, 7L, 1L));
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(store).insert(eq("T001"), eq("C001"), eq("leave.requested"), text.capture(), eq(NOW));
        assertThat(text.getValue()).isEqualTo("[Glass HR] 홍&lt;길&gt;동님의 개인 일정 신청 (2026-12-07 ~ 2026-12-08)")
                .doesNotContain("육아").doesNotContain("가족돌봄").doesNotContain("단축");

        // 고르지 않은 알림 종류·웹훅 전용 이벤트는 넣지 않는다.
        service.enqueue(WebhookEvent.of("C001", WebhookEventType.LEAVE_APPROVED, 7L, 1L));
        service.enqueue(WebhookEvent.of("C001", WebhookEventType.EMPLOYEE_UPDATED, 1L, 1L));
        verify(store).insert(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void 연동을_끄면_전송_기록을_넣지_않고_기다리던_전송도_보내지_않는다() {
        when(store.tenantOf("C001")).thenReturn(Optional.of("T001"));
        when(store.config("T001")).thenReturn(Optional.of(config(false, "leave.requested", "휴가")));
        service.enqueue(WebhookEvent.of("C001", WebhookEventType.LEAVE_REQUESTED, 7L, 1L));
        verify(store, never()).leave(anyString(), any(Long.class));
        verify(store, never()).insert(anyString(), anyString(), anyString(), anyString(), any());

        // 끄는 저장은 기다리던 전송을 FAILED 로 끝낸다(주소를 비우면 저장된 주소 유지).
        service.save(admin, new SaveRequest(null, List.of("leave.requested"), "휴가", false));
        verify(store).failPending("T001", "연동 꺼짐");

        // 잡이 집은 전송도 설정이 꺼져 있으면 슬랙으로 보내지 않는다.
        Pending p = pend(1L, "leave.requested", "[Glass HR] x", 0, config(false, "leave.requested", "휴가"));
        service.dispatchDue();
        assertThat(slack.bodies).isEmpty();
        verify(store).finish(p, "FAILED", 0, NOW, null, "연동 꺼짐");
    }

    /** 잡이 집을 전송 한 건을 목에 넣는다. */
    private Pending pend(long id, String event, String text, int attempts, Config c) {
        SlackStore.Due d = new SlackStore.Due("C001", id);
        Pending p = new Pending(id, "C001", "T001", event, text, attempts, c);
        when(store.due(any(), anyInt())).thenReturn(List.of(d));
        when(store.claim(eq(d), any(), any())).thenReturn(true);
        when(store.pending(d)).thenReturn(Optional.of(p));
        return p;
    }

    @Test
    void 근태_모듈이_꺼진_고객사에는_보내지_않는다() {
        modules = Set.of(TenantModules.HR);
        when(store.tenantOf("C001")).thenReturn(Optional.of("T001"));
        when(store.config("T001")).thenReturn(Optional.of(config(true, "leave.requested", "휴가")));
        service.enqueue(WebhookEvent.of("C001", WebhookEventType.LEAVE_REQUESTED, 7L, 1L));
        verify(store, never()).insert(anyString(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void 가짜_슬랙_서버로_보내고_실패하면_재시도한다() {
        Pending p = pend(1L, "leave.approved", "[Glass HR] 예시사원님의 휴가 승인 (2026-12-07 ~ 2026-12-08)", 0,
                config(true, "leave.approved", "휴가"));

        assertThat(service.dispatchDue()).isEqualTo(1);
        assertThat(slack.urls).containsExactly(URL);
        assertThat(slack.bodies).containsExactly(
                "{\"text\":\"[Glass HR] 예시사원님의 휴가 승인 (2026-12-07 ~ 2026-12-08)\"}");
        verify(store).finish(p, "SUCCEEDED", 1, NOW, 200, null);

        // 슬랙이 500 이면 1분 뒤 다시(시도 1회).
        slack.status = 500;
        service.dispatchDue();
        verify(store).retry(p, 1, NOW.plusMinutes(1), NOW, 500, "HTTP 500");

        // 최대 횟수(3)에 이르면 FAILED.
        Pending last = pend(1L, "leave.approved", "x", 2, config(true, "leave.approved", "휴가"));
        service.dispatchDue();
        verify(store).finish(last, "FAILED", 3, NOW, 500, "HTTP 500");
    }

    @Test
    void 저장된_주소가_내부_주소로_바뀌면_보내지_않는다() {
        // 주소 검사를 우회해 저장된 값이라도 전송 때 다시 검사한다.
        RrnCrypto.Sealed s = crypto.sealSecret("https://127.0.0.1/services/x".getBytes(StandardCharsets.UTF_8),
                SlackService.urlContext("T001"));
        Pending p = pend(2L, "leave.requested", "x", 0,
                new Config("T001", s.cipherText(), s.keyVersion(), "leave.requested", "휴가", true, "admin", NOW));
        service.dispatchDue();
        assertThat(slack.bodies).isEmpty();
        verify(store).retry(eq(p), eq(1), any(), eq(NOW), isNull(), org.mockito.ArgumentMatchers.startsWith("주소 거부"));
    }

    @Test
    void 슬랙_본문은_JSON_text_하나다() {
        assertThat(SlackService.body("a\"b")).isEqualTo("{\"text\":\"a\\\"b\"}");
        assertThat(SlackService.escape("<!channel> & x")).isEqualTo("&lt;!channel&gt; &amp; x");
        verify(store, never()).insert(anyString(), anyString(), anyString(), anyString(), any());
    }
}
