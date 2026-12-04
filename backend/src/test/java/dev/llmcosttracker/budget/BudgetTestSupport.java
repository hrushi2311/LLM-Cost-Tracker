package dev.llmcosttracker.budget;

import dev.llmcosttracker.api.ApiTestBase;
import dev.llmcosttracker.attribution.AgentRef;
import dev.llmcosttracker.ingest.BatchWriter;
import dev.llmcosttracker.ingest.UsageEvent;
import dev.llmcosttracker.provider.Usage;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/**
 * Helpers for budget tests: events go through the real {@link BatchWriter} (insert, then budget spend and alerts),
 * priced at exactly $1.00 per 10 input tokens so every figure is easy to follow.
 */
abstract class BudgetTestSupport extends ApiTestBase {

    @Autowired
    protected BatchWriter writer;

    @Autowired
    protected BudgetTracker tracker;

    protected UUID projectId;

    @BeforeEach
    void projectAndPrice() {
        projectId = project("budgets");
        // $100,000 per million input tokens = $0.10 per token: 10 tokens cost $1.00.
        jdbc.update("INSERT INTO model_price (provider, model, effective_from, input_per_mtok, output_per_mtok) "
                + "VALUES ('openai', 'test-model', DATE '2020-01-01', 100000, 0)");
    }

    /** One call by agent {@code agent} (header source) costing {@code dollars} (a multiple of $0.10). */
    protected UsageEvent call(String agent, double dollars, Instant at) {
        int tokens = (int) Math.round(dollars * 10);
        return new UsageEvent(projectId, AgentRef.header(agent), null, Map.of(), "openai", "chat.completions",
                "test-model", new Usage("test-model", tokens, 0, 0, 0, 0), false, false, 200, 100, at);
    }

    protected void write(UsageEvent... events) {
        writer.write(List.of(events));
    }

    /** Creates a budget through the API (which reloads the tracker) and returns its id. */
    protected UUID budget(String agentName, String period, String limit, int alertPct, boolean enforce) {
        UUID agentId = null;
        if (agentName != null) {
            agentId = jdbc.query("SELECT id FROM agent WHERE project_id = ? AND name = ?",
                    (rs, i) -> rs.getObject(1, UUID.class), projectId, agentName).stream().findFirst()
                    .orElseGet(() -> agent(projectId, agentName, "header"));
        }
        Map<String, Object> body = new java.util.HashMap<>(Map.of("period", period, "limitUsd", limit,
                "alertPct", alertPct, "enforce", enforce));
        if (agentId != null) {
            body.put("agentId", agentId.toString());
        }
        Map<?, ?> created = post("/api/projects/{p}/budgets", projectId).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class).returnResult().getResponseBody();
        return UUID.fromString((String) created.get("id"));
    }

    protected List<String> alertKinds(UUID budgetId) {
        return jdbc.queryForList("SELECT kind || '@' || period_start FROM alert_event WHERE budget_id = ? ORDER BY id",
                String.class, budgetId);
    }
}
