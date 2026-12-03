package com.glassehr.webhook;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 웹훅 HTTP 전송(#204). 리디렉트를 따라가지 않는다(검사한 주소 밖으로 나가지 않게, SSRF 방지). 응답 본문은 읽지 않는다.
 * 테스트는 {@link WebhookService} 에 다른 구현을 넣어 실패·성공을 흉내 낸다.
 */
@Component
public class WebhookTransport {

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** POST 하고 HTTP 상태 코드를 돌려준다. 연결 실패·시간 초과는 예외. */
    public int post(URI uri, Map<String, String> headers, String body) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(b::header);
        return client.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
