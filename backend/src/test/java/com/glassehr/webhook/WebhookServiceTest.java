package com.glassehr.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.webhook.WebhookService.RegisterRequest;
import com.glassehr.webhook.WebhookService.WebhookException;
import java.io.IOException;
import java.net.InetAddress;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 웹훅 등록 입력 검사·본문·재시도(#204). DB 는 전송 기록 한 건을 흉내 내는 가짜 JdbcTemplate 로 대신한다.
 * 등록·격리·전송 기록 조회는 TenantIsolationTest(Oracle).
 */
class WebhookServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 2026-12-03 09:00 서울 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-03T00:00:00Z"), SEOUL);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 3, 9, 0);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final WebhookTransport transport = mock(WebhookTransport.class);
    private final WebhookUrlGuard guard = new WebhookUrlGuard(host -> {
        if (host.equals("hooks.example.com")) {
            return new InetAddress[] {InetAddress.getByName("203.0.113.10")};
        }
        return new InetAddress[] {InetAddress.getByName(host)};
    });
    private final WebhookService service = new WebhookService(jdbc, guard, transport, t -> Set.of("hr", "attendance"), 3,
            Duration.ofMinutes(1), Duration.ofMinutes(3), CLOCK);
    private final AuthUser admin = new AuthUser("T001", "C001", "C001", "admin", null, Set.of("GROUP_ADMIN"),
            Set.of(), Set.of(), "127.0.0.1");

    private void rejects(RegisterRequest req, String message) {
        assertThatThrownBy(() -> service.register(admin, req)).isInstanceOf(WebhookException.class)
                .hasMessageContaining(message)
                .satisfies(e -> assertThat(((WebhookException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 등록_입력을_검사하고_사설_IP는_거부한다() {
        List<String> ev = List.of("employee.updated");
        rejects(new RegisterRequest("http://hooks.example.com/", ev), "https");
        rejects(new RegisterRequest("https://10.0.0.1/hook", ev), "내부");
        rejects(new RegisterRequest("https://192.168.1.1/hook", ev), "내부");
        rejects(new RegisterRequest("https://169.254.169.254/latest", ev), "내부");
        rejects(new RegisterRequest("https://localhost/hook", ev), "내부");
        rejects(new RegisterRequest("https://hooks.example.com/", List.of()), "이벤트");
        rejects(new RegisterRequest("https://hooks.example.com/", List.of("employee.deleted")), "모르는 이벤트");
        verifyNoInteractions(jdbc);
    }

    @Test
    void 본문에는_ID와_바뀐_항목_이름만_넣는다() {
        WebhookEvent e = new WebhookEvent("C001", WebhookEventType.EMPLOYEE_UPDATED, 7, 7, List.of("name", "address"));
        assertThat(WebhookService.payload("e-1", e, NOW)).isEqualTo("{\"id\":\"e-1\",\"type\":\"employee.updated\","
                + "\"occurredAt\":\"2026-12-03T09:00+09:00\",\"enterCd\":\"C001\",\"data\":{\"id\":7,\"empId\":7,"
                + "\"changedFields\":[\"name\",\"address\"]}}");
    }

    record Before(String name, String address) {
    }

    @Test
    void 바뀐_항목은_이름만_돌려준다() {
        assertThat(WebhookEvent.changedComponents(new Before("가", "주소1"), new Before("가", "주소2")))
                .containsExactly("address");
        assertThat(WebhookEvent.changedComponents(new Before("가", null), new Before("가", null))).isEmpty();
    }

    @Test
    void 백오프는_지수로_늘고_상한에서_멈춘다() {
        WebhookService s = new WebhookService(jdbc, guard, transport, t -> Set.of(), 6, Duration.ofSeconds(60),
                Duration.ofHours(6), CLOCK);
        assertThat(s.backoff(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(s.backoff(2)).isEqualTo(Duration.ofMinutes(2));
        assertThat(s.backoff(3)).isEqualTo(Duration.ofMinutes(4));
        assertThat(s.backoff(5)).isEqualTo(Duration.ofMinutes(16));
        assertThat(s.backoff(100)).isEqualTo(Duration.ofHours(6));
    }

    // ---------------------------------------------------------------- 재시도

    /** 전송 기록 한 건(PENDING)을 흉내 낸다. */
    private final class FakeDelivery {
        String status = "PENDING";
        int attempts;
        String url = "https://hooks.example.com/glass";
        final List<Timestamp> nextAttempts = new ArrayList<>();
        final List<String> errors = new ArrayList<>();

        FakeDelivery() throws Exception {
            when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
                String sql = inv.getArgument(0);
                RowMapper<?> m = inv.getArgument(1);
                ResultSet rs = mock(ResultSet.class);
                if (sql.startsWith("SELECT enter_cd, delivery_id")) {
                    if (!status.equals("PENDING")) {
                        return List.of();
                    }
                    when(rs.getString(1)).thenReturn("C001");
                    when(rs.getLong(2)).thenReturn(1L);
                } else {
                    when(rs.getString(1)).thenReturn("T001");
                    when(rs.getString(2)).thenReturn(url);
                    when(rs.getString(3)).thenReturn("whsec_test");
                    when(rs.getString(5)).thenReturn("e-1");
                    when(rs.getString(6)).thenReturn("employee.created");
                    when(rs.getString(7)).thenReturn("{\"id\":\"e-1\"}");
                    when(rs.getInt(8)).thenReturn(attempts);
                }
                return List.of(m.mapRow(rs, 0));
            });
            when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
                String sql = inv.getArgument(0);
                Object[] a = args(inv.getArguments());
                if (sql.contains("SET next_attempt_at = ? WHERE")) {
                    return 1; // 잡기
                }
                if (sql.contains("SET attempt_count = ?, next_attempt_at = ?")) {
                    attempts = (Integer) a[0];
                    nextAttempts.add((Timestamp) a[1]);
                    errors.add((String) a[4]);
                    return 1;
                }
                if (sql.contains("SET delivery_status = ?")) {
                    status = (String) a[0];
                    attempts = (Integer) a[1];
                    errors.add((String) a[4]);
                    return 1;
                }
                throw new AssertionError("예상하지 않은 SQL: " + sql);
            });
        }

        /** update(sql, Object...) 호출 인자에서 sql 뒤 값들. Mockito 가 varargs 를 펼쳤든 아니든. */
        private Object[] args(Object[] raw) {
            if (raw.length == 2 && raw[1] instanceof Object[] arr) {
                return arr;
            }
            return Arrays.copyOfRange(raw, 1, raw.length);
        }
    }

    @Test
    void 실패하면_지수_백오프로_다시_잡고_최대_횟수가_차면_FAILED() throws Exception {
        FakeDelivery d = new FakeDelivery();
        when(transport.post(any(WebhookUrlGuard.CheckedUrl.class), anyMap(), anyString())).thenReturn(500).thenThrow(new IOException("x"))
                .thenReturn(503);

        assertThat(service.dispatchDue()).isEqualTo(1);
        assertThat(d.status).isEqualTo("PENDING");
        assertThat(d.attempts).isEqualTo(1);
        assertThat(d.nextAttempts.get(0)).isEqualTo(Timestamp.valueOf(NOW.plusMinutes(1)));

        service.dispatchDue();
        assertThat(d.status).isEqualTo("PENDING");
        assertThat(d.attempts).isEqualTo(2);
        assertThat(d.nextAttempts.get(1)).isEqualTo(Timestamp.valueOf(NOW.plusMinutes(2)));

        service.dispatchDue();
        assertThat(d.status).isEqualTo("FAILED");
        assertThat(d.attempts).isEqualTo(3);
        assertThat(d.errors).containsExactly("HTTP 500", "전송 실패: IOException", "HTTP 503");
        // 끝난 건은 다시 보내지 않는다.
        assertThat(service.dispatchDue()).isZero();
        verify(transport, times(3)).post(any(WebhookUrlGuard.CheckedUrl.class), anyMap(), anyString());
    }

    @Test
    void 성공하면_SUCCEEDED_서명_헤더를_붙인다() throws Exception {
        FakeDelivery d = new FakeDelivery();
        d.attempts = 1;
        ArgumentCaptor<WebhookUrlGuard.CheckedUrl> target = ArgumentCaptor.forClass(WebhookUrlGuard.CheckedUrl.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        when(transport.post(target.capture(), headers.capture(), anyString())).thenReturn(204);

        service.dispatchDue();
        assertThat(d.status).isEqualTo("SUCCEEDED");
        assertThat(d.attempts).isEqualTo(2);
        assertThat(target.getValue().uri().getHost()).isEqualTo("hooks.example.com");
        assertThat(target.getValue().address().getHostAddress()).isEqualTo("203.0.113.10");
        long epoch = CLOCK.instant().getEpochSecond();
        assertThat(headers.getValue()).containsEntry("X-GlassHR-Event", "employee.created")
                .containsEntry("X-GlassHR-Delivery", "e-1");
        assertThat(WebhookSignature.verify("whsec_test", headers.getValue().get(WebhookSignature.HEADER),
                "{\"id\":\"e-1\"}", epoch, 300)).isTrue();
    }

    @Test
    void 전송_직전_주소가_내부로_바뀌었으면_보내지_않고_실패로_센다() throws Exception {
        FakeDelivery d = new FakeDelivery();
        d.url = "https://10.0.0.1/hook";
        service.dispatchDue();
        assertThat(d.status).isEqualTo("PENDING");
        assertThat(d.errors.get(0)).startsWith("주소 거부");
        verify(transport, never()).post(any(WebhookUrlGuard.CheckedUrl.class), anyMap(), eq("{\"id\":\"e-1\"}"));
    }

    @Test
    void 전송_직전_모듈_구독이_꺼졌으면_HTTP를_보내지_않는다() throws Exception {
        FakeDelivery d = new FakeDelivery();
        WebhookService disabled = new WebhookService(jdbc, guard, transport, t -> Set.of(), 3,
                Duration.ofMinutes(1), Duration.ofMinutes(3), CLOCK);

        assertThat(disabled.dispatchDue()).isEqualTo(1);
        assertThat(d.status).isEqualTo("FAILED");
        assertThat(d.errors).containsExactly("모듈 구독 비활성");
        verifyNoInteractions(transport);
    }
}
