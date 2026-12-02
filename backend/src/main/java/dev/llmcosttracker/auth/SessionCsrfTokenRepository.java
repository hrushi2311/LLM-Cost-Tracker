package dev.llmcosttracker.auth;

import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.security.web.server.csrf.DefaultCsrfToken;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRepository;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Keeps the CSRF token in the admin's session, like Spring's {@code WebSessionServerCsrfTokenRepository}, but with
 * 32 random bytes from {@code SecureRandom} rather than a UUID. Clients send it in {@code X-CSRF-Token}.
 */
public class SessionCsrfTokenRepository implements ServerCsrfTokenRepository {

    public static final String HEADER = "X-CSRF-Token";
    static final String ATTRIBUTE = SessionCsrfTokenRepository.class.getName() + ".TOKEN";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public Mono<CsrfToken> generateToken(ServerWebExchange exchange) {
        return Mono.fromSupplier(() -> {
            byte[] bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            return new DefaultCsrfToken(HEADER, "_csrf",
                    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        });
    }

    @Override
    public Mono<Void> saveToken(ServerWebExchange exchange, CsrfToken token) {
        return exchange.getSession().doOnNext(session -> {
            if (token == null) {
                session.getAttributes().remove(ATTRIBUTE);
            } else {
                session.getAttributes().put(ATTRIBUTE, token);
            }
        }).then();
    }

    @Override
    public Mono<CsrfToken> loadToken(ServerWebExchange exchange) {
        return exchange.getSession().mapNotNull(session -> session.getAttribute(ATTRIBUTE));
    }
}
