package dev.llmcosttracker.pricing;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Price lookup: same provider, {@code effective_from} on or before the event date, latest such row; exact model
 * match first, otherwise the longest stored model name that is a prefix of the event's model where the rest is a
 * dated snapshot suffix ({@code -YYYY-MM-DD}, {@code -YYYYMMDD} or {@code -MMDD}). So {@code gpt-4o-2024-08-06}
 * matches {@code gpt-4o}, but {@code gpt-4.1-nano} does not match {@code gpt-4.1} and {@code claude-opus-5-6} does
 * not match {@code claude-opus-5}: a different model stays unpriced instead of getting a wrong price
 * (docs/DECISIONS.md, Milestone 8).
 */
public final class PriceTable {

    private static final java.util.regex.Pattern SNAPSHOT_SUFFIX =
            java.util.regex.Pattern.compile("-(\\d{4}-\\d{2}-\\d{2}|\\d{8}|\\d{4})");

    private final List<ModelPrice> prices;

    public PriceTable(List<ModelPrice> prices) {
        this.prices = List.copyOf(prices);
    }

    public Optional<ModelPrice> find(String provider, String model, LocalDate date) {
        if (provider == null || model == null || model.isEmpty()) {
            return Optional.empty();
        }
        List<ModelPrice> inEffect = prices.stream()
                .filter(p -> p.provider().equals(provider) && !p.effectiveFrom().isAfter(date))
                .toList();
        Optional<ModelPrice> exact = inEffect.stream()
                .filter(p -> p.model().equals(model))
                .max(Comparator.comparing(ModelPrice::effectiveFrom));
        if (exact.isPresent()) {
            return exact;
        }
        return inEffect.stream()
                .filter(p -> isSnapshotOf(model, p.model()))
                .max(Comparator.<ModelPrice>comparingInt(p -> p.model().length())
                        .thenComparing(ModelPrice::effectiveFrom));
    }

    /** True when {@code model} is {@code base} followed by a dated snapshot suffix. */
    public static boolean isSnapshotOf(String model, String base) {
        return model.length() > base.length() && model.startsWith(base)
                && SNAPSHOT_SUFFIX.matcher(model).region(base.length(), model.length()).matches();
    }
}
