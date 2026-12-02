package dev.llmcosttracker.auth;

import dev.llmcosttracker.config.TrackerProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Checks the single admin password ({@code TRACKER_ADMIN_PASSWORD}). The SHA-256 digests of the given and configured
 * passwords are compared with {@code MessageDigest.isEqual}, so timing does not reveal where they differ.
 *
 * <p>Being a {@link ReactiveAuthenticationManager} bean also stops Spring Boot from creating its default user with a
 * generated password (which it would print to the log).
 */
@Component
public class AdminAuthenticationManager implements ReactiveAuthenticationManager {

    public static final String ADMIN = "admin";
    static final int MAX_PASSWORD_LENGTH = 1024;

    private final byte[] passwordDigest;

    public AdminAuthenticationManager(TrackerProperties props) {
        this.passwordDigest = sha256(props.adminPassword());
    }

    @Override
    public Mono<Authentication> authenticate(Authentication authentication) {
        return Mono.fromSupplier(() -> {
            Object credentials = authentication.getCredentials();
            String given = credentials == null ? "" : credentials.toString();
            if (given.isEmpty() || given.length() > MAX_PASSWORD_LENGTH
                    || !MessageDigest.isEqual(passwordDigest, sha256(given))) {
                throw new BadCredentialsException("Wrong password");
            }
            return UsernamePasswordAuthenticationToken.authenticated(ADMIN, null,
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        });
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
