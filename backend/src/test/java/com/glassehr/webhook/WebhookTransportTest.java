package com.glassehr.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;

class WebhookTransportTest {

    @Test
    void requestTargetPercentEncodesUnicodePathAndQuery() {
        URI uri = URI.create("https://example.com/수신?key=한글");

        assertThat(WebhookTransport.requestTarget(uri))
                .isEqualTo("/%EC%88%98%EC%8B%A0?key=%ED%95%9C%EA%B8%80");
    }

    @Test
    void requestTargetUsesSlashForEmptyPath() {
        assertThat(WebhookTransport.requestTarget(URI.create("https://example.com"))).isEqualTo("/");
    }
}
