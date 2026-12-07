package dev.llmcosttracker.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.llmcosttracker.api.ApiTestBase;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/**
 * Seed loading is insert-if-absent: a restart adds missing seed rows and never overwrites a price the user edited
 * or added. (ApiTestBase empties model_price before each test; {@code afterPropertiesSet} is what startup runs.)
 */
class SeedPricesIntegrationTest extends ApiTestBase {

    @Autowired
    SeedPrices seed;

    private int seedRows() {
        return SeedPrices.load().size();
    }

    private long count(String where) {
        return jdbc.queryForObject("SELECT count(*) FROM model_price WHERE " + where, Long.class);
    }

    @Test
    void startupInsertsEverySeedRowOnceAndARestartAddsNothing() {
        seed.afterPropertiesSet();
        assertThat(count("source = 'seed'")).isEqualTo(seedRows());
        assertThat(seed.insertIfAbsent(SeedPrices.load())).isZero(); // second start
        assertThat(count("true")).isEqualTo(seedRows());

        Map<String, Object> gpt4o = jdbc.queryForMap("SELECT * FROM model_price WHERE provider = 'openai' "
                + "AND model = 'gpt-4o'");
        assertThat((BigDecimal) gpt4o.get("input_per_mtok")).isEqualByComparingTo("2.50");
        assertThat((BigDecimal) gpt4o.get("cache_read_per_mtok")).isEqualByComparingTo("1.25");
        assertThat(gpt4o.get("cache_write_per_mtok")).isNull();
    }

    @Test
    void userEditedAndUserAddedPricesSurviveARestart() {
        seed.afterPropertiesSet();

        // 1. The user corrected a seeded row in place (e.g. with SQL): a restart must not put the seed value back.
        jdbc.update("UPDATE model_price SET input_per_mtok = 9.99, source = 'user' "
                + "WHERE provider = 'anthropic' AND model = 'claude-sonnet-5-5'");
        // 2. A row was removed and the user added their own price under the very same key through the API.
        jdbc.update("DELETE FROM model_price WHERE provider = 'openai' AND model = 'gpt-5-mini'");
        Map<String, Object> body = new HashMap<>();
        body.put("provider", "openai");
        body.put("model", "gpt-5-mini");
        body.put("effectiveFrom", "2000-01-01");
        body.put("inputPerMtok", "7");
        body.put("outputPerMtok", "8");
        post("/api/prices").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
                .expectStatus().isCreated();
        // 3. A later user price for a seeded model (a price change): a new row, effective from its own date.
        body.put("model", "gpt-4o");
        body.put("effectiveFrom", "2026-12-01");
        post("/api/prices").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
                .expectStatus().isCreated();

        seed.afterPropertiesSet(); // restart

        assertThat(jdbc.queryForObject("SELECT input_per_mtok FROM model_price WHERE provider = 'anthropic' "
                + "AND model = 'claude-sonnet-5-5'", BigDecimal.class)).isEqualByComparingTo("9.99");
        assertThat(jdbc.queryForList("SELECT source || ':' || input_per_mtok FROM model_price "
                + "WHERE provider = 'openai' AND model = 'gpt-5-mini'", String.class))
                .containsExactly("user:7.000000");
        assertThat(jdbc.queryForList("SELECT source || '@' || effective_from FROM model_price "
                + "WHERE provider = 'openai' AND model = 'gpt-4o' ORDER BY effective_from", String.class))
                .containsExactly("seed@2000-01-01", "user@2026-12-01");
        assertThat(count("true")).isEqualTo(seedRows() + 1);

        // The price list shows both sources.
        Map<?, ?> list = get("/api/prices").exchange().expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody();
        List<?> prices = (List<?>) list.get("prices");
        assertThat(prices).hasSize(seedRows() + 1);
        assertThat(prices).filteredOn(p -> "user".equals(((Map<?, ?>) p).get("source"))).hasSize(3);
    }
}
