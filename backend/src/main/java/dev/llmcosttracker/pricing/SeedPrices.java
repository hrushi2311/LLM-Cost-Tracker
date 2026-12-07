package dev.llmcosttracker.pricing;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

/**
 * Loads {@code prices/seed-prices.yaml} into {@code model_price} at startup, insert-if-absent: a row whose
 * (provider, model, effective_from) already exists is left exactly as it is, whatever its source, so a price edited
 * or added by the user is never overwritten by a restart. Runs once the schema is migrated (JdbcTemplate beans wait
 * for Flyway) and before the server accepts traffic. A malformed seed file stops startup: it ships inside the jar
 * and is checked by tests, so an error means a broken build.
 */
@Component
public class SeedPrices implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(SeedPrices.class);
    static final String RESOURCE = "prices/seed-prices.yaml";

    /** One seed row. {@code snapshots} only documents which dated names the row prices by prefix. */
    public record Row(ModelPrice price, LocalDate checkedOn, URI sourceUrl, List<String> snapshots) {}

    private final JdbcTemplate jdbc;

    public SeedPrices(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void afterPropertiesSet() {
        List<Row> rows = load();
        int inserted = insertIfAbsent(rows);
        log.info("Seed prices: {} of {} rows inserted, {} already present", inserted, rows.size(),
                rows.size() - inserted);
    }

    /** Inserts the rows that are absent; returns how many were inserted. */
    public int insertIfAbsent(List<Row> rows) {
        int inserted = 0;
        for (Row r : rows) {
            ModelPrice p = r.price();
            inserted += jdbc.update("INSERT INTO model_price (provider, model, effective_from, input_per_mtok, "
                            + "output_per_mtok, cache_read_per_mtok, cache_write_per_mtok, source) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, 'seed') "
                            + "ON CONFLICT (provider, model, effective_from) DO NOTHING",
                    p.provider(), p.model(), p.effectiveFrom(), p.inputPerMtok(), p.outputPerMtok(),
                    p.cacheReadPerMtok(), p.cacheWritePerMtok());
        }
        return inserted;
    }

    public static List<Row> load() {
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            return parse(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + RESOURCE, e);
        }
    }

    /**
     * Numbers and dates are read as strings (no implicit int/float/timestamp resolution), so a price such as 0.075
     * becomes exactly {@code new BigDecimal("0.075")}, never a double.
     */
    @SuppressWarnings("unchecked")
    static List<Row> parse(InputStream in) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Resolver stringsOnly = new Resolver() {
            @Override
            protected void addImplicitResolvers() {
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.NULL, NULL, "~nN\0");
                addImplicitResolver(org.yaml.snakeyaml.nodes.Tag.NULL, EMPTY, null);
            }
        };
        Yaml yaml = new Yaml(new SafeConstructor(options), new Representer(new DumperOptions()), new DumperOptions(),
                options, stringsOnly);
        Map<String, Object> doc = yaml.load(in);
        if (doc == null || !(doc.get("prices") instanceof List<?> list)) {
            throw new IllegalStateException(RESOURCE + ": missing 'prices' list");
        }
        List<Row> rows = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        int i = 0;
        for (Object o : list) {
            i++;
            if (!(o instanceof Map<?, ?> m)) {
                throw new IllegalStateException(RESOURCE + ": row " + i + " is not a map");
            }
            Map<String, Object> r = (Map<String, Object>) m;
            String where = RESOURCE + " row " + i;
            String provider = text(r, "provider", where);
            String model = text(r, "model", where);
            where += " (" + provider + "/" + model + ")";
            if (model.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalStateException(where + ": model must not contain spaces");
            }
            LocalDate from = LocalDate.parse(text(r, "effective_from", where));
            ModelPrice price = new ModelPrice(provider, model, from, money(r, "input", where, true),
                    money(r, "output", where, true), money(r, "cache_read", where, false),
                    money(r, "cache_write", where, false));
            if (!keys.add(provider + "\0" + model + "\0" + from)) {
                throw new IllegalStateException(where + ": duplicate provider, model and effective_from");
            }
            URI source = URI.create(text(r, "source_url", where));
            if (!"https".equals(source.getScheme())) {
                throw new IllegalStateException(where + ": source_url must be https");
            }
            List<String> snapshots = r.get("snapshots") instanceof List<?> s ? s.stream().map(String::valueOf).toList()
                    : List.of();
            rows.add(new Row(price, LocalDate.parse(text(r, "checked_on", where)), source, snapshots));
        }
        return List.copyOf(rows);
    }

    private static String text(Map<String, Object> r, String key, String where) {
        Object v = r.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new IllegalStateException(where + ": '" + key + "' is required");
        }
        return v.toString().trim();
    }

    private static BigDecimal money(Map<String, Object> r, String key, String where, boolean required) {
        Object v = r.get(key);
        if (v == null) {
            if (required) {
                throw new IllegalStateException(where + ": '" + key + "' is required");
            }
            return null;
        }
        BigDecimal d = new BigDecimal(v.toString().trim());
        if (d.signum() < 0 || d.scale() > 6 || d.compareTo(new BigDecimal("999999.999999")) > 0) {
            throw new IllegalStateException(where + ": '" + key + "' must fit NUMERIC(12,6) and be >= 0");
        }
        return d;
    }
}
