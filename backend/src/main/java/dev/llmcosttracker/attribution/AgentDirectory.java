package dev.llmcosttracker.attribution;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * In-memory copy of every project's agents and aliases, so the proxy can find the agent of a request without the
 * database (needed for per-agent budget enforcement before forwarding).
 *
 * <p>Lookup mirrors {@link AgentRepository#resolve}: the alias table first (the slug, or {@code fp:<hash>}), then
 * the agent by name (header, path, unattributed) or by fingerprint. Reloaded with the budget spend (every 60 s and
 * at startup); the batch writer adds agents it creates, and merges trigger a reload, so new agents are usually known
 * within one batch. An agent not known yet has no budget of its own, so only project budgets can apply to it.
 */
@Component
public class AgentDirectory {

    private record Snapshot(Map<UUID, Map<String, UUID>> aliases, Map<UUID, Map<String, UUID>> byName,
            Map<UUID, Map<String, UUID>> byFingerprint) {}

    private final JdbcTemplate jdbc;
    private volatile Snapshot snapshot =
            new Snapshot(new ConcurrentHashMap<>(), new ConcurrentHashMap<>(), new ConcurrentHashMap<>());

    public AgentDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UUID> find(UUID projectId, AgentRef ref) {
        if (projectId == null || ref == null) {
            return Optional.empty();
        }
        Snapshot s = snapshot;
        UUID aliased = s.aliases.getOrDefault(projectId, Map.of()).get(ref.aliasKey());
        if (aliased != null) {
            return Optional.of(aliased);
        }
        return ref.source() == AgentSource.FINGERPRINT
                ? Optional.ofNullable(s.byFingerprint.getOrDefault(projectId, Map.of()).get(ref.fingerprint()))
                : Optional.ofNullable(s.byName.getOrDefault(projectId, Map.of()).get(ref.name()));
    }

    /** Called by the batch writer after it resolved (and maybe created) an agent. */
    public void remember(UUID projectId, AgentRef ref, UUID agentId) {
        Snapshot s = snapshot;
        if (ref.source() == AgentSource.FINGERPRINT) {
            s.byFingerprint.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>()).putIfAbsent(ref.fingerprint(), agentId);
        } else {
            s.byName.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>()).putIfAbsent(ref.name(), agentId);
        }
    }

    /** Replaces the whole copy from the database. Throws if the database is unavailable (the old copy stays). */
    public void reload() {
        Map<UUID, Map<String, UUID>> aliases = new ConcurrentHashMap<>();
        Map<UUID, Map<String, UUID>> byName = new ConcurrentHashMap<>();
        Map<UUID, Map<String, UUID>> byFingerprint = new ConcurrentHashMap<>();
        jdbc.query("SELECT project_id, alias, agent_id FROM agent_alias", rs -> {
            aliases.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ConcurrentHashMap<>())
                    .put(rs.getString(2), rs.getObject(3, UUID.class));
        });
        jdbc.query("SELECT project_id, id, name, fingerprint FROM agent", rs -> {
            UUID project = rs.getObject(1, UUID.class);
            UUID id = rs.getObject(2, UUID.class);
            byName.computeIfAbsent(project, k -> new ConcurrentHashMap<>()).put(rs.getString(3), id);
            String fp = rs.getString(4);
            if (fp != null) {
                byFingerprint.computeIfAbsent(project, k -> new ConcurrentHashMap<>()).put(fp, id);
            }
        });
        snapshot = new Snapshot(aliases, byName, byFingerprint);
    }
}
