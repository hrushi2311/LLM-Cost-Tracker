package dev.llmcosttracker.auth;

import dev.llmcosttracker.api.ApiErrors;
import dev.llmcosttracker.config.ClientAddress;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.ServerSecurityContextRepository;
import org.springframework.security.web.server.context.WebSessionServerSecurityContextRepository;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRepository;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.server.firewall.ServerWebExchangeFirewall;
import org.springframework.security.web.server.firewall.StrictServerWebExchangeFirewall;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;
import org.springframework.web.server.adapter.WebHttpHandlerBuilder;
import org.springframework.web.server.session.DefaultWebSessionManager;
import org.springframework.web.server.session.WebSessionManager;

/**
 * Spring Security for the dashboard API, and nothing else.
 *
 * <p>The chain matches {@code /api/**} only. The proxy, health and static UI paths never enter it, so proxied
 * responses get no extra headers and the bytes stay exactly as the provider sent them.
 * <ul>
 *   <li>{@code POST /api/auth/login} is open (rate limited); every other API call needs the admin session (401).</li>
 *   <li>CSRF: state-changing calls by a signed-in session must send the session's token in {@code X-CSRF-Token}
 *       (403). Calls without a session get the 401 first; login itself only accepts JSON and has no token yet.</li>
 *   <li>All errors use the API's JSON shape; every API response is {@code Cache-Control: no-store}.</li>
 *   <li>No form login, HTTP Basic, logout page or saved requests.</li>
 * </ul>
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    static final String LOGIN_PATH = "/api/auth/login";
    private static final Set<HttpMethod> SAFE =
            Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.TRACE);

    /**
     * Spring Security's request firewall runs on every request, not just the API chain. It stays strict for the
     * dashboard, API and actuator, but skips {@code /proxy/**}: the proxy forwards any path, unchanged, to the
     * configured upstream base URL only (it never builds a host from request data), and must not answer paths
     * such as {@code //x} or encoded characters with 400s the provider would not have sent.
     */
    @Bean
    ServerWebExchangeFirewall firewall() {
        StrictServerWebExchangeFirewall strict = new StrictServerWebExchangeFirewall();
        return exchange -> exchange.getRequest().getPath().pathWithinApplication().value().startsWith("/proxy/")
                ? Mono.just(exchange)
                : strict.getFirewalledExchange(exchange);
    }

    @Bean
    ServerSecurityContextRepository securityContextRepository() {
        return new WebSessionServerSecurityContextRepository(); // also changes the session id on login
    }

    @Bean
    ServerCsrfTokenRepository csrfTokenRepository() {
        return new SessionCsrfTokenRepository();
    }

    @Bean(WebHttpHandlerBuilder.WEB_SESSION_MANAGER_BEAN_NAME)
    WebSessionManager webSessionManager(TrackerWebSessionStore store, ClientAddress client) {
        DefaultWebSessionManager manager = new DefaultWebSessionManager();
        manager.setSessionStore(store);
        manager.setSessionIdResolver(new SessionCookieResolver(client));
        return manager;
    }

    @Bean
    SecurityWebFilterChain apiSecurity(ServerHttpSecurity http, ServerSecurityContextRepository contexts,
            ServerCsrfTokenRepository csrfTokens, LoginRateLimiter limiter, ClientAddress client) {
        return http
                .securityMatcher(new PathPatternParserServerWebExchangeMatcher("/api/**"))
                .securityContextRepository(contexts)
                .requestCache(cache -> cache.requestCache(NoOpServerRequestCache.getInstance()))
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .headers(headers -> headers.cache(ServerHttpSecurity.HeaderSpec.CacheSpec::disable))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokens)
                        // Plain (unmasked) token: the UI reads it once from JSON and sends it back as a header.
                        .csrfTokenRequestHandler(new ServerCsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(csrfRequired())
                        .accessDeniedHandler((exchange, denied) -> ApiErrors.write(exchange.getResponse(),
                                HttpStatus.FORBIDDEN, "csrf_token_invalid",
                                "Missing or wrong " + SessionCsrfTokenRepository.HEADER + " header")))
                .authorizeExchange(auth -> auth
                        .pathMatchers(HttpMethod.POST, LOGIN_PATH).permitAll()
                        .anyExchange().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((exchange, e) -> ApiErrors.write(exchange.getResponse(),
                                HttpStatus.UNAUTHORIZED, "unauthorized", "Sign in first"))
                        .accessDeniedHandler((exchange, denied) -> ApiErrors.write(exchange.getResponse(),
                                HttpStatus.FORBIDDEN, "forbidden", "Not allowed")))
                .addFilterAt(noStore(), SecurityWebFiltersOrder.FIRST)
                .addFilterAt(new LoginRateLimitFilter(limiter, client), SecurityWebFiltersOrder.FIRST)
                .build();
    }

    /**
     * CSRF applies to state-changing methods from a signed-in session, except login. A request without a session
     * is refused by authorization (401) anyway, so checking its token first would only turn that into a 403.
     */
    private static ServerWebExchangeMatcher csrfRequired() {
        return exchange -> {
            if (SAFE.contains(exchange.getRequest().getMethod())
                    || exchange.getRequest().getPath().pathWithinApplication().value().equals(LOGIN_PATH)) {
                return ServerWebExchangeMatcher.MatchResult.notMatch();
            }
            return exchange.getSession()
                    .map(session -> session.getAttribute(
                            WebSessionServerSecurityContextRepository.DEFAULT_SPRING_SECURITY_CONTEXT_ATTR_NAME) != null)
                    .flatMap(signedIn -> signedIn ? ServerWebExchangeMatcher.MatchResult.match()
                            : ServerWebExchangeMatcher.MatchResult.notMatch());
        };
    }

    private static WebFilter noStore() {
        return (exchange, chain) -> {
            exchange.getResponse().getHeaders().setCacheControl("no-store");
            return chain.filter(exchange);
        };
    }
}
