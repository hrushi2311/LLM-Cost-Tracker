package dev.llmcosttracker.budget;

import dev.llmcosttracker.attribution.AgentDirectory;
import dev.llmcosttracker.config.RateLimitedLog;
import dev.llmcosttracker.config.TrackerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Budget spend in memory, alerts and enforcement.
 *
 * <ul>
 *   <li><b>Spend</b> per budget for its current period (day or month in {@code TRACKER_TIMEZONE}) is kept in memory.
 *       The batch writer adds each batch's costs right after the batch commits ({@link #recordBatch}); the whole state
 *       is reloaded from {@code usage_event} at startup and every 60 seconds. Both run under one lock, so a batch is
 *       counted exactly once: either it committed before a reload read the database, or it is added after.</li>
 *   <li><b>Rollover:</b> an event in a later period than the budget's state starts the new period from that event;
 *       an event from an earlier period (a late batch) no longer counts. Enforcement treats a state from an earlier
 *       period as zero spend.</li>
 *   <li><b>Alerts:</b> after each batch, each affected budget is checked. Crossing {@code alert_pct} inserts a
 *       {@code threshold} alert and crossing 100 % an {@code exceeded} alert, with {@code ON CONFLICT DO NOTHING
 *       RETURNING id} on {@code UNIQUE (budget_id, period_start, kind)}. Only the caller whose insert created the row
 *       delivers it, so each fires exactly once per period, even when several writers (or instances) cross the line
 *       together.</li>
 *   <li><b>Enforcement:</b> {@link #blocking} answers from memory, without the database.</li>
 * </ul>
 */
@Component
public class BudgetTracker {

    private static final Logger log = LoggerFactory.getLogger(BudgetTracker.class);
    public static final String THRESHOLD = "threshold";
    public static final String EXCEEDED = "exceeded";

    /** One recorded call's contribution: who it belongs to, what it cost, when it happened. */
    public record Spent(UUID projectId, UUID agentId, BigDecimal costUsd, Instant at) {}

    /** A budget's current period and spend; replaced as a whole so readers never see half an update. */
    record Period(LocalDate start, BigDecimal spent) {}

    static final class State {
        final Budget budget;
        volatile Period period;

        State(Budget budget, Period period) {
            this.budget = budget;
            this.period = period;
        }
    }

    /** An enforced budget that is exceeded: the proxy answers 429 with these details. */
    public record Block(Budget budget, BigDecimal spentUsd) {}

    private final JdbcTemplate jdbc;
    private final BudgetRepository budgets;
    private final AgentDirectory agents;
    private final AlertNotifier notifier;
    private final Clock clock;
    private final ZoneId zone;
    private final ReentrantLock lock = new ReentrantLock();
    private final RateLimitedLog reloadFailures = new RateLimitedLog(log);
    private final Counter alertsFired;
    /** Alerts known to exist, as "budgetId|periodStart|kind", so a crossed budget is not re-inserted every batch. */
    private final Set<String> fired = ConcurrentHashMap.newKeySet();
    private volatile Map<UUID, List<State>> byProject = Map.of();

    public BudgetTracker(JdbcTemplate jdbc, BudgetRepository budgets, AgentDirectory agents, AlertNotifier notifier,
            Clock clock, TrackerProperties props, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.budgets = budgets;
        this.agents = agents;
        this.notifier = notifier;
        this.clock = clock;
        this.zone = props.timezone();
        this.alertsFired = Counter.builder("tracker.alerts.fired").description("Budget alerts fired").register(registry);
    }

    // --- reload ---------------------------------------------------------------------------------------------------

    @EventListener(ApplicationReadyEvent.class)
    public void reloadAtStartup() {
        reload();
    }

    /** Every 60 s: spend and alerts from the database, plus the agent directory. Keeps the old state on failure. */
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void reload() {
        List<State> evaluate;
        lock.lock();
        try {
            Instant now = clock.instant();
            Map<UUID, List<State>> next = new HashMap<>();
            List<Budget> all = jdbc.query("SELECT id, project_id, agent_id, period, limit_usd, alert_pct, enforce "
                            + "FROM budget",
                    (rs, i) -> new Budget(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class), rs.getString(4), rs.getBigDecimal(5), rs.getInt(6),
                            rs.getBoolean(7)));
            Map<UUID, Map<UUID, BudgetRepository.Spend>> spendByProject = new HashMap<>();
            for (Budget b : all) {
                Map<UUID, BudgetRepository.Spend> spend = spendByProject.computeIfAbsent(b.projectId(),
                        p -> budgets.currentSpend(p, now, zone));
                BigDecimal spent = spend.getOrDefault(b.agentId(), BudgetRepository.NONE).forPeriod(b.period());
                LocalDate start = BudgetPeriod.containing(b.period(), now, zone).startDate();
                next.computeIfAbsent(b.projectId(), p -> new ArrayList<>()).add(new State(b, new Period(start, spent)));
            }
            Set<String> known = ConcurrentHashMap.newKeySet();
            jdbc.query("SELECT budget_id, period_start, kind FROM alert_event WHERE period_start >= ?",
                    rs -> { known.add(key(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3))); },
                    LocalDate.ofInstant(now, zone).minusDays(40));
            byProject = Map.copyOf(next);
            fired.clear();
            fired.addAll(known);
            evaluate = next.values().stream().flatMap(List::stream).toList();
        } catch (RuntimeException e) {
            reloadFailures.warn("Could not reload budget spend; keeping the current figures: {}", e.getMessage());
            return;
        } finally {
            lock.unlock();
        }
        try {
            agents.reload();
        } catch (RuntimeException e) {
            reloadFailures.warn("Could not reload agents; keeping the current copy: {}", e.getMessage());
        }
        // A budget created or lowered below what is already spent alerts now, not at the next call.
        evaluate(evaluate);
    }

    // --- batches --------------------------------------------------------------------------------------------------

    /**
     * Runs the batch writer's insert (which returns what each event cost) and adds it to the in-memory spend in the
     * same critical section as reloads, then checks the affected budgets for alerts. If the insert throws, nothing
     * changes and the exception propagates.
     */
    public void recordBatch(Supplier<List<Spent>> insert) {
        Set<State> affected = new LinkedHashSet<>();
        lock.lock();
        try {
            for (Spent s : insert.get()) {
                if (s.costUsd() == null || s.costUsd().signum() == 0) {
                    continue;
                }
                for (State state : byProject.getOrDefault(s.projectId(), List.of())) {
                    if (state.budget.agentId() != null && !state.budget.agentId().equals(s.agentId())) {
                        continue;
                    }
                    LocalDate start = BudgetPeriod.containing(state.budget.period(), s.at(), zone).startDate();
                    Period p = state.period;
                    if (start.equals(p.start())) {
                        state.period = new Period(start, p.spent().add(s.costUsd()));
                    } else if (start.isAfter(p.start())) {
                        state.period = new Period(start, s.costUsd()); // a new day or month began
                    } else {
                        continue; // a late event from a period that is already over
                    }
                    affected.add(state);
                }
            }
        } finally {
            lock.unlock();
        }
        evaluate(affected);
    }

    private void evaluate(Iterable<State> states) {
        for (State state : states) {
            Budget b = state.budget;
            Period p = state.period;
            BigDecimal threshold = b.limitUsd().multiply(BigDecimal.valueOf(b.alertPct()))
                    .divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP);
            if (p.spent().compareTo(threshold) >= 0) {
                fire(b, p, THRESHOLD);
            }
            if (p.spent().compareTo(b.limitUsd()) >= 0) {
                fire(b, p, EXCEEDED);
            }
        }
    }

    /** Inserts the alert unless it exists; delivers it only if this call created it. */
    private void fire(Budget b, Period p, String kind) {
        String key = key(b.id(), p.start(), kind);
        if (fired.contains(key)) {
            return;
        }
        BigDecimal spent = p.spent().setScale(2, RoundingMode.HALF_UP);
        try {
            List<OffsetDateTime> created = jdbc.query(
                    "INSERT INTO alert_event (budget_id, period_start, kind, spent_usd) VALUES (?, ?, ?, ?) "
                            + "ON CONFLICT (budget_id, period_start, kind) DO NOTHING RETURNING created_at",
                    (rs, i) -> rs.getObject(1, OffsetDateTime.class), b.id(), p.start(), kind, spent);
            fired.add(key);
            if (!created.isEmpty()) {
                alertsFired.increment();
                notifier.deliver(payload(b, p.start(), kind, spent));
            }
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            fired.add(key); // the budget was deleted meanwhile: nothing to alert
        } catch (RuntimeException e) {
            reloadFailures.warn("Could not record a budget alert; will retry with the next batch: {}", e.getMessage());
        }
    }

    AlertNotifier.Payload payload(Budget b, LocalDate periodStart, String kind, BigDecimal spent) {
        Map<String, Object> names = jdbc.queryForMap(
                "SELECT p.name AS project, COALESCE(a.display_name, a.name) AS agent FROM project p "
                        + "LEFT JOIN agent a ON a.id = ? WHERE p.id = ?", b.agentId(), b.projectId());
        String project = (String) names.get("project");
        String agent = (String) names.get("agent");
        String who = agent == null ? "Project " + project : agent + " (" + project + ")";
        String limit = b.limitUsd().setScale(2, RoundingMode.HALF_UP).toPlainString();
        String what = kind.equals(EXCEEDED)
                ? "exceeded its $" + limit + " " + periodWord(b.period()) + " budget"
                : "passed " + b.alertPct() + "% of its $" + limit + " " + periodWord(b.period()) + " budget";
        String text = ":warning: " + who + " " + what + ": $" + spent.toPlainString() + " spent since " + periodStart
                + (b.enforce() && kind.equals(EXCEEDED) ? ". Calls are now blocked until the period ends." : ".");
        return new AlertNotifier.Payload(text, project, agent, b.period(), periodStart, limit, spent.toPlainString(),
                kind, b.id());
    }

    static String periodWord(String period) {
        return period.equals("day") ? "daily" : "monthly";
    }

    private static String key(UUID budgetId, LocalDate periodStart, String kind) {
        return budgetId + "|" + periodStart + "|" + kind;
    }

    // --- enforcement ----------------------------------------------------------------------------------------------

    /** True if the project has an enforced budget at all (the proxy's fast path). */
    public boolean hasEnforced(UUID projectId) {
        for (State s : byProject.getOrDefault(projectId, List.of())) {
            if (s.budget.enforce()) {
                return true;
            }
        }
        return false;
    }

    /**
     * An enforced budget that is exceeded in the current period and applies to this call (the project's own budget,
     * or the agent's), if any. Answered from memory.
     */
    public Optional<Block> blocking(UUID projectId, UUID agentId) {
        Instant now = clock.instant();
        for (State s : byProject.getOrDefault(projectId, List.of())) {
            Budget b = s.budget;
            if (!b.enforce() || (b.agentId() != null && !b.agentId().equals(agentId))) {
                continue;
            }
            Period p = s.period;
            if (!p.start().equals(BudgetPeriod.containing(b.period(), now, zone).startDate())) {
                continue; // that period is over; the new one has no spend yet
            }
            if (p.spent().compareTo(b.limitUsd()) >= 0) {
                return Optional.of(new Block(b, p.spent()));
            }
        }
        return Optional.empty();
    }

    /** Current in-memory spend of a budget (for tests and diagnostics). */
    public Optional<BigDecimal> spent(UUID budgetId) {
        return byProject.values().stream().flatMap(List::stream)
                .filter(s -> s.budget.id().equals(budgetId))
                .map(s -> s.period.spent())
                .findFirst();
    }

    public ZoneId zone() {
        return zone;
    }
}
