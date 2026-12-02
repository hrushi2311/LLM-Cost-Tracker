package dev.llmcosttracker.config;

import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Security headers for the dashboard's own pages (index.html and its assets): a strict Content-Security-Policy
 * (same-origin scripts, no framing), nosniff and no referrer. Proxy and actuator responses are never touched, so
 * proxied bytes and headers stay exactly as the provider sent them; the API gets its headers from Spring Security.
 */
@Component
@Order(-90)
public class UiSecurityHeadersFilter implements WebFilter {

    static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
            + "img-src 'self' data:; connect-src 'self'; font-src 'self'; object-src 'none'; base-uri 'none'; "
            + "form-action 'self'; frame-ancestors 'none'";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (HttpMethod.GET.equals(exchange.getRequest().getMethod()) && isUi(path)) {
            HttpHeaders h = exchange.getResponse().getHeaders();
            h.set("Content-Security-Policy", CSP);
            h.set("X-Content-Type-Options", "nosniff");
            h.set("X-Frame-Options", "DENY");
            h.set("Referrer-Policy", "no-referrer");
        }
        return chain.filter(exchange);
    }

    static boolean isUi(String path) {
        return !(path.startsWith("/proxy") || path.startsWith("/api") || path.startsWith("/actuator"));
    }
}
