package com.glassehr.ops;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 운영자 알림(#178): 무료체험 신청·만료 안내를 운영자 텔레그램으로 보낸다. 이메일 발송 수단이 아직 없어서 고객 안내는 화면 배너로,
 * 운영자 안내는 여기로 한다. 봇 토큰·채팅 ID 는 환경변수({@code OPS_TELEGRAM_BOT_TOKEN}, {@code OPS_TELEGRAM_CHAT_ID})로만
 * 받고, 비어 있으면 서버 로그에만 남긴다. 알림에는 개인정보(담당자 이름·이메일·연락처)를 넣지 않는다(신청 번호·회사 이름만).
 * 발송 실패는 업무 처리를 막지 않는다(로그만 남김).
 */
@Component
public class OpsNotifier {

    private static final Logger log = LoggerFactory.getLogger(OpsNotifier.class);

    private final String botToken;
    private final String chatId;
    private final HttpClient http;

    public OpsNotifier(@Value("${glassehr.ops.telegram-bot-token:}") String botToken,
            @Value("${glassehr.ops.telegram-chat-id:}") String chatId) {
        this.botToken = botToken == null ? "" : botToken.strip();
        this.chatId = chatId == null ? "" : chatId.strip();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /** 알림 한 건. 설정이 없으면 로그만. */
    public void send(String text) {
        if (botToken.isEmpty() || chatId.isEmpty()) {
            log.info("운영자 알림(텔레그램 설정 없음): {}", text);
            return;
        }
        try {
            String form = "chat_id=" + URLEncoder.encode(chatId, StandardCharsets.UTF_8)
                    + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + botToken + "/sendMessage"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build();
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() / 100 != 2) {
                log.warn("운영자 알림 실패 status={}", res.statusCode());
            }
        } catch (java.io.IOException e) {
            log.warn("운영자 알림 실패: {}", e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("운영자 알림 중단");
        }
    }
}
