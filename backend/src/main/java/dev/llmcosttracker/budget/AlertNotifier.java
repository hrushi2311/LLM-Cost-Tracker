package dev.llmcosttracker.budget;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.llmcosttracker.config.TrackerProperties;
import io.netty.channel.ChannelOption;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.util.retry.Retry;

/**
 * Delivers budget alerts: an application log line, and, if {@code TRACKER_ALERTS_WEBHOOK_URL} is set, a JSON POST
 * with a Slack-compatible {@code text} field plus the alert's details.
 *
 * <p>The webhook call is fire-and-forget on Reactor Netty: {@link #deliver} returns at once, so a slow or failing
 * webhook never holds up the batch writer. Failures are retried 3 times with exponential backoff (1 s, 2 s, 4 s, with
 * jitter), then logged. The webhook URL is never logged in full, because it usually carries a secret in its path.
 */
@Component
public class AlertNotifier {

    private static final Logger log = LoggerFactory.getLogger(AlertNotifier.class);
    static final int RETRIES = 3;
    static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** The webhook body. Field names follow SPEC.md; {@code text} is what Slack displays. */
    public record Payload(
            String text,
            String project,
            String agent,
            String period,
            @JsonProperty("period_start") LocalDate periodStart,
            @JsonProperty("limit_usd") String limitUsd,
            @JsonProperty("spent_usd") String spentUsd,
            String kind,
            @JsonProperty("budget_id") UUID budgetId) {}

    /** Outcome of a test delivery. */
    public record TestResult(boolean delivered, Integer status, String error) {}

    private final URI webhook;
    private final WebClient client;
    private final Duration backoff;

    public AlertNotifier(TrackerProperties props, WebClient.Builder builder,
            @Value("${tracker.alerts-webhook-backoff:1s}") Duration backoff) {
        this.webhook = props.alertsWebhookUrl();
        this.backoff = backoff;
        if (webhook != null) {
            // Spring and Reactor Netty log request URLs at DEBUG; a webhook's path (and query) is its secret.
            dev.llmcosttracker.config.RedactingMessageConverter.registerSecret(webhook.getRawPath());
            dev.llmcosttracker.config.RedactingMessageConverter.registerSecret(webhook.getRawQuery());
        }
        HttpClient http = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) TIMEOUT.toMillis())
                .responseTimeout(TIMEOUT);
        this.client = builder.clone().clientConnector(new ReactorClientHttpConnector(http)).build();
    }

    public boolean webhookConfigured() {
        return webhook != null;
    }

    /** Logs the alert and starts the webhook delivery in the background. Never blocks, never throws. */
    public void deliver(Payload alert) {
        log.warn("Budget alert: {}", alert.text());
        if (webhook == null) {
            return;
        }
        post(alert)
                .retryWhen(Retry.backoff(RETRIES, backoff).maxBackoff(Duration.ofSeconds(30)))
                .subscribe(
                        ok -> log.info("Alert webhook delivered to {} ({} {})", host(), alert.kind(), alert.budgetId()),
                        e -> log.warn("Alert webhook to {} failed after {} attempts: {}", host(), RETRIES + 1,
                                describe(e)));
    }

    /** One attempt, awaited by the caller (the "send test alert" endpoint), with the outcome. */
    public Mono<TestResult> sendTest(Payload sample) {
        if (webhook == null) {
            return Mono.just(new TestResult(false, null, "TRACKER_ALERTS_WEBHOOK_URL is not set"));
        }
        return post(sample)
                .map(status -> new TestResult(true, status, null))
                .onErrorResume(e -> Mono.just(new TestResult(false,
                        e instanceof WebClientResponseException w ? w.getStatusCode().value() : null, describe(e))));
    }

    private Mono<Integer> post(Payload payload) {
        return client.post().uri(webhook)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(payload)
                .retrieve()
                .toBodilessEntity()
                .timeout(TIMEOUT.plusSeconds(1))
                .map(r -> r.getStatusCode().value());
    }

    private String host() {
        return webhook.getHost();
    }

    private static String describe(Throwable e) {
        Throwable t = reactor.core.Exceptions.unwrap(e);
        if (reactor.core.Exceptions.isRetryExhausted(t) && t.getCause() != null) {
            t = t.getCause();
        }
        if (t instanceof WebClientResponseException w) {
            return "HTTP " + w.getStatusCode().value(); // not the body or URL: either may echo the secret
        }
        return t.getClass().getSimpleName();
    }
}
