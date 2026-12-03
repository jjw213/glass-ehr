package com.glassehr.webhook;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.springframework.stereotype.Component;

/**
 * 웹훅 HTTP 전송(#204). 리디렉트를 따라가지 않는다(검사한 주소 밖으로 나가지 않게, SSRF 방지). 응답 본문은 읽지 않는다.
 * 테스트는 {@link WebhookService} 에 다른 구현을 넣어 실패·성공을 흉내 낸다.
 */
@Component
public class WebhookTransport {

    /** 검사한 IP에 직접 POST한다. TLS SNI와 호스트명 검증에는 원래 호스트명을 유지한다. */
    public int post(WebhookUrlGuard.CheckedUrl checked, Map<String, String> headers, String body)
            throws IOException, InterruptedException {
        URI uri = checked.uri();
        int port = uri.getPort() < 0 ? 443 : uri.getPort();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(checked.address(), port), 5_000);
            plain.setSoTimeout(10_000);
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket ssl = (SSLSocket) factory.createSocket(
                    plain, uri.getHost(), port, true)) {
                SSLParameters parameters = ssl.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                if (!uri.getHost().matches("[0-9.]+") && !uri.getHost().contains(":")) {
                    parameters.setServerNames(java.util.List.of(new SNIHostName(uri.getHost())));
                }
                ssl.setSSLParameters(parameters);
                ssl.startHandshake();
                String target = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
                if (uri.getRawQuery() != null) {
                    target += "?" + uri.getRawQuery();
                }
                StringBuilder request = new StringBuilder("POST ").append(target).append(" HTTP/1.1\r\n")
                        .append("Host: ").append(uri.getHost()).append(port == 443 ? "" : ":" + port).append("\r\n")
                        .append("Content-Type: application/json; charset=utf-8\r\n")
                        .append("Content-Length: ").append(bytes.length).append("\r\n")
                        .append("Connection: close\r\n");
                headers.forEach((name, value) -> request.append(name).append(": ").append(value).append("\r\n"));
                request.append("\r\n");
                ssl.getOutputStream().write(request.toString().getBytes(StandardCharsets.US_ASCII));
                ssl.getOutputStream().write(bytes);
                ssl.getOutputStream().flush();
                String status = readLine(ssl);
                if (status == null || !status.matches("HTTP/1\\.[01] [0-9]{3}( .*)?")) {
                    throw new IOException("올바르지 않은 HTTP 응답");
                }
                return Integer.parseInt(status.substring(9, 12));
            }
        }
    }

    private static String readLine(SSLSocket socket) throws IOException {
        StringBuilder line = new StringBuilder();
        int previous = -1;
        for (int count = 0; count < 4096; count++) {
            int current = socket.getInputStream().read();
            if (current < 0) {
                return null;
            }
            if (previous == '\r' && current == '\n') {
                return line.substring(0, line.length() - 1);
            }
            line.append((char) current);
            previous = current;
        }
        throw new IOException("HTTP 상태 줄이 너무 깁니다");
    }
}
