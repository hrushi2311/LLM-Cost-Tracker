package dev.llmcosttracker.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;

import dev.llmcosttracker.attribution.AgentRef;
import dev.llmcosttracker.ingest.BatchWriter;
import dev.llmcosttracker.ingest.UsageEvent;
import dev.llmcosttracker.pricing.PriceRecompute;
import dev.llmcosttracker.provider.Usage;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** Price list (with unpriced models), adding a price, and the background recompute with its progress. */
class PricesApiTest extends ApiTestBase {

    @Autowired
    BatchWriter writer;

    private static Map<String, Object> price(String provider, String model, String from, Object in, Object out) {
        Map<String, Object> m = new HashMap<>();
        m.put("provider", provider);
        m.put("model", model);
        m.put("effectiveFrom", from);
        m.put("inputPerMtok", in);
        m.put("outputPerMtok", out);
        return m;
    }

    /** Starts a recompute (202) and polls GET until it is no longer running; returns the final progress. */
    private Map<?, ?> recompute(String query) {
        Map<?, ?> started = post("/api/prices/recompute" + query).exchange()
                .expectStatus().isAccepted()
                .expectBody(Map.class).returnResult().getResponseBody();
        assertThat(started.get("state")).isEqualTo("running");
        return awaitRecompute();
    }

    /** A recompute left running by a failed test must not leak into the next one. */
    @org.junit.jupiter.api.AfterEach
    void noRecomputeLeftRunning() {
        awaitRecompute();
    }

    private Map<?, ?> awaitRecompute() {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (true) {
            Map<?, ?> p = get("/api/prices/recompute").exchange()
                    .expectStatus().isOk()
                    .expectBody(Map.class).returnResult().getResponseBody();
            if (!"running".equals(p.get("state"))) {
                return p;
            }
            assertThat(System.nanoTime()).as("recompute finished in time").isLessThan(deadline);
            sleep(50);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static long num(Map<?, ?> m, String key) {
        return ((Number) m.get(key)).longValue();
    }

    @Test
    void addingAPriceAndRecomputingFillsUnpricedEvents() {
        UUID p = project("p");
        UUID a = agent(p, "a", "header");
        Instant at = Instant.parse("2026-11-19T10:00:00Z");
        event(p, a, null, "openai", "new-model-2026-11-01", 1_000_000, 100_000, 0, null, 200, false, 10, at);
        event(p, a, null, "openai", "new-model-2026-11-01", 500_000, 0, 0, null, 200, false, 10, at);
        event(p, a, null, "anthropic", "other-model", 10, 10, 0, null, 200, false, 10, at);

        get("/api/prices").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.prices").value(hasSize(0))
                .jsonPath("$.unpriced").value(hasSize(2))
                .jsonPath("$.unpriced[0].model").isEqualTo("new-model-2026-11-01")
                .jsonPath("$.unpriced[0].events").isEqualTo(2)
                .jsonPath("$.unpriced[0].firstSeen").isEqualTo("2026-11-19")
                .jsonPath("$.unpriced[0].lastSeen").isEqualTo("2026-11-19T10:00:00Z");

        Map<String, Object> body = price("openai", "new-model", "2026-11-01", "1.5", "6.000001");
        body.put("cacheReadPerMtok", "0.75");
        post("/api/prices").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.source").isEqualTo("user")
                .jsonPath("$.inputPerMtok").isEqualTo("1.500000")
                .jsonPath("$.outputPerMtok").isEqualTo("6.000001")
                .jsonPath("$.cacheWritePerMtok").doesNotExist();

        // The dated snapshot matches the "new-model" row.
        Map<?, ?> done = recompute("");
        assertThat(done.get("state")).isEqualTo("done");
        assertThat(num(done, "total")).isEqualTo(3);
        assertThat(num(done, "examined")).isEqualTo(3);
        assertThat(num(done, "updated")).isEqualTo(2);
        assertThat(num(done, "stillUnpriced")).isEqualTo(1);
        assertThat(done.get("finishedAt")).isNotNull();
        List<BigDecimal> costs = jdbc.queryForList(
                "SELECT cost_usd FROM usage_event WHERE model = 'new-model-2026-11-01' ORDER BY input_tokens",
                BigDecimal.class);
        // 0.5M × 1.5 = 0.75 ; 1M × 1.5 + 0.1M × 6.000001 = 1.5 + 0.6000001
        assertThat(costs.get(0)).isEqualByComparingTo("0.75");
        assertThat(costs.get(1)).isEqualByComparingTo("2.1000001");

        get("/api/prices").exchange().expectBody()
                .jsonPath("$.prices").value(hasSize(1))
                .jsonPath("$.unpriced").value(hasSize(1))
                .jsonPath("$.unpriced[0].model").isEqualTo("other-model");
    }

    /**
     * Milestone 8 acceptance: an unpriced model shows in Settings (the unpriced list), and adding its price from the
     * date it was first seen, then recomputing, fills in the costs of its old events. Past costs of other models
     * stay as they were.
     */
    @Test
    void unpricedModelShowsAndAddingItsPriceThenRecomputingFillsTheOldEvents() {
        UUID p = project("acceptance");
        UUID a = agent(p, "a", "header");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant old = now.minus(Duration.ofDays(40));
        event(p, a, null, "anthropic", "claude-future-1", 1_000, 2_000, 0, null, 200, false, 10, old);
        event(p, a, null, "anthropic", "claude-future-1", 3_000, 0, 0, null, 200, false, 10, now.minus(Duration.ofDays(3)));
        event(p, a, null, "openai", "gpt-4o", 1_000, 0, 0, "0.12345678", 200, false, 10, old); // already priced

        Map<?, ?> list = get("/api/prices").exchange().expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody();
        List<?> unpriced = (List<?>) list.get("unpriced");
        assertThat(unpriced).hasSize(1);
        Map<?, ?> model = (Map<?, ?>) unpriced.get(0);
        assertThat(model.get("model")).isEqualTo("claude-future-1");
        assertThat(model.get("events")).isEqualTo(2);
        String firstSeen = (String) model.get("firstSeen");
        assertThat(firstSeen).isEqualTo(old.atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString());

        // What Settings' one-click "Add price" sends: the model, prefilled from the date it was first seen.
        Map<String, Object> body = price("anthropic", "claude-future-1", firstSeen, "3", "15");
        body.put("cacheReadPerMtok", "0.3");
        body.put("cacheWritePerMtok", "3.75");
        post("/api/prices").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
                .expectStatus().isCreated();

        Map<?, ?> done = recompute("");
        assertThat(done.get("state")).isEqualTo("done");
        assertThat(num(done, "updated")).isEqualTo(2);
        assertThat(num(done, "stillUnpriced")).isZero();

        assertThat(jdbc.queryForList("SELECT cost_usd FROM usage_event WHERE model = 'claude-future-1' "
                + "ORDER BY created_at", BigDecimal.class))
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("0.033"), new BigDecimal("0.009")); // 1k×3+2k×15 ; 3k×3 (per M)
        assertThat(jdbc.queryForObject("SELECT cost_usd FROM usage_event WHERE model = 'gpt-4o'", BigDecimal.class))
                .isEqualByComparingTo("0.12345678");
        get("/api/prices").exchange().expectBody().jsonPath("$.unpriced").value(hasSize(0));
        get("/api/projects/{p}/models?from=" + old.minus(Duration.ofDays(1)), p).exchange().expectBody()
                .jsonPath("$.models[?(@.model == 'claude-future-1')].unpriced").isEqualTo(List.of(false));
    }

    /**
     * Recompute runs while traffic flows: a thread keeps writing events through the real batch writer the whole
     * time, priced and unpriced. The recompute walks the 12,001 events that existed when it started (three batches
     * of up to 5,000), ends although unpriced events keep arriving, and every event of the newly priced model ends
     * up priced: old ones by the recompute, new ones by the writer.
     */
    @Test
    void recomputeIsSafeWhileTrafficFlows() throws Exception {
        UUID p = project("busy");
        UUID a = agent(p, "a", "header");
        jdbc.update("""
                INSERT INTO usage_event (project_id, agent_id, provider, endpoint, model, input_tokens, status_code,
                                         latency_ms, created_at)
                SELECT ?, ?, 'openai', 'chat.completions', 'busy-model', 1000, 200, 5,
                       now() - interval '2 days' + n * interval '1 second'
                FROM generate_series(1, 12001) AS n
                """, p, a);
        assertThat(PriceRecompute.BATCH).isEqualTo(5_000);
        post("/api/prices").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(price("openai", "busy-model", "2020-01-01", "1", "1")).exchange()
                .expectStatus().isCreated();

        AtomicBoolean traffic = new AtomicBoolean(true);
        AtomicInteger written = new AtomicInteger();
        Thread client = new Thread(() -> {
            while (traffic.get()) {
                List<UsageEvent> batch = new ArrayList<>();
                for (String m : List.of("busy-model", "never-priced")) {
                    batch.add(new UsageEvent(p, AgentRef.header("live"), null, Map.of(), "openai",
                            "chat.completions", m, new Usage(m, 1000, 0, 0, 0, 0), false, false, 200, 5,
                            Instant.now()));
                }
                writer.write(batch);
                written.addAndGet(batch.size());
                sleep(2); // steady traffic: hundreds of calls per second, like a busy app
            }
        });
        client.start();
        try {
            while (written.get() < 20) {
                sleep(5); // traffic is flowing before the recompute starts
            }
            post("/api/prices/recompute").exchange().expectStatus().isAccepted();
            post("/api/prices/recompute").exchange() // one at a time
                    .expectStatus().isEqualTo(409)
                    .expectBody().jsonPath("$.error.code").isEqualTo("conflict");
            Map<?, ?> done = awaitRecompute();
            int duringRecompute = written.get();
            sleep(100);
            assertThat(written.get()).as("traffic kept flowing").isGreaterThan(duringRecompute);

            assertThat(done.get("state")).isEqualTo("done");
            // Events present at the start: the 12,001 old ones, plus the live unpriced ones written before it.
            assertThat(num(done, "total")).isEqualTo(num(done, "examined")).isGreaterThanOrEqualTo(12_001);
            assertThat(num(done, "updated")).isEqualTo(12_001);
            assertThat(num(done, "stillUnpriced")).isEqualTo(num(done, "total") - 12_001);
        } finally {
            traffic.set(false);
            client.join(10_000);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM usage_event WHERE model = 'busy-model' "
                + "AND cost_usd IS NULL", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM usage_event WHERE model = 'busy-model' "
                + "AND cost_usd <> 0.001", Long.class)).isZero(); // 1,000 tokens × $1 per M
    }

    @Test
    void progressIsIdleBeforeAnyRecompute() {
        // The recompute service is a singleton shared by the test classes in this context, so only check the shape.
        Map<?, ?> p = get("/api/prices/recompute").exchange().expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody();
        assertThat(p.get("state")).isIn("idle", "done");
        assertThat(p.keySet().stream().map(String::valueOf).toList()).contains("total", "examined", "updated", "stillUnpriced");
    }

    @Test
    void recomputeAllRepricesEveryEventInTheRange() {
        UUID p = project("p");
        UUID a = agent(p, "a", "header");
        jdbc.update("INSERT INTO model_price (provider, model, effective_from, input_per_mtok, output_per_mtok) "
                + "VALUES ('openai', 'gpt-4o', DATE '2026-01-01', 1, 1)");
        event(p, a, null, "openai", "gpt-4o", 1_000_000, 0, 0, "9.99", 200, false, 10,
                Instant.parse("2026-11-19T10:00:00Z")); // priced wrongly
        event(p, a, null, "openai", "gpt-4o", 1_000_000, 0, 0, "9.99", 200, false, 10,
                Instant.parse("2026-10-01T10:00:00Z")); // outside the range: untouched

        Map<?, ?> done = recompute("?all=true&from=2026-11-01&to=2026-11-20");
        assertThat(done.get("all")).isEqualTo(true);
        assertThat(num(done, "examined")).isEqualTo(1);
        assertThat(num(done, "updated")).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT cost_usd FROM usage_event ORDER BY created_at", BigDecimal.class))
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("9.99"), new BigDecimal("1"));
    }

    @Test
    void addValidation() {
        List<Map<String, Object>> bad = List.of(
                price("gemini", "m", "2026-11-01", "1", "1"),          // not a configured provider
                price("openai", "", "2026-11-01", "1", "1"),
                price("openai", "has space", "2026-11-01", "1", "1"),
                price("openai", "m", null, "1", "1"),
                price("openai", "m", "2026-11-01", "-1", "1"),
                price("openai", "m", "2026-11-01", "1", null),
                price("openai", "m", "2026-11-01", "1.0000001", "1"),
                price("openai", "m", "2026-11-01", "1000000", "1"));
        for (Map<String, Object> b : bad) {
            post("/api/prices").contentType(MediaType.APPLICATION_JSON).bodyValue(b).exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.error.code").isEqualTo("validation_error");
        }
        post("/api/prices").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(price("openai", "m", "11/01/2026", "1", "1")).exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.message").isEqualTo("Invalid value for 'effectiveFrom'");
        Map<String, Object> extra = price("openai", "m", "2026-11-01", "1", "1");
        extra.put("source", "seed");
        post("/api/prices").contentType(MediaType.APPLICATION_JSON).bodyValue(extra).exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.message").isEqualTo("Unknown field 'source'");

        post("/api/prices").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(price("openai", "m", "2026-11-01", "1", "1")).exchange().expectStatus().isCreated();
        post("/api/prices").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(price("openai", "m", "2026-11-01", "2", "2")).exchange()
                .expectStatus().isEqualTo(409);
        post("/api/prices/recompute?all=true&from=2026-11-02&to=2026-11-01").exchange()
                .expectStatus().isBadRequest();
        post("/api/prices/recompute?all=maybe").exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.code").isEqualTo("invalid_request");
    }
}
