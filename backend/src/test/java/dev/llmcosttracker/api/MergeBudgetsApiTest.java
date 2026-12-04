package dev.llmcosttracker.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * Merging agents keeps budgets: the merged agent's budget moves to the target when the target has none for that
 * period; otherwise the target's is kept and the merged one is dropped, and the response says which.
 */
class MergeBudgetsApiTest extends ApiTestBase {

    private UUID budget(UUID projectId, UUID agentId, String period, String limit) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO budget (id, project_id, agent_id, period, limit_usd, alert_pct, enforce) "
                + "VALUES (?, ?, ?, ?, ?::numeric, 75, true)", id, projectId, agentId, period, limit);
        return id;
    }

    @Test
    void aBudgetMovesToATargetThatHasNone() {
        UUID p = project("p");
        UUID from = agent(p, "agent-ffff", "fingerprint");
        UUID into = agent(p, "email-agent", "header");
        UUID monthly = budget(p, from, "month", "150.00");
        jdbc.update("INSERT INTO alert_event (budget_id, period_start, kind, spent_usd) VALUES (?, DATE '2026-11-01', "
                + "'threshold', 120)", monthly);

        post("/api/agents/{id}/merge", from).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("intoAgentId", into.toString())).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(into.toString())
                .jsonPath("$.movedBudgets").value(hasSize(1))
                .jsonPath("$.movedBudgets[0].id").isEqualTo(monthly.toString())
                .jsonPath("$.movedBudgets[0].period").isEqualTo("month")
                .jsonPath("$.movedBudgets[0].limitUsd").isEqualTo("150.00")
                .jsonPath("$.movedBudgets[0].alertPct").isEqualTo(75)
                .jsonPath("$.movedBudgets[0].enforce").isEqualTo(true)
                .jsonPath("$.droppedBudgets").value(hasSize(0));

        assertThat(jdbc.queryForObject("SELECT agent_id FROM budget WHERE id = ?", UUID.class, monthly)).isEqualTo(into);
        // The alert history stays with the budget.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM alert_event WHERE budget_id = ?", Long.class, monthly))
                .isEqualTo(1);
    }

    @Test
    void theTargetKeepsItsOwnBudgetAndTheMergedOneIsReportedAsDropped() {
        UUID p = project("p");
        UUID from = agent(p, "old-agent", "header");
        UUID into = agent(p, "new-agent", "header");
        UUID fromMonthly = budget(p, from, "month", "150.00");
        UUID fromDaily = budget(p, from, "day", "10.00");
        UUID intoMonthly = budget(p, into, "month", "300.00");

        post("/api/agents/{id}/merge", from).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("intoAgentId", into.toString())).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.movedBudgets").value(hasSize(1))
                .jsonPath("$.movedBudgets[0].id").isEqualTo(fromDaily.toString())
                .jsonPath("$.droppedBudgets").value(hasSize(1))
                .jsonPath("$.droppedBudgets[0].id").isEqualTo(fromMonthly.toString())
                .jsonPath("$.droppedBudgets[0].period").isEqualTo("month")
                .jsonPath("$.droppedBudgets[0].limitUsd").isEqualTo("150.00");

        assertThat(jdbc.queryForList("SELECT id FROM budget WHERE project_id = ? ORDER BY period", UUID.class, p))
                .containsExactly(fromDaily, intoMonthly);
        assertThat(jdbc.queryForObject("SELECT limit_usd FROM budget WHERE id = ?", java.math.BigDecimal.class, intoMonthly))
                .isEqualByComparingTo("300.00");
        assertThat(jdbc.queryForObject("SELECT agent_id FROM budget WHERE id = ?", UUID.class, fromDaily)).isEqualTo(into);
    }

    @Test
    void anAgentWithoutBudgetsMergesAsBefore() {
        UUID p = project("p");
        UUID from = agent(p, "a", "header");
        UUID into = agent(p, "b", "header");

        post("/api/agents/{id}/merge", from).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("intoAgentId", into.toString())).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.movedBudgets").value(hasSize(0))
                .jsonPath("$.droppedBudgets").value(hasSize(0));
    }
}
