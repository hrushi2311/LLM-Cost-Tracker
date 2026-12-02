package dev.llmcosttracker.auth;

import dev.llmcosttracker.api.ApiErrors;
import dev.llmcosttracker.config.ClientAddress;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * First filter of the API security chain: counts every {@code POST /api/auth/login} against the client IP
 * ({@link ClientAddress}, which honours {@code TRACKER_TRUSTED_PROXIES}) and answers 429 over the limit. Spring
 * Security has no rate limiting of its own. Not a bean, so it only runs inside the chain.
 */
public class LoginRateLimitFilter implements WebFilter {

    private final LoginRateLimiter limiter;
    private final ClientAddress client;

    public LoginRateLimitFilter(LoginRateLimiter limiter, ClientAddress client) {
        this.limiter = limiter;
        this.client = client;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!HttpMethod.POST.equals(exchange.getRequest().getMethod())
                || !exchange.getRequest().getPath().pathWithinApplication().value().equals(SecurityConfig.LOGIN_PATH)) {
            return chain.filter(exchange);
        }
        long retryAfter = limiter.tryAcquire(client.clientIp(exchange.getRequest()));
        if (retryAfter > 0) {
            exchange.getResponse().getHeaders().set("Retry-After", Long.toString(retryAfter));
            return ApiErrors.write(exchange.getResponse(), HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                    "Too many sign-in attempts; try again in a minute");
        }
        return chain.filter(exchange);
    }
}
