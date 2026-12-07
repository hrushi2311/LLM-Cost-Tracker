package dev.llmcosttracker.pricing;

import dev.llmcosttracker.budget.BudgetTracker;
import dev.llmcosttracker.provider.Usage;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Re-prices events in the background, in batches of 5,000, and reports progress.
 *
 * <ul>
 *   <li>Default: events with {@code cost_usd IS NULL}. With {@code all}: every event in a time range (for example
 *       after correcting a wrong price row).</li>
 *   <li>Safe under traffic: the walk covers events up to the highest id that existed when it started, in primary-key
 *       order, one short transaction per batch. Events written later are priced by the batch writer, which reloads
 *       the price table for every batch, so they already use the new prices; and the walk always ends however much
 *       traffic arrives meanwhile. Updates touch {@code cost_usd} only.</li>
 *   <li>Budgets: spend changes when costs are filled in, so the in-memory budget spend is reloaded when the
 *       recompute ends (alerts then fire if a budget is now past its threshold).</li>
 *   <li>One recompute at a time; a second start is refused while one runs.</li>
 * </ul>
 */
@Service
public class PriceRecompute {

    private static final Logger log = LoggerFactory.getLogger(PriceRecompute.class);
    public static final int BATCH = 5_000;

    public enum State { IDLE, RUNNING, DONE, FAILED }

    /**
     * {@code total} is the number of events to examine, counted when the recompute started. {@code examined} can
     * end below it when events in the range are deleted meanwhile (a project deleted).
     */
    public record Progress(State state, boolean all, Instant from, Instant to, long total, long examined,
            long updated, long stillUnpriced, Instant startedAt, Instant finishedAt, String error) {

        static final Progress IDLE = new Progress(State.IDLE, false, null, null, 0, 0, 0, 0, null, null, null);
    }

    private record Row(long id, String provider, String model, Usage usage, Instant createdAt) {}

    private final JdbcTemplate jdbc;
    private final PriceRepository prices;
    private final BudgetTracker budgets;
    private final Clock clock;
    private final AtomicReference<Progress> progress = new AtomicReference<>(Progress.IDLE);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "price-recompute");
        t.setDaemon(true);
        return t;
    });

    public PriceRecompute(JdbcTemplate jdbc, PriceRepository prices, BudgetTracker budgets, Clock clock) {
        this.jdbc = jdbc;
        this.prices = prices;
        this.budgets = budgets;
        this.clock = clock;
    }

    public Progress progress() {
        return progress.get();
    }

    /** Starts a recompute in the background; empty when one is already running. */
    public Optional<Progress> start(boolean all, Instant from, Instant to) {
        Progress current = progress.get();
        if (current.state() == State.RUNNING) {
            return Optional.empty();
        }
        Progress starting = new Progress(State.RUNNING, all, all ? from : null, all ? to : null, 0, 0, 0, 0,
                clock.instant(), null, null);
        if (!progress.compareAndSet(current, starting)) {
            return Optional.empty(); // another request won the race
        }
        worker.execute(() -> run(starting));
        return Optional.of(starting);
    }

    private void run(Progress p) {
        try {
            String where = p.all() ? "created_at >= ? AND created_at < ?" : "cost_usd IS NULL";
            List<Object> scope = new ArrayList<>();
            if (p.all()) {
                scope.add(p.from().atOffset(ZoneOffset.UTC));
                scope.add(p.to().atOffset(ZoneOffset.UTC));
            }
            long maxId = jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM usage_event", Long.class);
            List<Object> countArgs = new ArrayList<>(scope);
            countArgs.add(maxId);
            long total = jdbc.queryForObject("SELECT count(*) FROM usage_event WHERE " + where + " AND id <= ?",
                    Long.class, countArgs.toArray());
            p = with(p, total, 0, 0, 0);
            progress.set(p);

            PriceTable table = prices.load();
            long lastId = 0;
            long examined = 0;
            long updated = 0;
            long stillUnpriced = 0;
            while (true) {
                List<Object> args = new ArrayList<>(scope);
                args.add(lastId);
                args.add(maxId);
                args.add(BATCH);
                List<Row> rows = jdbc.query("SELECT id, provider, model, input_tokens, output_tokens, "
                                + "cache_read_tokens, cache_write_tokens, reasoning_tokens, created_at FROM usage_event "
                                + "WHERE " + where + " AND id > ? AND id <= ? ORDER BY id LIMIT ?",
                        (rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3),
                                new Usage(rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6), rs.getInt(7),
                                        rs.getInt(8)),
                                rs.getObject(9, OffsetDateTime.class).toInstant()),
                        args.toArray());
                if (rows.isEmpty()) {
                    break;
                }
                List<Object[]> updates = new ArrayList<>();
                for (Row r : rows) {
                    BigDecimal cost = table.find(r.provider(), r.model(),
                                    LocalDate.ofInstant(r.createdAt(), ZoneOffset.UTC))
                            .map(price -> CostCalculator.cost(r.usage(), price))
                            .orElse(null);
                    if (cost == null) {
                        stillUnpriced++;
                    }
                    if (cost != null || p.all()) {
                        updates.add(new Object[] {cost, r.id()});
                    }
                }
                updated += apply(updates);
                examined += rows.size();
                lastId = rows.get(rows.size() - 1).id();
                p = with(p, total, examined, updated, stillUnpriced);
                progress.set(p);
            }
            budgets.reload();
            p = new Progress(State.DONE, p.all(), p.from(), p.to(), total, examined, updated, stillUnpriced,
                    p.startedAt(), clock.instant(), null);
            progress.set(p);
            log.info("Price recompute done: {} events examined, {} updated, {} still unpriced", examined, updated,
                    stillUnpriced);
        } catch (RuntimeException e) {
            log.warn("Price recompute failed after {} events: {}", p.examined(), e.getClass().getSimpleName());
            progress.set(new Progress(State.FAILED, p.all(), p.from(), p.to(), p.total(), p.examined(), p.updated(),
                    p.stillUnpriced(), p.startedAt(), clock.instant(),
                    "The recompute stopped (database error). Events already updated keep their new cost; run it again."));
        }
    }

    /** One statement per batch: the ids and costs go in as two arrays (a cost may be null). */
    private int apply(List<Object[]> updates) {
        if (updates.isEmpty()) {
            return 0;
        }
        Long[] ids = new Long[updates.size()];
        BigDecimal[] costs = new BigDecimal[updates.size()];
        for (int i = 0; i < ids.length; i++) {
            costs[i] = (BigDecimal) updates.get(i)[0];
            ids[i] = (Long) updates.get(i)[1];
        }
        return jdbc.update(con -> {
            var ps = con.prepareStatement("UPDATE usage_event e SET cost_usd = v.cost "
                    + "FROM unnest(?::bigint[], ?::numeric[]) AS v(id, cost) WHERE e.id = v.id");
            ps.setArray(1, con.createArrayOf("bigint", ids));
            ps.setArray(2, con.createArrayOf("numeric", costs));
            return ps;
        });
    }

    private static Progress with(Progress p, long total, long examined, long updated, long stillUnpriced) {
        return new Progress(State.RUNNING, p.all(), p.from(), p.to(), total, examined, updated, stillUnpriced,
                p.startedAt(), null, null);
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
