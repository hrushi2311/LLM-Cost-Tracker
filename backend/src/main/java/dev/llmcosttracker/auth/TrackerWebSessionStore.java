package dev.llmcosttracker.auth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.WebSession;
import org.springframework.web.server.session.WebSessionStore;
import reactor.core.publisher.Mono;

/**
 * The {@link WebSessionStore} behind Spring's {@code WebSession}, which Spring Security keeps the admin's security
 * context and CSRF token in. It replaces {@code InMemoryWebSessionStore} for three reasons:
 * <ul>
 *   <li>session ids are 32 bytes from {@code SecureRandom} (Spring's store issues UUIDs);</li>
 *   <li>besides the idle timeout, a session also ends 7 days after it was created, whatever the activity;</li>
 *   <li>time comes from the injected {@link Clock}, so expiry is testable.</li>
 * </ul>
 * Only the SHA-256 of an id is kept as the map key. At most {@link #MAX_SESSIONS} live sessions; the oldest is
 * dropped to make room. Sessions are in memory, so a restart signs the admin out.
 */
@Component
public class TrackerWebSessionStore implements WebSessionStore {

    static final Duration IDLE_TIMEOUT = Duration.ofHours(12);
    static final Duration MAX_AGE = Duration.ofDays(7);
    static final int MAX_SESSIONS = 1_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<String, Session> byIdHash = new ConcurrentHashMap<>();
    private final Clock clock;

    public TrackerWebSessionStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Mono<WebSession> createWebSession() {
        return Mono.fromSupplier(() -> new Session(randomId(), clock.instant()));
    }

    @Override
    public Mono<WebSession> retrieveSession(String id) {
        if (id == null || id.isEmpty() || id.length() > 100) {
            return Mono.empty();
        }
        String key = ProjectKeys.hash(id);
        Session s = byIdHash.get(key);
        if (s == null) {
            return Mono.empty();
        }
        Instant now = clock.instant();
        if (s.isExpired(now)) {
            byIdHash.remove(key, s);
            return Mono.empty();
        }
        s.lastAccessTime = now;
        return Mono.just(s);
    }

    @Override
    public Mono<Void> removeSession(String id) {
        return Mono.fromRunnable(() -> byIdHash.remove(ProjectKeys.hash(id)));
    }

    @Override
    public Mono<WebSession> updateLastAccessTime(WebSession webSession) {
        return Mono.fromSupplier(() -> {
            ((Session) webSession).lastAccessTime = clock.instant();
            return webSession;
        });
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 600_000)
    public void purgeExpired() {
        Instant now = clock.instant();
        byIdHash.values().removeIf(s -> s.isExpired(now));
    }

    int size() {
        return byIdHash.size();
    }

    private void store(Session s) {
        if (byIdHash.size() >= MAX_SESSIONS && !byIdHash.containsKey(ProjectKeys.hash(s.id))) {
            purgeExpired();
            if (byIdHash.size() >= MAX_SESSIONS) {
                byIdHash.entrySet().stream()
                        .min(Comparator.comparing(e -> e.getValue().creationTime))
                        .ifPresent(e -> byIdHash.remove(e.getKey()));
            }
        }
        byIdHash.put(ProjectKeys.hash(s.id), s);
    }

    private static String randomId() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private enum State { NEW, STARTED, EXPIRED }

    private final class Session implements WebSession {

        private volatile String id;
        private final Map<String, Object> attributes = new ConcurrentHashMap<>();
        private final Instant creationTime;
        private volatile Instant lastAccessTime;
        private volatile Duration maxIdleTime = IDLE_TIMEOUT;
        private volatile State state = State.NEW;

        Session(String id, Instant now) {
            this.id = id;
            this.creationTime = now;
            this.lastAccessTime = now;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return attributes;
        }

        @Override
        public void start() {
            if (state == State.NEW) {
                state = State.STARTED;
            }
        }

        @Override
        public boolean isStarted() {
            return state == State.STARTED || (state == State.NEW && !attributes.isEmpty());
        }

        @Override
        public Mono<Void> changeSessionId() {
            return Mono.fromRunnable(() -> {
                String old = id;
                id = randomId();
                if (byIdHash.remove(ProjectKeys.hash(old)) != null) {
                    byIdHash.put(ProjectKeys.hash(id), this);
                }
            });
        }

        @Override
        public Mono<Void> invalidate() {
            return Mono.fromRunnable(() -> {
                state = State.EXPIRED;
                attributes.clear();
                byIdHash.remove(ProjectKeys.hash(id));
            });
        }

        @Override
        public Mono<Void> save() {
            return Mono.fromRunnable(() -> {
                if (state == State.EXPIRED) {
                    return;
                }
                if (isStarted()) {
                    state = State.STARTED;
                    store(this);
                }
            });
        }

        @Override
        public boolean isExpired() {
            return isExpired(clock.instant());
        }

        boolean isExpired(Instant now) {
            return state == State.EXPIRED
                    || now.isAfter(lastAccessTime.plus(maxIdleTime))
                    || now.isAfter(creationTime.plus(MAX_AGE));
        }

        @Override
        public Instant getCreationTime() {
            return creationTime;
        }

        @Override
        public Instant getLastAccessTime() {
            return lastAccessTime;
        }

        @Override
        public void setMaxIdleTime(Duration maxIdleTime) {
            this.maxIdleTime = maxIdleTime;
        }

        @Override
        public Duration getMaxIdleTime() {
            return maxIdleTime;
        }
    }
}
