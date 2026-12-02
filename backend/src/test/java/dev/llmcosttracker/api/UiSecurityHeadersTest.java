package dev.llmcosttracker.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Dashboard pages get a CSP and friends; proxied and API responses never get the UI's headers. */
class UiSecurityHeadersTest extends ApiTestBase {

    @Test
    void dashboardPagesCarryAStrictContentSecurityPolicy() {
        // index.html exists only when the frontend was built; the headers are set either way.
        web.get().uri("/").exchange()
                .expectHeader().valueMatches("Content-Security-Policy", ".*script-src 'self';.*frame-ancestors 'none'.*")
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer");
    }

    @Test
    void proxyResponsesAreLeftAlone() {
        web.post().uri("/proxy/openai/chat/completions").contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange()
                .expectStatus().isUnauthorized() // no project key
                .expectHeader().doesNotExist("Content-Security-Policy")
                .expectHeader().doesNotExist("X-Frame-Options")
                .expectHeader().doesNotExist("Set-Cookie");
    }

    @Test
    void theRequestFirewallStaysStrictOutsideTheProxy() {
        // Spring Security's StrictServerWebExchangeFirewall rejects non-normalised paths everywhere but /proxy/**
        // (CustomProviderIntegrationTest checks that such proxy paths still reach only the configured upstream).
        // Exact URIs: a URI template would normalise the path before it is sent.
        web.get().uri(java.net.URI.create("http://localhost/api//projects")).cookie("tracker_session", sessionCookie)
                .exchange().expectStatus().isBadRequest();
        web.get().uri(java.net.URI.create("http://localhost/assets/..%2F..%2Fetc/passwd")).exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void apiResponsesUseSpringSecurityHeadersNotTheUiPolicy() {
        get("/api/projects").exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("Content-Security-Policy")
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff");
    }
}
