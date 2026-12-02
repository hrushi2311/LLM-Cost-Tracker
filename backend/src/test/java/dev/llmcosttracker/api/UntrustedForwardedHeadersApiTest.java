package dev.llmcosttracker.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;

/** Without TRACKER_TRUSTED_PROXIES (the default), forwarded headers from clients change nothing. */
class UntrustedForwardedHeadersApiTest extends ApiTestBase {

    @org.springframework.boot.test.web.server.LocalServerPort
    int port;

    /** Over a socket, so the server sees a real peer address (127.0.0.1, not trusted here). */
    private org.springframework.test.web.reactive.server.WebTestClient http() {
        return org.springframework.test.web.reactive.server.WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port).responseTimeout(Duration.ofSeconds(60)).build();
    }

    @Test
    void aClientCannotDodgeTheLoginLimitWithXForwardedFor() {
        clock.advance(Duration.ofSeconds(61));
        for (int i = 0; i < 5; i++) {
            http().post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .header("X-Forwarded-For", "203.0.113." + i)
                    .bodyValue(Map.of("password", "guess-" + i)).exchange()
                    .expectStatus().isUnauthorized();
        }
        http().post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-For", "203.0.113.99")
                .bodyValue(Map.of("password", PASSWORD)).exchange()
                .expectStatus().isEqualTo(429);
    }

    @Test
    void forwardedProtoIsIgnored() {
        clock.advance(Duration.ofSeconds(61));
        ResponseCookie cookie = http().post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-Proto", "https")
                .bodyValue(Map.of("password", PASSWORD)).exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseCookies().getFirst("tracker_session");

        assertThat(cookie.isSecure()).isFalse();
    }
}
