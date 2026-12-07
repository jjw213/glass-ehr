package com.glassehr.webhook;

import com.glassehr.auth.AuthUser;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.webhook.WebhookUrlGuard.RejectedUrlException;
import java.net.URI;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사 웹훅 등록·전송(#204). 테이블: V069 tenant_webhook·tenant_webhook_delivery.
 * <ul>
 *   <li>고객사·법인은 세션(AuthUser)에서만 꺼낸다. 웹훅은 등록한 세션의 고객사·현재 법인에 묶이고, 그 법인 이벤트만 받는다.
 *       다른 고객사·법인 웹훅 ID 는 없는 것과 같다(404).</li>
 *   <li>주소는 https 만, 내부 주소 거부({@link WebhookUrlGuard}, 등록·전송 때 모두).</li>
 *   <li>본문: 이벤트 ID·종류·시각·법인과 자원 ID·사원 ID·바뀐 항목 이름만. 개인정보 값은 넣지 않는다(Open API 로 조회).</li>
 *   <li>서명: {@link WebhookSignature}. 비밀값은 등록 응답에서 한 번만 보여 준다.</li>
 *   <li>재시도: 실패하면 backoffBase × 2^(시도-1)(최대 maxBackoff) 뒤 다시, maxAttempts 번 실패하면 FAILED.
 *       FAILED·SUCCEEDED 는 관리자가 수동 재전송할 수 있다(시도 횟수 0부터).</li>
 * </ul>
 * 재시도 횟수·간격은 운영 정책 값이다(법정 수치 아님).
 */
@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 법인당 활성 웹훅 수 상한(운영 정책). */
    static final int MAX_ACTIVE_PER_ENTER = 10;
    /** 전송 중 다른 잡이 같은 건을 잡지 않게 미뤄 두는 시간. */
    static final Duration CLAIM_LEASE = Duration.ofMinutes(5);
    static final int BATCH = 50;
    static final int MAX_ERROR = 200;

    private final JdbcTemplate jdbc;
    private final WebhookUrlGuard guard;
    private final WebhookTransport transport;
    private final TenantModuleResolver modules;
    private final int maxAttempts;
    private final Duration backoffBase;
    private final Duration maxBackoff;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public WebhookService(JdbcTemplate jdbc, WebhookUrlGuard guard, WebhookTransport transport,
            TenantModuleResolver modules, @Value("${glassehr.webhook.max-attempts:6}") int maxAttempts,
            @Value("${glassehr.webhook.backoff-base-seconds:60}") long backoffBaseSeconds) {
        this(jdbc, guard, transport, modules, maxAttempts, Duration.ofSeconds(backoffBaseSeconds), Duration.ofHours(6),
                Clock.system(SEOUL));
    }

    WebhookService(JdbcTemplate jdbc, WebhookUrlGuard guard, WebhookTransport transport, TenantModuleResolver modules,
            int maxAttempts, Duration backoffBase, Duration maxBackoff, Clock clock) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("glassehr.webhook.max-attempts 는 1 이상이어야 해요");
        }
        this.jdbc = jdbc;
        this.guard = guard;
        this.transport = transport;
        this.modules = modules;
        this.maxAttempts = maxAttempts;
        this.backoffBase = backoffBase;
        this.maxBackoff = maxBackoff;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 응답 형식

    public record RegisterRequest(String url, List<String> events) {
    }

    public record WebhookView(long webhookId, String enterCd, String url, List<String> events, String createdBy,
            LocalDateTime createdAt, LocalDateTime disabledAt, String status) {
    }

    /** 등록 응답. secret 원문은 이 응답에서만 나온다. */
    public record RegisteredWebhook(WebhookView webhook, String secret) {
    }

    public record EventTypeView(String event, String label, String module) {
    }

    public record WebhooksResponse(List<WebhookView> webhooks, List<EventTypeView> events, int maxAttempts) {
    }

    public record DeliveryView(long deliveryId, String eventId, String event, String payload, String status,
            int attempts, LocalDateTime nextAttemptAt, LocalDateTime lastAttemptAt, Integer lastHttpStatus,
            String lastError, LocalDateTime createdAt, LocalDateTime deliveredAt) {
    }

    public static class WebhookException extends RuntimeException {
        private final HttpStatus status;

        WebhookException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    // ---------------------------------------------------------------- 관리(그룹 관리자)

    private static final String HOOK_COLUMNS = "webhook_id, enter_cd, target_url, events, created_by, created_at,"
            + " disabled_at";

    @Transactional(readOnly = true)
    public WebhooksResponse list(AuthUser user) {
        List<WebhookView> hooks = jdbc.query("SELECT " + HOOK_COLUMNS + " FROM tenant_webhook WHERE tenant_id = ?"
                + " AND enter_cd = ? ORDER BY created_at DESC, webhook_id DESC", WebhookService::hookView,
                user.tenantId(), user.enterCd());
        List<EventTypeView> events = Arrays.stream(WebhookEventType.values())
                .map(t -> new EventTypeView(t.code(), t.label(), t.module())).toList();
        return new WebhooksResponse(hooks, events, maxAttempts);
    }

    @Transactional
    public RegisteredWebhook register(AuthUser user, RegisterRequest req) {
        if (req == null) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, "요청 본문이 없어요");
        }
        URI uri;
        try {
            uri = guard.check(req.url());
        } catch (RejectedUrlException e) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        Set<WebhookEventType> events = parseEvents(req.events());
        Integer active = jdbc.queryForObject("SELECT COUNT(*) FROM tenant_webhook WHERE tenant_id = ? AND enter_cd = ?"
                + " AND disabled_at IS NULL", Integer.class, user.tenantId(), user.enterCd());
        if (active != null && active >= MAX_ACTIVE_PER_ENTER) {
            throw new WebhookException(HttpStatus.CONFLICT,
                    "법인당 웹훅은 " + MAX_ACTIVE_PER_ENTER + "개까지 등록할 수 있어요. 쓰지 않는 웹훅을 해지해 주세요");
        }
        byte[] b = new byte[32];
        random.nextBytes(b);
        String secret = "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        LocalDateTime now = now();
        jdbc.update("INSERT INTO tenant_webhook (tenant_id, enter_cd, target_url, events, signing_secret, created_by,"
                + " created_at) VALUES (?, ?, ?, ?, ?, ?, ?)", user.tenantId(), user.enterCd(), uri.toString(),
                join(events), secret, user.loginId(), Timestamp.valueOf(now));
        Long id = jdbc.queryForObject("SELECT webhook_id FROM tenant_webhook WHERE tenant_id = ? AND enter_cd = ?"
                + " AND signing_secret = ?", Long.class, user.tenantId(), user.enterCd(), secret);
        return new RegisteredWebhook(load(user, id), secret);
    }

    /** 해지. 기다리던 전송은 FAILED 로 끝낸다. 이미 해지면 409. */
    @Transactional
    public WebhookView disable(AuthUser user, long webhookId) {
        WebhookView w = load(user, webhookId);
        if (w.disabledAt() != null) {
            throw new WebhookException(HttpStatus.CONFLICT, "이미 해지한 웹훅이에요");
        }
        jdbc.update("UPDATE tenant_webhook SET disabled_at = ?, disabled_by = ? WHERE enter_cd = ? AND webhook_id = ?"
                + " AND disabled_at IS NULL", Timestamp.valueOf(now()), user.loginId(), user.enterCd(), webhookId);
        jdbc.update("UPDATE tenant_webhook_delivery SET delivery_status = 'FAILED', next_attempt_at = NULL,"
                + " last_error = ? WHERE enter_cd = ? AND webhook_id = ? AND delivery_status = 'PENDING'",
                "웹훅 해지", user.enterCd(), webhookId);
        return load(user, webhookId);
    }

    private static final String DELIVERY_COLUMNS = "delivery_id, event_id, event_type, payload, delivery_status,"
            + " attempt_count, next_attempt_at, last_attempt_at, last_http_status, last_error, created_at, delivered_at";

    /** 최근 전송 기록 100건. */
    @Transactional(readOnly = true)
    public List<DeliveryView> deliveries(AuthUser user, long webhookId) {
        load(user, webhookId);
        return jdbc.query("SELECT " + DELIVERY_COLUMNS + " FROM tenant_webhook_delivery WHERE enter_cd = ?"
                + " AND webhook_id = ? ORDER BY delivery_id DESC FETCH FIRST 100 ROWS ONLY", WebhookService::deliveryView,
                user.enterCd(), webhookId);
    }

    /** 수동 재전송: 끝난(SUCCEEDED·FAILED) 전송을 시도 0회부터 바로 다시 보낸다. 기다리는 중이면 409. */
    @Transactional
    public DeliveryView resend(AuthUser user, long webhookId, long deliveryId) {
        WebhookView w = load(user, webhookId);
        if (w.disabledAt() != null) {
            throw new WebhookException(HttpStatus.CONFLICT, "해지한 웹훅으로는 다시 보낼 수 없어요");
        }
        DeliveryView d = delivery(user.enterCd(), webhookId, deliveryId)
                .orElseThrow(() -> new WebhookException(HttpStatus.NOT_FOUND, "전송 기록을 찾을 수 없어요"));
        if ("PENDING".equals(d.status())) {
            throw new WebhookException(HttpStatus.CONFLICT, "아직 보내는 중인 전송이에요");
        }
        WebhookEventType eventType = WebhookEventType.of(d.event()).orElseThrow();
        if (!modules.enabledModules(user.tenantId()).contains(eventType.module())) {
            throw new WebhookException(HttpStatus.CONFLICT, "현재 구독하지 않는 모듈의 이벤트는 다시 보낼 수 없어요");
        }
        jdbc.update("UPDATE tenant_webhook_delivery SET delivery_status = 'PENDING', attempt_count = 0,"
                + " next_attempt_at = ?, last_error = NULL WHERE enter_cd = ? AND delivery_id = ?",
                Timestamp.valueOf(now()), user.enterCd(), deliveryId);
        return delivery(user.enterCd(), webhookId, deliveryId).orElseThrow();
    }

    private WebhookView load(AuthUser user, long webhookId) {
        return jdbc.query("SELECT " + HOOK_COLUMNS + " FROM tenant_webhook WHERE tenant_id = ? AND enter_cd = ?"
                + " AND webhook_id = ?", WebhookService::hookView, user.tenantId(), user.enterCd(), webhookId)
                .stream().findFirst()
                .orElseThrow(() -> new WebhookException(HttpStatus.NOT_FOUND, "웹훅을 찾을 수 없어요"));
    }

    private Optional<DeliveryView> delivery(String enterCd, long webhookId, long deliveryId) {
        return jdbc.query("SELECT " + DELIVERY_COLUMNS + " FROM tenant_webhook_delivery WHERE enter_cd = ?"
                + " AND webhook_id = ? AND delivery_id = ?", WebhookService::deliveryView, enterCd, webhookId, deliveryId)
                .stream().findFirst();
    }

    // ---------------------------------------------------------------- 이벤트 → 전송 기록

    /**
     * 업무 서비스의 이벤트를 받아 그 법인의 활성 웹훅 중 이 이벤트를 고른 것마다 전송 기록(PENDING)을 넣는다.
     * 발행한 트랜잭션 안에서 돈다(업무 변경이 롤백되면 함께 없어진다). 이벤트 모듈이 꺼진 고객사는 넣지 않는다.
     */
    @EventListener
    public void enqueue(WebhookEvent event) {
        record Hook(long id, String tenantId, String events) {
        }
        List<Hook> hooks = jdbc.query("SELECT webhook_id, tenant_id, events FROM tenant_webhook WHERE enter_cd = ?"
                + " AND disabled_at IS NULL", (rs, i) -> new Hook(rs.getLong(1), rs.getString(2), rs.getString(3)),
                event.enterCd());
        if (hooks.isEmpty()) {
            return;
        }
        LocalDateTime now = now();
        String eventId = UUID.randomUUID().toString();
        String payload = payload(eventId, event, now);
        Map<String, Set<String>> enabled = new HashMap<>();
        for (Hook h : hooks) {
            if (!parseStored(h.events()).contains(event.type())
                    || !enabled.computeIfAbsent(h.tenantId(), modules::enabledModules).contains(event.type().module())) {
                continue;
            }
            jdbc.update("INSERT INTO tenant_webhook_delivery (webhook_id, enter_cd, event_id, event_type, payload,"
                    + " delivery_status, attempt_count, next_attempt_at, created_at) VALUES (?, ?, ?, ?, ?, 'PENDING', 0,"
                    + " ?, ?)", h.id(), event.enterCd(), eventId, event.type().code(), payload, Timestamp.valueOf(now),
                    Timestamp.valueOf(now));
        }
    }

    /** 본문 JSON. 값은 모두 서버가 만든 ID·코드·항목 이름이라 따로 이스케이프할 문자가 없다(항목 이름은 자바 식별자). */
    static String payload(String eventId, WebhookEvent e, LocalDateTime now) {
        String fields = e.changedFields().stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(","));
        return "{\"id\":\"" + eventId + "\",\"type\":\"" + e.type().code() + "\",\"occurredAt\":\""
                + now.atZone(SEOUL).toOffsetDateTime() + "\",\"enterCd\":\"" + e.enterCd() + "\",\"data\":{\"id\":"
                + e.resourceId() + ",\"empId\":" + e.empId() + ",\"changedFields\":[" + fields + "]}}";
    }

    // ---------------------------------------------------------------- 전송(WebhookDispatchJob)

    /** 보낼 때가 된 전송을 최대 BATCH 건 보낸다. 보낸 건수. 트랜잭션 없이 문장마다 커밋한다(HTTP 를 DB 잠금 안에서 기다리지 않게). */
    public int dispatchDue() {
        LocalDateTime now = now();
        record Due(String enterCd, long id) {
        }
        List<Due> due = jdbc.query("SELECT enter_cd, delivery_id FROM tenant_webhook_delivery"
                + " WHERE delivery_status = 'PENDING' AND next_attempt_at <= ? ORDER BY next_attempt_at, delivery_id"
                + " FETCH FIRST " + BATCH + " ROWS ONLY", (rs, i) -> new Due(rs.getString(1), rs.getLong(2)),
                Timestamp.valueOf(now));
        int sent = 0;
        for (Due d : due) {
            LocalDateTime claimNow = now();
            // 다른 서버의 잡과 겹치지 않게 next_attempt_at 을 미뤄 잡는다(조건부 UPDATE 가 1행일 때만 내 것).
            int claimed = jdbc.update("UPDATE tenant_webhook_delivery SET next_attempt_at = ? WHERE enter_cd = ?"
                    + " AND delivery_id = ? AND delivery_status = 'PENDING' AND next_attempt_at <= ?",
                    Timestamp.valueOf(claimNow.plus(CLAIM_LEASE)), d.enterCd(), d.id(), Timestamp.valueOf(claimNow));
            if (claimed == 1) {
                send(d.enterCd(), d.id());
                sent++;
            }
        }
        return sent;
    }

    private void send(String enterCd, long deliveryId) {
        record Row(String tenantId, String url, String secret, boolean disabled, String eventId, String type, String payload,
                int attempts) {
        }
        Row r = jdbc.query("SELECT w.tenant_id, w.target_url, w.signing_secret, w.disabled_at, d.event_id, d.event_type, d.payload,"
                + " d.attempt_count FROM tenant_webhook_delivery d JOIN tenant_webhook w ON w.enter_cd = d.enter_cd"
                + " AND w.webhook_id = d.webhook_id WHERE d.enter_cd = ? AND d.delivery_id = ?",
                (rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4) != null,
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8)), enterCd, deliveryId).stream().findFirst()
                .orElse(null);
        if (r == null) {
            return;
        }
        if (r.disabled()) {
            finish(enterCd, deliveryId, "FAILED", r.attempts(), null, "웹훅 해지");
            return;
        }
        WebhookEventType eventType = WebhookEventType.of(r.type()).orElse(null);
        if (eventType == null || !modules.enabledModules(r.tenantId()).contains(eventType.module())) {
            finish(enterCd, deliveryId, "FAILED", r.attempts(), null, "모듈 구독 비활성");
            return;
        }
        Integer httpStatus = null;
        String error;
        try {
            WebhookUrlGuard.CheckedUrl uri = guard.checkForConnection(r.url());
            long epoch = clock.instant().getEpochSecond();
            Map<String, String> headers = Map.of(
                    "X-GlassHR-Event", r.type(),
                    "X-GlassHR-Delivery", r.eventId(),
                    WebhookSignature.HEADER, WebhookSignature.header(r.secret(), epoch, r.payload()));
            httpStatus = transport.post(uri, headers, r.payload());
            if (httpStatus >= 200 && httpStatus < 300) {
                finish(enterCd, deliveryId, "SUCCEEDED", r.attempts() + 1, httpStatus, null);
                return;
            }
            error = "HTTP " + httpStatus;
        } catch (RejectedUrlException e) {
            error = "주소 거부: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "전송 중단";
        } catch (Exception e) {
            // 원인 문장만(주소·비밀값은 남기지 않는다).
            error = "전송 실패: " + e.getClass().getSimpleName();
            log.debug("webhook delivery {} failed", deliveryId, e);
        }
        int attempts = r.attempts() + 1;
        if (attempts >= maxAttempts) {
            finish(enterCd, deliveryId, "FAILED", attempts, httpStatus, error);
        } else {
            jdbc.update("UPDATE tenant_webhook_delivery SET attempt_count = ?, next_attempt_at = ?, last_attempt_at = ?,"
                    + " last_http_status = ?, last_error = ? WHERE enter_cd = ? AND delivery_id = ?", attempts,
                    Timestamp.valueOf(now().plus(backoff(attempts))), Timestamp.valueOf(now()), httpStatus,
                    truncate(error), enterCd, deliveryId);
        }
    }

    private void finish(String enterCd, long deliveryId, String status, int attempts, Integer httpStatus, String error) {
        LocalDateTime now = now();
        jdbc.update("UPDATE tenant_webhook_delivery SET delivery_status = ?, attempt_count = ?, next_attempt_at = NULL,"
                + " last_attempt_at = ?, last_http_status = ?, last_error = ?, delivered_at = ? WHERE enter_cd = ?"
                + " AND delivery_id = ?", status, attempts, Timestamp.valueOf(now), httpStatus, truncate(error),
                "SUCCEEDED".equals(status) ? Timestamp.valueOf(now) : null, enterCd, deliveryId);
    }

    /** n 번째 실패 뒤 기다리는 시간: base × 2^(n-1), 최대 maxBackoff. */
    Duration backoff(int failedAttempts) {
        int shift = Math.min(Math.max(failedAttempts - 1, 0), 30);
        Duration d = backoffBase.multipliedBy(1L << shift);
        return d.compareTo(maxBackoff) > 0 ? maxBackoff : d;
    }

    // ---------------------------------------------------------------- 도우미

    private static Set<WebhookEventType> parseEvents(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, "받을 이벤트를 하나 이상 골라 주세요");
        }
        Set<WebhookEventType> out = new LinkedHashSet<>();
        for (String c : codes) {
            out.add(WebhookEventType.of(c == null ? "" : c.strip())
                    .orElseThrow(() -> new WebhookException(HttpStatus.BAD_REQUEST, "모르는 이벤트예요: " + c)));
        }
        return out;
    }

    private static Set<WebhookEventType> parseStored(String stored) {
        Set<WebhookEventType> out = new LinkedHashSet<>();
        for (String s : stored.split(",")) {
            WebhookEventType.of(s.strip()).ifPresent(out::add);
        }
        return out;
    }

    private static String join(Set<WebhookEventType> events) {
        return events.stream().sorted().map(WebhookEventType::code).collect(Collectors.joining(","));
    }

    private static WebhookView hookView(ResultSet rs, int i) throws SQLException {
        Timestamp disabled = rs.getTimestamp(7);
        List<String> events = new ArrayList<>(parseStored(rs.getString(4)).stream().map(WebhookEventType::code).toList());
        return new WebhookView(rs.getLong(1), rs.getString(2), rs.getString(3), events, rs.getString(5),
                rs.getTimestamp(6).toLocalDateTime(), disabled == null ? null : disabled.toLocalDateTime(),
                disabled == null ? "ACTIVE" : "DISABLED");
    }

    private static DeliveryView deliveryView(ResultSet rs, int i) throws SQLException {
        return new DeliveryView(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getInt(6), time(rs.getTimestamp(7)), time(rs.getTimestamp(8)), (Integer) rs.getObject(9, Integer.class),
                rs.getString(10), time(rs.getTimestamp(11)), time(rs.getTimestamp(12)));
    }

    private static LocalDateTime time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(SEOUL));
    }
}
