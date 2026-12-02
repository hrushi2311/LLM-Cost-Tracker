package dev.llmcosttracker.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.test.context.TestPropertySource;

/**
 * Login rate limit and Secure cookie behind a trusted reverse proxy. The test client connects over a real socket from
 * localhost, so it plays the proxy.
 */
@TestPropertySource(properties = "tracker.trusted-proxies=127.0.0.1, ::1")
class TrustedProxiesApiTest extends ApiTestBase {

    @org.springframework.boot.test.web.server.LocalServerPort
    int port;

    /** Over a socket: the default test client is bound to the app in memory and has no peer address. */
    private org.springframework.test.web.reactive.server.WebTestClient http() {
        return org.springframework.test.web.reactive.server.WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port).responseTimeout(Duration.ofSeconds(60)).build();
    }

    private int login(String password, String forwardedFor) {
        return http().post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-For", forwardedFor)
                .bodyValue(Map.of("password", password)).exchange()
                .returnResult(String.class).getStatus().value();
    }

    @Test
    void eachForwardedClientHasItsOwnLimit() {
        clock.advance(Duration.ofSeconds(61));
        for (int i = 0; i < 5; i++) {
            assertThat(login("guess-" + i, "203.0.113.1")).isEqualTo(401);
        }
        assertThat(login(PASSWORD, "203.0.113.1")).isEqualTo(429);
        // Another client behind the same proxy is not blocked by the first one's attempts.
        assertThat(login(PASSWORD, "203.0.113.2")).isEqualTo(200);
        // Entries the client wrote itself (left of the proxy's) cannot dodge the limit.
        assertThat(login(PASSWORD, "198.51.100.77, 203.0.113.1")).isEqualTo(429);
    }

    @Test
    void forwardedProtoFromTheProxyMakesTheCookieSecure() {
        clock.advance(Duration.ofSeconds(61));
        ResponseCookie cookie = http().post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-Proto", "https").header("X-Forwarded-For", "203.0.113.50")
                .bodyValue(Map.of("password", PASSWORD)).exchange()
                .expectStatus().isOk()
                .returnResult(String.class).getResponseCookies().getFirst("tracker_session");

        assertThat(cookie.isSecure()).isTrue();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
    }
}
