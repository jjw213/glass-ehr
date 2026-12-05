package com.glassehr.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.webhook.SlackStore.Config;
import com.glassehr.webhook.SlackStore.DeliveryRow;
import com.glassehr.webhook.SlackStore.Pending;
import com.glassehr.webhook.WebhookService.EventTypeView;
import com.glassehr.webhook.WebhookService.WebhookException;
import com.glassehr.webhook.WebhookUrlGuard.RejectedUrlException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사 슬랙 알림(#208). 신청·승인 알림을 고객사가 등록한 슬랙 Incoming Webhook 으로 보낸다.
 * <ul>
 *   <li>설정은 고객사당 하나(세션 고객사만, 요청으로 고객사를 받지 않는다). 주소는 그 자체가 비밀값이라 서버 마스터 키로
 *       암호화해 두고 응답으로 내주지 않는다. https://hooks.slack.com/services/ 주소만 받고, 등록·전송 때
 *       {@link WebhookUrlGuard} 로 내부 주소를 거부한다(리디렉트 안 따름).</li>
 *   <li>알림 종류: 지금 알림을 낼 수 있는 휴가 신청·승인·반려·취소({@link WebhookEventType} leave.*).
 *       모듈(근태)이 꺼진 고객사에는 보내지 않는다(docs/saas-design.md 2.4).</li>
 *   <li>민감 휴가: 지금 휴가 이벤트는 모두 가족 관련 휴가(육아휴직·육아기 근로시간 단축·가족돌봄휴직)라 종류 이름을 보내지
 *       않고 고객사 설정의 '민감 휴가 표시 이름'(기본 '휴가')으로만 보낸다(저장소 주인 결정 2026-12-04). 사유·자녀·가족
 *       관계도 보내지 않는다.</li>
 *   <li>연동을 끄면 새 전송 기록을 넣지 않고, 기다리던 전송도 보내지 않고 끝낸다.</li>
 *   <li>전송은 {@link WebhookDispatchJob} 이 웹훅과 함께 매분 한다. 재시도 횟수·간격은 운영 정책 값이다(법정 수치 아님).</li>
 * </ul>
 */
@Service
public class SlackService {

    private static final Logger log = LoggerFactory.getLogger(SlackService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    static final String DEFAULT_SENSITIVE_LABEL = "휴가";
    static final int MAX_LABEL = 30;
    static final int MAX_URL = 500;
    static final int RECENT = 50;
    static final Pattern SLACK_URL = Pattern.compile("^https://hooks\\.slack\\.com/services/[A-Za-z0-9_/-]+$");
    /** 슬랙으로 보낼 수 있는 알림 종류(신청·승인 등 휴가 이벤트). */
    static final List<WebhookEventType> EVENTS = Arrays.stream(WebhookEventType.values())
            .filter(t -> t.code().startsWith("leave.")).toList();

    private final SlackStore store;
    private final RrnCrypto crypto;
    private final WebhookUrlGuard guard;
    private final WebhookTransport transport;
    private final TenantModuleResolver modules;
    private final int maxAttempts;
    private final Duration backoffBase;
    private final Clock clock;

    @Autowired
    public SlackService(SlackStore store, RrnCrypto crypto, WebhookUrlGuard guard, WebhookTransport transport,
            TenantModuleResolver modules, @Value("${glassehr.slack.max-attempts:3}") int maxAttempts) {
        this(store, crypto, guard, transport, modules, maxAttempts, Duration.ofMinutes(1),
                Clock.system(WebhookService.SEOUL));
    }

    SlackService(SlackStore store, RrnCrypto crypto, WebhookUrlGuard guard, WebhookTransport transport,
            TenantModuleResolver modules, int maxAttempts, Duration backoffBase, Clock clock) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("glassehr.slack.max-attempts 는 1 이상이어야 해요");
        }
        this.store = store;
        this.crypto = crypto;
        this.guard = guard;
        this.transport = transport;
        this.modules = modules;
        this.maxAttempts = maxAttempts;
        this.backoffBase = backoffBase;
        this.clock = clock;
    }

    static String urlContext(String tenantId) {
        return "slack-webhook-url:" + tenantId;
    }

    // ---------------------------------------------------------------- 응답 형식

    /** 관리 화면 조회. 주소는 있는지만. */
    public record ConfigView(boolean hasWebhookUrl, List<String> events, String sensitiveLeaveLabel, boolean enabled,
            String updatedBy, LocalDateTime updatedAt) {
    }

    /** config 가 null 이면 아직 설정하지 않은 고객사. deliveries 는 현재 법인의 최근 전송 기록. */
    public record AdminView(ConfigView config, List<EventTypeView> events, String defaultSensitiveLeaveLabel,
            List<DeliveryRow> deliveries) {
    }

    /** 저장 요청. webhookUrl 이 비어 있으면 저장된 주소를 그대로 쓴다(처음 저장할 때는 필수). */
    public record SaveRequest(String webhookUrl, List<String> events, String sensitiveLeaveLabel, boolean enabled) {
    }

    // ---------------------------------------------------------------- 관리(그룹 관리자)

    @Transactional(readOnly = true)
    public AdminView view(AuthUser user) {
        ConfigView config = store.config(user.tenantId()).map(c -> new ConfigView(true, codes(parse(c.events())),
                c.sensitiveLeaveLabel(), c.enabled(), c.updatedBy(), c.updatedAt())).orElse(null);
        List<EventTypeView> events = EVENTS.stream().map(t -> new EventTypeView(t.code(), t.label(), t.module())).toList();
        return new AdminView(config, events, DEFAULT_SENSITIVE_LABEL, store.recent(user.tenantId(), user.enterCd(), RECENT));
    }

    @Transactional
    public AdminView save(AuthUser user, SaveRequest r) {
        if (r == null) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, "요청 본문이 없어요");
        }
        String tenantId = user.tenantId();
        Optional<Config> old = store.config(tenantId);
        String url = r.webhookUrl() == null || r.webhookUrl().isBlank() ? null : r.webhookUrl().strip();
        if (url == null && old.isEmpty()) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, "슬랙 Incoming Webhook 주소를 입력해 주세요");
        }
        if (url != null) {
            checkUrl(url);
        }
        Set<WebhookEventType> events = parseRequested(r.events());
        if (events.isEmpty()) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, "보낼 알림 종류를 하나 이상 골라 주세요");
        }
        String label = r.sensitiveLeaveLabel() == null || r.sensitiveLeaveLabel().isBlank() ? DEFAULT_SENSITIVE_LABEL
                : r.sensitiveLeaveLabel().strip();
        if (label.length() > MAX_LABEL) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, "민감 휴가 표시 이름은 " + MAX_LABEL + "자 이내로 입력해 주세요");
        }
        byte[] enc;
        int version;
        if (url != null) {
            RrnCrypto.Sealed sealed = crypto.sealSecret(url.getBytes(StandardCharsets.UTF_8), urlContext(tenantId));
            enc = sealed.cipherText();
            version = sealed.keyVersion();
        } else {
            enc = old.get().urlEnc();
            version = old.get().urlKeyVersion();
        }
        store.save(new Config(tenantId, enc, version, join(events), label, r.enabled(), user.loginId(), null));
        if (!r.enabled()) {
            store.failPending(tenantId, "연동 꺼짐");
        }
        return view(user);
    }

    private void checkUrl(String url) {
        if (url.length() > MAX_URL || !SLACK_URL.matcher(url).matches()) {
            throw new WebhookException(HttpStatus.BAD_REQUEST,
                    "슬랙 Incoming Webhook 주소(https://hooks.slack.com/services/...)를 입력해 주세요");
        }
        try {
            guard.check(url);
        } catch (RejectedUrlException e) {
            throw new WebhookException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 이벤트 → 전송 기록

    /**
     * 업무 서비스의 이벤트를 받아, 그 법인 고객사의 슬랙 연동이 켜져 있고 이 알림 종류를 골랐으면 전송 기록(PENDING)을 넣는다.
     * 발행한 트랜잭션 안에서 돈다(업무 변경이 롤백되면 함께 없어진다).
     */
    @EventListener
    public void enqueue(WebhookEvent event) {
        if (!EVENTS.contains(event.type())) {
            return;
        }
        Optional<String> tenantId = store.tenantOf(event.enterCd());
        Optional<Config> config = tenantId.flatMap(store::config);
        if (config.isEmpty() || !config.get().enabled() || !parse(config.get().events()).contains(event.type())
                || !modules.enabledModules(tenantId.get()).contains(event.type().module())) {
            return;
        }
        store.leave(event.enterCd(), event.resourceId()).ifPresent(l -> store.insert(tenantId.get(), event.enterCd(),
                event.type().code(), message(event.type(), l, config.get().sensitiveLeaveLabel()), now()));
    }

    /**
     * 슬랙 문장. 휴가 종류 대신 민감 휴가 표시 이름만 쓴다(설정 이름, 기본 '휴가'). 사용자가 넣은 값(이름·표시 이름)은
     * 슬랙 제어 문자(&amp;·&lt;·&gt;)를 바꿔 멘션·링크로 해석되지 않게 한다.
     */
    static String message(WebhookEventType type, SlackStore.LeaveInfo l, String label) {
        String action = switch (type) {
            case LEAVE_REQUESTED -> "신청";
            case LEAVE_APPROVED -> "승인";
            case LEAVE_REJECTED -> "반려";
            case LEAVE_CANCELLED -> "취소";
            default -> throw new IllegalArgumentException(type.code());
        };
        return "[Glass HR] " + escape(l.empName()) + "님의 " + escape(label) + " " + action + " (" + l.startDate() + " ~ "
                + l.endDate() + ")";
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ---------------------------------------------------------------- 전송(WebhookDispatchJob)

    /** 보낼 때가 된 전송을 최대 BATCH 건 보낸다. 보낸 건수. 트랜잭션 없이 문장마다 커밋한다. */
    public int dispatchDue() {
        int sent = 0;
        for (long id : store.due(now(), WebhookService.BATCH)) {
            LocalDateTime claimNow = now();
            if (store.claim(id, claimNow, claimNow.plus(WebhookService.CLAIM_LEASE))) {
                store.pending(id).ifPresent(this::send);
                sent++;
            }
        }
        return sent;
    }

    private void send(Pending p) {
        Config c = p.config();
        if (!c.enabled()) {
            store.finish(p.deliveryId(), "FAILED", p.attempts(), now(), null, "연동 꺼짐");
            return;
        }
        WebhookEventType type = WebhookEventType.of(p.eventType()).orElse(null);
        if (type == null || !modules.enabledModules(p.tenantId()).contains(type.module())) {
            store.finish(p.deliveryId(), "FAILED", p.attempts(), now(), null, "모듈 구독 비활성");
            return;
        }
        Integer httpStatus = null;
        String error;
        byte[] plain = null;
        try {
            plain = crypto.openSecret(c.urlEnc(), c.urlKeyVersion(), urlContext(c.tenantId()));
            WebhookUrlGuard.CheckedUrl url = guard.checkForConnection(new String(plain, StandardCharsets.UTF_8));
            httpStatus = transport.post(url, Map.of(), body(p.text()));
            if (httpStatus >= 200 && httpStatus < 300) {
                store.finish(p.deliveryId(), "SUCCEEDED", p.attempts() + 1, now(), httpStatus, null);
                return;
            }
            error = "HTTP " + httpStatus;
        } catch (RejectedUrlException e) {
            error = "주소 거부: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "전송 중단";
        } catch (Exception e) {
            // 원인 종류만 남긴다(주소는 비밀값이라 남기지 않는다).
            error = "전송 실패: " + e.getClass().getSimpleName();
            log.debug("slack delivery {} failed", p.deliveryId(), e);
        } finally {
            if (plain != null) {
                Arrays.fill(plain, (byte) 0);
            }
        }
        int attempts = p.attempts() + 1;
        String err = error.length() <= WebhookService.MAX_ERROR ? error : error.substring(0, WebhookService.MAX_ERROR);
        if (attempts >= maxAttempts) {
            store.finish(p.deliveryId(), "FAILED", attempts, now(), httpStatus, err);
        } else {
            int shift = Math.min(attempts - 1, 10);
            store.retry(p.deliveryId(), attempts, now().plus(backoffBase.multipliedBy(1L << shift)), now(), httpStatus, err);
        }
    }

    /** 슬랙 Incoming Webhook 본문({"text": ...}). */
    static String body(String text) {
        try {
            return JSON.writeValueAsString(Map.of("text", text));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- 마스터 키 교체

    /** 마스터 키 교체 뒤 저장된 주소를 현재 마스터 키로 다시 암호화한다(기동 때 RrnKeyStartupMigration 이 부른다). */
    @Transactional
    public void migrateKeys() {
        if (!crypto.configured()) {
            return;
        }
        for (Config c : store.allConfigs()) {
            byte[] plain = null;
            try {
                plain = crypto.openSecret(c.urlEnc(), c.urlKeyVersion(), urlContext(c.tenantId()));
                RrnCrypto.Sealed current = crypto.sealSecret(plain, urlContext(c.tenantId()));
                if (current.keyVersion() != c.urlKeyVersion()) {
                    store.updateUrl(c.tenantId(), current.cipherText(), current.keyVersion());
                }
            } catch (RuntimeException e) {
                log.warn("고객사 {} 슬랙 주소 키 이전을 건너뛰었어요: {}", c.tenantId(), e.getClass().getSimpleName());
            } finally {
                if (plain != null) {
                    Arrays.fill(plain, (byte) 0);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 도우미

    private static Set<WebhookEventType> parseRequested(List<String> codes) {
        Set<WebhookEventType> out = new LinkedHashSet<>();
        if (codes == null) {
            return out;
        }
        for (String c : codes) {
            WebhookEventType t = WebhookEventType.of(c == null ? "" : c.strip()).filter(EVENTS::contains)
                    .orElseThrow(() -> new WebhookException(HttpStatus.BAD_REQUEST, "슬랙으로 보낼 수 없는 알림 종류예요: " + c));
            out.add(t);
        }
        return out;
    }

    private static Set<WebhookEventType> parse(String stored) {
        Set<WebhookEventType> out = new LinkedHashSet<>();
        for (String s : stored.split(",")) {
            WebhookEventType.of(s.strip()).filter(EVENTS::contains).ifPresent(out::add);
        }
        return out;
    }

    private static List<String> codes(Set<WebhookEventType> events) {
        return events.stream().map(WebhookEventType::code).toList();
    }

    private static String join(Set<WebhookEventType> events) {
        return events.stream().sorted().map(WebhookEventType::code).collect(Collectors.joining(","));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(WebhookService.SEOUL));
    }
}
