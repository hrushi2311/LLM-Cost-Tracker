package dev.llmcosttracker.budget;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Milestone 7 acceptance: crossing 80 % and 100 % fires exactly one alert each, also when concurrent batches cross
 * together; the webhook gets the Slack-compatible JSON, retries 3 times with backoff, never blocks the writer, and
 * can be tested from the API.
 */
@ExtendWith(OutputCaptureExtension.class)
class BudgetAlertsIntegrationTest extends BudgetTestSupport {

    static final ObjectMapper JSON = new ObjectMapper();
    /** Plays the Slack webhook. The path holds a "secret", which must never be logged. */
    static final MockWebServer WEBHOOK = new MockWebServer();
    static final String SECRET_PATH = "/services/T000/B000/SECRET-TOKEN-xyz";
    /** Responses the webhook gives, in order; 200 once the list is empty. */
    static final ConcurrentLinkedQueue<MockResponse> SCRIPT = new ConcurrentLinkedQueue<>();
    static final ConcurrentLinkedQueue<RecordedRequest> RECEIVED = new ConcurrentLinkedQueue<>();

    static {
        WEBHOOK.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                RECEIVED.add(request);
                MockResponse next = SCRIPT.poll();
                return next != null ? next : new MockResponse().setResponseCode(200).setBody("ok");
            }
        });
        try {
            WEBHOOK.start();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void webhook(DynamicPropertyRegistry registry) {
        registry.add("tracker.alerts-webhook-url", () -> WEBHOOK.url(SECRET_PATH).toString());
        registry.add("tracker.alerts-webhook-backoff", () -> "100ms");
    }

    @Override
    protected Instant testNow() {
        return Instant.parse("2026-11-20T06:30:00Z"); // 12:00 in Kolkata
    }

    static final Instant AT = Instant.parse("2026-11-20T06:00:00Z");

    @BeforeEach
    void resetWebhook() {
        SCRIPT.clear();
        RECEIVED.clear();
    }

    /** Let this test's retries finish (no new webhook request for 1.5 s) so they cannot use the next test's script. */
    @org.junit.jupiter.api.AfterEach
    void waitForQuietWebhook() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        int seen = -1;
        while (seen != WEBHOOK.getRequestCount() && System.nanoTime() < deadline) {
            seen = WEBHOOK.getRequestCount();
            Thread.sleep(1500);
        }
    }

    /**
     * Webhook bodies for this test's project (deliveries are asynchronous, so a retry from an earlier test may still
     * arrive; those belong to other projects), waiting for {@code expected} of them, in arrival order.
     */
    private List<JsonNode> webhookBodies(int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        List<JsonNode> mine = mine();
        while (mine.size() < expected && System.nanoTime() < deadline) {
            Thread.sleep(50);
            mine = mine();
        }
        Thread.sleep(500); // and nothing more arrives
        return mine();
    }

    private final java.util.Map<RecordedRequest, JsonNode> parsed = new java.util.concurrent.ConcurrentHashMap<>();

    private List<JsonNode> mine() throws Exception {
        List<JsonNode> bodies = new ArrayList<>();
        for (RecordedRequest r : RECEIVED) {
            JsonNode body = parsed.computeIfAbsent(r, x -> {
                try {
                    return JSON.readTree(x.getBody().readUtf8());
                } catch (java.io.IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            String kind = body.path("kind").asText();
            if (kind.equals("test") || "budgets".equals(body.path("project").asText()) && isOurs(body)) {
                bodies.add(body);
            }
        }
        return bodies;
    }

    private boolean isOurs(JsonNode body) {
        String budgetId = body.path("budget_id").asText("");
        return !budgetId.isEmpty() && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM budget WHERE id = ?::uuid AND project_id = ?)", Boolean.class,
                budgetId, projectId));
    }

    @Test
    void crossingEightyAndHundredPercentFiresExactlyOneAlertEach() throws Exception {
        UUID budget = budget(null, "month", "10.00", 80, false);

        for (int i = 0; i < 7; i++) {
            write(call("worker", 1.00, AT)); // $7: 70 %, nothing yet
        }
        assertThat(alertKinds(budget)).isEmpty();
        write(call("worker", 1.00, AT)); // $8: 80 %
        assertThat(alertKinds(budget)).containsExactly("threshold@2026-11-01");
        write(call("worker", 1.00, AT)); // $9: still 90 %, no second threshold alert
        write(call("worker", 1.00, AT)); // $10: 100 %
        write(call("worker", 5.00, AT), call("worker", 5.00, AT)); // $20: far over, nothing new
        assertThat(alertKinds(budget)).containsExactly("threshold@2026-11-01", "exceeded@2026-11-01");
        assertThat(tracker.spent(budget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("20"));

        List<JsonNode> sent = webhookBodies(2);
        assertThat(sent).hasSize(2);
        // Each alert is its own asynchronous POST, so they may arrive in either order: look them up by kind.
        assertThat(sent).extracting(n -> n.get("kind").asText()).containsExactlyInAnyOrder("threshold", "exceeded");
        JsonNode threshold = sent.stream().filter(n -> n.get("kind").asText().equals("threshold")).findFirst().orElseThrow();
        JsonNode exceeded = sent.stream().filter(n -> n.get("kind").asText().equals("exceeded")).findFirst().orElseThrow();
        assertThat(threshold.get("kind").asText()).isEqualTo("threshold");
        assertThat(threshold.get("project").asText()).isEqualTo("budgets");
        assertThat(threshold.get("agent").isNull()).isTrue();
        assertThat(threshold.get("period").asText()).isEqualTo("month");
        assertThat(threshold.get("period_start").asText()).isEqualTo("2026-11-01");
        assertThat(threshold.get("limit_usd").asText()).isEqualTo("10.00");
        assertThat(threshold.get("spent_usd").asText()).isEqualTo("8.00");
        assertThat(threshold.get("budget_id").asText()).isEqualTo(budget.toString());
        assertThat(threshold.get("text").asText()).contains("passed 80% of its $10.00 monthly budget");
        assertThat(exceeded.get("text").asText()).contains("exceeded its $10.00 monthly budget");
        assertThat(RECEIVED.peek().getHeader("Content-Type")).startsWith("application/json");
    }

    @Test
    void concurrentBatchesCrossingTogetherStillFireOnce() throws Exception {
        UUID projectBudget = budget(null, "month", "10.00", 80, false);
        UUID agentBudget = budget("worker", "day", "5.00", 50, false);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                done.add(pool.submit(() -> {
                    go.await();
                    write(call("worker", 1.00, AT)); // each batch alone is 10 % of the project budget
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : done) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM usage_event WHERE project_id = ?", Long.class, projectId))
                .isEqualTo(threads);
        assertThat(alertKinds(projectBudget)).containsExactly("threshold@2026-11-01", "exceeded@2026-11-01");
        assertThat(alertKinds(agentBudget)).containsExactly("threshold@2026-11-20", "exceeded@2026-11-20");
        assertThat(tracker.spent(projectBudget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("16"));
        assertThat(webhookBodies(4)).hasSize(4); // one delivery per alert, never two
    }

    @Test
    void aFailingWebhookIsRetriedWithBackoffUntilItAnswers() throws Exception {
        SCRIPT.add(new MockResponse().setResponseCode(500));
        SCRIPT.add(new MockResponse().setResponseCode(503));
        budget(null, "month", "1.00", 100, false);

        write(call("worker", 1.00, AT)); // threshold and exceeded at once (alert at 100 %)

        List<JsonNode> sent = webhookBodies(4);
        // Two alerts; the first delivery attempts got 500 and 503 and were retried.
        assertThat(sent).hasSize(4);
        assertThat(sent.stream().map(b -> b.get("kind").asText()).distinct()).containsExactlyInAnyOrder("threshold", "exceeded");
    }

    @Test
    void aWebhookThatKeepsFailingIsGivenUpAfterThreeRetriesAndLoggedWithoutItsSecret(CapturedOutput output)
            throws Exception {
        budget(null, "month", "1.00", 100, false);
        for (int i = 0; i < 8; i++) {
            SCRIPT.add(new MockResponse().setResponseCode(500)); // two alerts, each 1 try + 3 retries
        }

        write(call("worker", 1.00, AT));

        assertThat(webhookBodies(8)).hasSize(8);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!output.getAll().contains("failed after 4 attempts") && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(output.getAll()).contains("Alert webhook to " + WEBHOOK.getHostName() + " failed after 4 attempts: HTTP 500")
                .contains("Budget alert: :warning: Project budgets exceeded its $1.00 monthly budget")
                .doesNotContain("SECRET-TOKEN");
    }

    @Test
    void aSlowWebhookNeverHoldsUpTheBatchWriter() throws Exception {
        SCRIPT.add(new MockResponse().setResponseCode(200).setHeadersDelay(5, TimeUnit.SECONDS));
        budget(null, "month", "1.00", 100, false);

        long started = System.nanoTime();
        write(call("worker", 1.00, AT));
        long tookMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(tookMs).as("batch write with a 5 s webhook pending").isLessThan(2_000);
        assertThat(alertKinds(jdbc.queryForObject("SELECT id FROM budget WHERE project_id = ?", UUID.class, projectId)))
                .hasSize(2);
        assertThat(webhookBodies(2)).hasSize(2); // both still delivered, in the background
    }

    @Test
    void sendTestAlertEndpointPostsASampleAndReportsTheOutcome() throws Exception {
        post("/api/alerts/test").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.delivered").isEqualTo(true)
                .jsonPath("$.status").isEqualTo(200);
        JsonNode body = webhookBodies(1).get(0);
        assertThat(body.get("kind").asText()).isEqualTo("test");
        assertThat(body.get("text").asText()).startsWith(":white_check_mark: Test alert");

        RECEIVED.clear();
        SCRIPT.add(new MockResponse().setResponseCode(404));
        post("/api/alerts/test").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.delivered").isEqualTo(false)
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.error").isEqualTo("HTTP 404");
        assertThat(webhookBodies(1)).hasSize(1); // a test is one attempt, no retries

        web.post().uri("/api/alerts/test").cookie("tracker_session", sessionCookie).exchange()
                .expectStatus().isForbidden(); // state-changing: needs the CSRF token
    }

    @Test
    void alertsAppearInTheApiWithTheirBudgetDetails() {
        UUID budget = budget("worker", "month", "2.00", 50, true);
        write(call("worker", 1.50, AT));

        get("/api/projects/{p}/alerts", projectId).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].budgetId").isEqualTo(budget.toString())
                .jsonPath("$[0].kind").isEqualTo("threshold")
                .jsonPath("$[0].agentName").isEqualTo("worker")
                .jsonPath("$[0].alertPct").isEqualTo(50)
                .jsonPath("$[0].enforce").isEqualTo(true)
                .jsonPath("$[0].spentUsd").isEqualTo("1.50")
                .jsonPath("$[0].periodStart").isEqualTo("2026-11-01");
    }
}
