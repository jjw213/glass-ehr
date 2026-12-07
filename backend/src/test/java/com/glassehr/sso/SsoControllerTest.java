package com.glassehr.sso;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

class SsoControllerTest {

    @Test
    void SSO_완료_응답은_이전_Node_세션_쿠키를_폐기한다() {
        ResponseEntity<Void> response = SsoController.redirectAfterSso(URI.create("/"));

        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .contains("ghr_session=", "Path=/", "Max-Age=0", "HttpOnly", "SameSite=Lax");
    }
}
