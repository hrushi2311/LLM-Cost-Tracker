package dev.llmcosttracker.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.llmcosttracker.Await;
import dev.llmcosttracker.budget.BudgetTracker;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Milestone 7 acceptance: while an enforced budget is exceeded, the proxy answers 429 with SPEC.md's body before
 * forwarding anything. Per-agent budgets find the agent from memory for header, path, fingerprint and merged (alias)
 * names.
 */
class BudgetEnforcementIntegrationTest extends ProxyIntegrationTestBase {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String CHAT = "{\"model\":\"gpt-4o\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @Autowired
    BudgetTracker tracker;

    private UUID agent(String name, String source, String fingerprint) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO agent (id, project_id, name, source, fingerprint) VALUES (?, ?, ?, ?, ?)",
                id, projectId, name, source, fingerprint);
        return id;
    }

    /** An enforced (or not) monthly budget of $1.00 with $1.50 already spent, then a reload. */
    private UUID exceededBudget(UUID agentId, boolean enforce) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO budget (id, project_id, agent_id, period, limit_usd, alert_pct, enforce) "
                + "VALUES (?, ?, ?, 'month', 1.00, 80, ?)", id, projectId, agentId, enforce);
        jdbc.update("INSERT INTO usage_event (project_id, agent_id, provider, endpoint, model, cost_usd, status_code, "
                + "latency_ms) VALUES (?, ?, 'openai', 'chat.completions', 'gpt-4o', 1.50, 200, 10)", projectId, agentId);
        tracker.reload();
        return id;
    }

    private void assertBlocked(HttpResponse<byte[]> response, UUID budgetId) throws Exception {
        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith("application/json"));
        JsonNode error = JSON.readTree(response.body()).get("error");
        assertThat(error.get("type").asText()).isEqualTo("budget_exceeded");
        assertThat(error.get("budget_id").asText()).isEqualTo(budgetId.toString());
        assertThat(error.get("message").asText()).contains("$1.00").contains("$1.50").contains("not sent to the provider");
        assertThat(JSON.readTree(response.body()).size()).isEqualTo(1);
        assertThat(error.size()).isEqualTo(3); // exactly {"error":{"type","message","budget_id"}}
    }

    private void assertNothingForwarded() throws InterruptedException {
        assertThat(OPENAI.takeRequest(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void anExceededEnforcedProjectBudgetBlocksBeforeForwarding() throws Exception {
        UUID budget = exceededBudget(null, true);
        long eventsBefore = events().size();

        HttpResponse<byte[]> response = rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey);

        assertBlocked(response, budget);
        assertNothingForwarded();
        Thread.sleep(1500);
        assertThat(events()).hasSize((int) eventsBefore); // nothing recorded: no call was made
        // Every path of the project is covered, recorded or not.
        assertBlocked(rawPost("openai", "/embeddings", "{}", "X-Tracker-Key", projectKey), budget);
        assertNothingForwarded();
    }

    @Test
    void anExceededBudgetThatIsNotEnforcedOnlyAlerts() throws Exception {
        exceededBudget(null, false);
        OPENAI.enqueue(jsonResponse(200, fixture("openai/chat-completion.json")));

        HttpResponse<byte[]> response = rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(OPENAI.takeRequest(5, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void anAgentBudgetBlocksThatAgentByHeaderPathAndAliasButNotOthers() throws Exception {
        UUID billing = agent("billing", "header", null);
        UUID budget = exceededBudget(billing, true);
        // An agent merged into billing earlier: its old name is an alias.
        jdbc.update("INSERT INTO agent_alias (project_id, alias, agent_id) VALUES (?, 'old-billing', ?)", projectId, billing);
        tracker.reload();

        assertBlocked(rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey,
                "X-Tracker-Agent", "Billing"), budget); // header names are slugged: Billing -> billing
        assertBlocked(rawPost("openai", "/agent/billing/chat/completions", CHAT, "X-Tracker-Key", projectKey), budget);
        assertBlocked(rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey,
                "X-Tracker-Agent", "old-billing"), budget);
        assertNothingForwarded();

        OPENAI.enqueue(jsonResponse(200, fixture("openai/chat-completion.json")));
        assertThat(rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey,
                "X-Tracker-Agent", "support").statusCode()).isEqualTo(200);
        OPENAI.enqueue(jsonResponse(200, fixture("openai/chat-completion.json")));
        assertThat(rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey).statusCode())
                .isEqualTo(200); // unattributed: not the budgeted agent
    }

    @Test
    void aFingerprintAgentBudgetBlocksTheSameSystemPromptWithoutTheDatabase() throws Exception {
        String withPrompt = "{\"model\":\"gpt-4o\",\"messages\":[{\"role\":\"system\",\"content\":\"You draft refund "
                + "emails.\"},{\"role\":\"user\",\"content\":\"%s\"}]}";
        // First call creates the fingerprint agent (via the batch writer, which also tells the directory).
        OPENAI.enqueue(jsonResponse(200, fixture("openai/chat-completion.json")));
        assertThat(rawPost("openai", "/chat/completions", withPrompt.formatted("one"), "X-Tracker-Key", projectKey)
                .statusCode()).isEqualTo(200);
        OPENAI.takeRequest(5, TimeUnit.SECONDS);
        UUID agentId = Await.until(() -> jdbc.queryForList("SELECT id FROM agent WHERE project_id = ? AND source = "
                + "'fingerprint'", UUID.class, projectId), l -> !l.isEmpty(), Duration.ofSeconds(15)).get(0);
        UUID budget = exceededBudget(agentId, true);

        assertBlocked(rawPost("openai", "/chat/completions", withPrompt.formatted("a different question"),
                "X-Tracker-Key", projectKey), budget);
        assertNothingForwarded();

        OPENAI.enqueue(jsonResponse(200, fixture("openai/chat-completion.json")));
        String otherPrompt = "{\"model\":\"gpt-4o\",\"messages\":[{\"role\":\"system\",\"content\":\"You summarise "
                + "tickets.\"},{\"role\":\"user\",\"content\":\"x\"}]}";
        assertThat(rawPost("openai", "/chat/completions", otherPrompt, "X-Tracker-Key", projectKey).statusCode())
                .isEqualTo(200);
    }

    @Test
    void raisingTheLimitLiftsTheBlockAfterTheReload() throws Exception {
        UUID budget = exceededBudget(null, true);
        assertBlocked(rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey), budget);

        jdbc.update("UPDATE budget SET limit_usd = 5.00 WHERE id = ?", budget);
        tracker.reload(); // the API's budget endpoints do this on every change
        OPENAI.enqueue(jsonResponse(200, fixture("openai/chat-completion.json")));
        assertThat(rawPost("openai", "/chat/completions", CHAT, "X-Tracker-Key", projectKey).statusCode()).isEqualTo(200);
    }
}
