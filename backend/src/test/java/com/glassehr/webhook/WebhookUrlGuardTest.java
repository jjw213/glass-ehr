package com.glassehr.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.webhook.WebhookUrlGuard.RejectedUrlException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 웹훅 주소 검사(#204, SSRF 방지). DNS 는 가짜 해석기로 바꾼다(네트워크 없이). */
class WebhookUrlGuardTest {

    /** 공개(문서용 TEST-NET-3) 주소와 내부 주소로 풀리는 가짜 호스트. */
    private static final Map<String, String> DNS = Map.of(
            "hooks.example.com", "203.0.113.10",
            "rebind.example.com", "10.1.2.3",
            "meta.example.com", "169.254.169.254");

    private final WebhookUrlGuard guard = new WebhookUrlGuard(host -> {
        String ip = DNS.get(host);
        if (ip != null) {
            return new InetAddress[] {InetAddress.getByName(ip)};
        }
        if (host.matches("[0-9a-f:.]+")) {
            return new InetAddress[] {InetAddress.getByName(host)};
        }
        throw new UnknownHostException(host);
    });

    private void rejects(String url) {
        assertThatThrownBy(() -> guard.check(url)).as(url).isInstanceOf(RejectedUrlException.class);
    }

    @Test
    void 공개_https_주소는_통과한다() {
        assertThat(guard.check("https://hooks.example.com/glass?x=1").getHost()).isEqualTo("hooks.example.com");
        assertThat(guard.check("https://203.0.113.10:8443/hook")).isNotNull();
    }

    @Test
    void https가_아니면_거부한다() {
        rejects("http://hooks.example.com/");
        rejects("ftp://hooks.example.com/");
        rejects("hooks.example.com/");
        rejects("");
        rejects(null);
        rejects("https://hooks.example.com/" + "a".repeat(WebhookUrlGuard.MAX_URL));
        rejects("https://user:pw@hooks.example.com/");
        rejects("https://hooks.example.com/#frag");
    }

    @Test
    void 사설_루프백_메타데이터_주소는_거부한다() {
        rejects("https://localhost/");
        rejects("https://api.localhost/");
        rejects("https://db.internal/");
        rejects("https://printer.local/");
        rejects("https://127.0.0.1/");
        rejects("https://10.0.0.5/");
        rejects("https://172.16.0.1/");
        rejects("https://172.31.255.255/");
        rejects("https://192.168.0.10/");
        rejects("https://169.254.169.254/latest/meta-data/");
        rejects("https://0.0.0.0/");
        rejects("https://100.64.0.1/");
        rejects("https://[::1]/");
        rejects("https://[fd00::1]/");
        rejects("https://[fe80::1]/");
        rejects("https://[::ffff:10.0.0.1]/");
        // 공개 이름이어도 내부 주소로 풀리면 거부(DNS 재바인딩 대비, 전송 직전에도 다시 검사)
        rejects("https://rebind.example.com/");
        rejects("https://meta.example.com/");
        // 못 찾는 호스트
        rejects("https://nowhere.example.com/");
    }

    @Test
    void 사설_대역_경계() throws Exception {
        assertThat(WebhookUrlGuard.isInternal(InetAddress.getByName("172.15.255.255"))).isFalse();
        assertThat(WebhookUrlGuard.isInternal(InetAddress.getByName("172.32.0.0"))).isFalse();
        assertThat(WebhookUrlGuard.isInternal(InetAddress.getByName("100.63.255.255"))).isFalse();
        assertThat(WebhookUrlGuard.isInternal(InetAddress.getByName("100.128.0.0"))).isFalse();
        assertThat(WebhookUrlGuard.isInternal(InetAddress.getByName("8.8.8.8"))).isFalse();
    }
}
