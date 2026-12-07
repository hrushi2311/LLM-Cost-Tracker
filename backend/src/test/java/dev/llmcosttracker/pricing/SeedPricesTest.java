package dev.llmcosttracker.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The shipped seed file: well formed, sourced, exact decimals, and its dated snapshots resolve to their rows. */
class SeedPricesTest {

    private static final Set<String> OFFICIAL_HOSTS = Set.of("developers.openai.com", "platform.claude.com");

    private final List<SeedPrices.Row> rows = SeedPrices.load();

    @Test
    void everyRowHasAnOfficialSourceAndACheckedDate() {
        assertThat(rows).hasSizeGreaterThanOrEqualTo(40);
        for (SeedPrices.Row r : rows) {
            assertThat(r.sourceUrl().getHost()).as(r.price().model()).isIn(OFFICIAL_HOSTS);
            assertThat(r.sourceUrl().getScheme()).isEqualTo("https");
            assertThat(r.checkedOn()).isEqualTo(LocalDate.parse("2026-12-07"));
            assertThat(r.price().provider()).isIn("openai", "anthropic");
            assertThat(r.price().inputPerMtok()).isPositive();
            assertThat(r.price().outputPerMtok()).isPositive();
        }
    }

    @Test
    void anthropicRowsHaveCacheReadAndFiveMinuteCacheWritePrices() {
        List<SeedPrices.Row> anthropic = rows.stream().filter(r -> r.price().provider().equals("anthropic")).toList();
        assertThat(anthropic).isNotEmpty();
        for (SeedPrices.Row r : anthropic) {
            assertThat(r.price().cacheReadPerMtok()).as(r.price().model()).isNotNull();
            assertThat(r.price().cacheWritePerMtok()).as(r.price().model()).isNotNull();
            // On the pricing page the 5-minute cache write is 1.25x the base input price for every model.
            assertThat(r.price().cacheWritePerMtok())
                    .isEqualByComparingTo(r.price().inputPerMtok().multiply(new BigDecimal("1.25")));
        }
        // OpenAI does not charge cache writes, so none is seeded.
        assertThat(rows).filteredOn(r -> r.price().provider().equals("openai"))
                .allMatch(r -> r.price().cacheWritePerMtok() == null);
    }

    @Test
    void decimalsAreExactNotDoubles() {
        ModelPrice mini = find("openai", "gpt-5.4-mini");
        assertThat(mini.cacheReadPerMtok()).isEqualTo(new BigDecimal("0.075"));
        assertThat(mini.inputPerMtok()).isEqualTo(new BigDecimal("0.75"));
        ModelPrice haiku = find("anthropic", "claude-haiku-5-5");
        assertThat(haiku.cacheWritePerMtok()).isEqualTo(new BigDecimal("0.125"));
        assertThat(haiku.effectiveFrom()).isEqualTo(LocalDate.parse("2000-01-01"));
    }

    @Test
    void datedSnapshotsListedOnTheOfficialPagesResolveToTheirRow() {
        PriceTable table = new PriceTable(rows.stream().map(SeedPrices.Row::price).toList());
        List<SeedPrices.Row> withSnapshots = rows.stream().filter(r -> !r.snapshots().isEmpty()).toList();
        assertThat(withSnapshots).extracting(r -> r.price().model())
                .contains("gpt-4o", "gpt-4o-mini", "gpt-4.1", "gpt-4.1-mini", "claude-haiku-4-5");
        for (SeedPrices.Row r : withSnapshots) {
            for (String snapshot : r.snapshots()) {
                assertThat(table.find(r.price().provider(), snapshot, LocalDate.parse("2026-12-07")))
                        .as(snapshot).get().isEqualTo(r.price());
            }
        }
        // And a sibling model that is not on the page stays unpriced rather than borrowing a price.
        assertThat(table.find("openai", "gpt-4.1-nano", LocalDate.parse("2026-12-07"))).isEmpty();
    }

    @Test
    void malformedFilesAreRejected() {
        assertThatThrownBy(() -> parse("prices: []\nprices: []\n")).hasMessageContaining("duplicate key");
        assertThatThrownBy(() -> parse("other: 1\n")).hasMessageContaining("missing 'prices'");
        String row = "{provider: openai, model: m, effective_from: 2026-01-01, input: 1, output: 2, cache_read: null, "
                + "cache_write: null, checked_on: 2026-12-07, source_url: https://developers.openai.com/x}";
        assertThat(parse("prices:\n  - " + row + "\n")).hasSize(1);
        assertThatThrownBy(() -> parse("prices:\n  - " + row + "\n  - " + row + "\n"))
                .hasMessageContaining("duplicate provider, model and effective_from");
        assertThatThrownBy(() -> parse("prices:\n  - " + row.replace("input: 1", "input: -1") + "\n"))
                .hasMessageContaining("'input' must fit");
        assertThatThrownBy(() -> parse("prices:\n  - " + row.replace("https://", "http://") + "\n"))
                .hasMessageContaining("https");
        assertThatThrownBy(() -> parse("prices:\n  - " + row.replace("output: 2, ", "") + "\n"))
                .hasMessageContaining("'output' is required");
    }

    private ModelPrice find(String provider, String model) {
        return rows.stream().map(SeedPrices.Row::price)
                .filter(p -> p.provider().equals(provider) && p.model().equals(model))
                .findFirst().orElseThrow();
    }

    private static List<SeedPrices.Row> parse(String yaml) {
        return SeedPrices.parse(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
    }
}
