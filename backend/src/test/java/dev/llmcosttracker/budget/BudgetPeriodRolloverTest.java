package dev.llmcosttracker.budget;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Budget periods follow TRACKER_TIMEZONE (Asia/Kolkata here, UTC+05:30): a day starts at 18:30 UTC the day before,
 * a month at 18:30 UTC on the previous month's last day. Calls at 23:59 and 00:01 local time land in different
 * periods, in memory, in the database reload, and for enforcement.
 */
class BudgetPeriodRolloverTest extends BudgetTestSupport {

    static final ZoneId KOLKATA = ZoneId.of("Asia/Kolkata");

    /** "2026-11-20 23:59" in Kolkata, as an instant. */
    static Instant local(String dateTime) {
        return java.time.LocalDateTime.parse(dateTime.replace(' ', 'T')).atZone(KOLKATA).toInstant();
    }

    @Override
    protected Instant testNow() {
        return local("2026-11-20 23:58");
    }

    @Test
    void periodsStartAtLocalMidnight() {
        assertThat(local("2026-11-20 23:59")).isEqualTo(Instant.parse("2026-11-20T18:29:00Z"));
        assertThat(BudgetPeriod.containing("day", local("2026-11-20 23:59"), KOLKATA).startDate())
                .isEqualTo(LocalDate.parse("2026-11-20"));
        assertThat(BudgetPeriod.containing("day", local("2026-11-21 00:01"), KOLKATA).startDate())
                .isEqualTo(LocalDate.parse("2026-11-21"));
        assertThat(BudgetPeriod.containing("month", local("2026-11-30 23:59"), KOLKATA).startDate())
                .isEqualTo(LocalDate.parse("2026-11-01"));
        assertThat(BudgetPeriod.containing("month", local("2026-12-01 00:01"), KOLKATA).start())
                .isEqualTo(Instant.parse("2026-11-30T18:30:00Z"));
    }

    @Test
    void dayRollover() {
        UUID budget = budget(null, "day", "10.00", 80, true);

        write(call("worker", 7.00, local("2026-11-20 23:59"))); // 70 % of Nov 20
        clock.set(local("2026-11-21 00:02"));
        write(call("worker", 7.00, local("2026-11-21 00:01"))); // 70 % of Nov 21, a fresh day

        assertThat(alertKinds(budget)).isEmpty(); // $14 in total, but never 80 % within one day
        assertThat(tracker.spent(budget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("7"));

        write(call("worker", 1.00, local("2026-11-21 00:01")));
        assertThat(alertKinds(budget)).containsExactly("threshold@2026-11-21");

        // The database reload agrees: only Nov 21 counts on Nov 21.
        tracker.reload();
        assertThat(tracker.spent(budget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("8"));
    }

    @Test
    void monthRolloverAndALateEventFromTheOldMonth() {
        UUID budget = budget(null, "month", "10.00", 80, false); // created on Nov 20 (API calls need a fresh session)
        clock.set(local("2026-11-30 23:58"));

        write(call("worker", 7.00, local("2026-11-30 23:59")));
        clock.set(local("2026-12-01 00:02"));
        write(call("worker", 7.00, local("2026-12-01 00:01")));
        assertThat(alertKinds(budget)).isEmpty();
        assertThat(tracker.spent(budget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("7"));

        // A late batch carrying another November call no longer counts towards the (now December) period.
        write(call("worker", 2.00, local("2026-11-30 23:59")));
        assertThat(alertKinds(budget)).isEmpty();
        assertThat(tracker.spent(budget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("7"));

        tracker.reload();
        assertThat(tracker.spent(budget)).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("7"));
    }

    @Test
    void enforcementLiftsWhenTheLocalDayEnds() {
        UUID budget = budget(null, "day", "5.00", 80, true);
        write(call("worker", 6.00, local("2026-11-20 23:58")));
        assertThat(tracker.blocking(projectId, null)).hasValueSatisfying(b -> assertThat(b.budget().id()).isEqualTo(budget));

        clock.set(local("2026-11-20 23:59:59"));
        assertThat(tracker.blocking(projectId, null)).isPresent();
        clock.set(local("2026-11-21 00:00:01")); // midnight in Kolkata: a new day, nothing spent yet
        assertThat(tracker.blocking(projectId, null)).isEmpty();
    }

    @Test
    void testAlertWithoutAWebhookIsAClearError() {
        post("/api/alerts/test").exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.code").isEqualTo("webhook_not_configured");
    }
}
