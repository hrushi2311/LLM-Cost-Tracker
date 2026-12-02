package dev.llmcosttracker.auth;

import dev.llmcosttracker.api.ApiException;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.server.context.ServerSecurityContextRepository;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebSession;
import reactor.core.publisher.Mono;

/**
 * Admin sign-in through Spring Security: the password is checked by {@link AdminAuthenticationManager}, the security
 * context is saved in the WebSession (which gets a new id), and a fresh CSRF token is issued and returned. The
 * session id travels only in the HttpOnly, SameSite=Strict cookie. Login accepts only {@code application/json},
 * which a cross-site form cannot send.
 */
@RestController
@RequestMapping(path = "/api/auth", produces = MediaType.APPLICATION_JSON_VALUE)
public class AuthController {

    static final Duration IDLE_TIMEOUT = TrackerWebSessionStore.IDLE_TIMEOUT;

    /** {@code toString()} never shows the password (Spring logs decoded bodies at DEBUG). */
    public record LoginRequest(String password) {
        @Override
        public String toString() {
            return "LoginRequest[password=***]";
        }
    }

    /** {@code toString()} never shows the token (Spring logs encoded bodies at DEBUG). */
    public record SessionInfo(String csrfToken) {
        @Override
        public String toString() {
            return "SessionInfo[csrfToken=***]";
        }
    }

    private final AdminAuthenticationManager authentication;
    private final ServerSecurityContextRepository contexts;
    private final ServerCsrfTokenRepository csrfTokens;

    public AuthController(AdminAuthenticationManager authentication, ServerSecurityContextRepository contexts,
            ServerCsrfTokenRepository csrfTokens) {
        this.authentication = authentication;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<SessionInfo> login(@RequestBody LoginRequest body, ServerWebExchange exchange) {
        if (body.password() == null || body.password().isEmpty()) {
            return Mono.error(ApiException.validation("password is required"));
        }
        return authentication
                .authenticate(UsernamePasswordAuthenticationToken.unauthenticated(
                        AdminAuthenticationManager.ADMIN, body.password()))
                .onErrorMap(BadCredentialsException.class,
                        e -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Wrong password"))
                .flatMap(auth -> contexts.save(exchange, new SecurityContextImpl(auth)))
                .then(exchange.getSession().doOnNext(session -> session.setMaxIdleTime(IDLE_TIMEOUT)))
                .then(csrfTokens.generateToken(exchange))
                .flatMap(token -> csrfTokens.saveToken(exchange, token).thenReturn(new SessionInfo(token.getToken())));
    }

    @PostMapping("/logout")
    public Mono<ResponseEntity<Void>> logout(ServerWebExchange exchange) {
        // Invalidating ends the session in the store; the session manager then expires the cookie (Max-Age=0).
        return exchange.getSession().flatMap(WebSession::invalidate)
                .thenReturn(ResponseEntity.noContent().build());
    }

    /** For a dashboard page reload: the cookie is HttpOnly, so the UI asks for its CSRF token here. */
    @GetMapping("/session")
    public Mono<SessionInfo> session(ServerWebExchange exchange) {
        return csrfTokens.loadToken(exchange)
                .switchIfEmpty(csrfTokens.generateToken(exchange)
                        .flatMap(token -> csrfTokens.saveToken(exchange, token).thenReturn(token)))
                .map(token -> new SessionInfo(token.getToken()));
    }
}
