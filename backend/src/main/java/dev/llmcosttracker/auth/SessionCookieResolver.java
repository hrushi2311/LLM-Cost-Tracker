package dev.llmcosttracker.auth;

import dev.llmcosttracker.config.ClientAddress;
import java.util.List;
import org.springframework.http.HttpCookie;
import org.springframework.http.ResponseCookie;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.session.WebSessionIdResolver;

/**
 * The session cookie: {@code tracker_session}, HttpOnly, SameSite=Strict, Path=/, no Max-Age (ends with the
 * browser), and Secure when the browser used HTTPS, including behind a trusted proxy that sets
 * {@code X-Forwarded-Proto} (Spring's resolver only looks at the request's own scheme).
 */
public class SessionCookieResolver implements WebSessionIdResolver {

    public static final String COOKIE = "tracker_session";

    private final ClientAddress client;

    public SessionCookieResolver(ClientAddress client) {
        this.client = client;
    }

    @Override
    public List<String> resolveSessionIds(ServerWebExchange exchange) {
        List<HttpCookie> cookies = exchange.getRequest().getCookies().get(COOKIE);
        return cookies == null ? List.of() : cookies.stream().map(HttpCookie::getValue).toList();
    }

    @Override
    public void setSessionId(ServerWebExchange exchange, String id) {
        exchange.getResponse().getCookies().set(COOKIE, cookie(exchange, id, false));
    }

    @Override
    public void expireSession(ServerWebExchange exchange) {
        exchange.getResponse().getCookies().set(COOKIE, cookie(exchange, "", true));
    }

    private ResponseCookie cookie(ServerWebExchange exchange, String value, boolean expire) {
        ResponseCookie.ResponseCookieBuilder b = ResponseCookie.from(COOKIE, value)
                .httpOnly(true)
                .sameSite("Strict")
                .secure(client.isHttps(exchange.getRequest()))
                .path("/");
        if (expire) {
            b.maxAge(0);
        }
        return b.build();
    }
}
