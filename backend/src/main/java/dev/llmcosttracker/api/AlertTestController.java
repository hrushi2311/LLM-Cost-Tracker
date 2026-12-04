package dev.llmcosttracker.api;

import dev.llmcosttracker.budget.AlertNotifier;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * {@code POST /api/alerts/test}: sends one sample alert to {@code TRACKER_ALERTS_WEBHOOK_URL} and reports the result
 * (one attempt, no retries, so the answer is quick). Nothing is written to the database.
 */
@RestController
public class AlertTestController {

    public record TestResponse(boolean delivered, Integer status, String error) {}

    private final AlertNotifier notifier;
    private final Clock clock;

    public AlertTestController(AlertNotifier notifier, Clock clock) {
        this.notifier = notifier;
        this.clock = clock;
    }

    @PostMapping(path = "/api/alerts/test", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<TestResponse> sendTest() {
        if (!notifier.webhookConfigured()) {
            return Mono.error(new ApiException(HttpStatus.BAD_REQUEST, "webhook_not_configured",
                    "Set TRACKER_ALERTS_WEBHOOK_URL to send alerts to a webhook"));
        }
        AlertNotifier.Payload sample = new AlertNotifier.Payload(
                ":white_check_mark: Test alert from LLM Cost Tracker. Budget alerts will arrive here.",
                "example-project", "example-agent", "month", LocalDate.ofInstant(clock.instant(), java.time.ZoneOffset.UTC)
                        .withDayOfMonth(1), "100.00", "80.00", "test", null);
        return notifier.sendTest(sample).map(r -> new TestResponse(r.delivered(), r.status(), r.error()));
    }
}
