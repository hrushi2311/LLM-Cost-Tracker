package dev.llmcosttracker.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;

/**
 * CSV export safety: formula injection is defused in every user-controlled cell, and the export streams (a client
 * that stops reading releases the database connection instead of the server loading the rest).
 */
class CsvExportSafetyTest extends ApiTestBase {

    @Autowired
    DataSource dataSource;

    private static final List<String> DANGEROUS = List.of("=1+1", "+1+1", "-1+1", "@SUM(A1)", "\tcmd", "\rcmd",
            "=HYPERLINK(\"http://evil\",\"x\")", "-2,3");

    @Test
    void formulaInjectionIsDefusedInAgentNamesDisplayNamesRunIdsModelsAndTags() {
        UUID p = project("csv");
        Instant at = Instant.parse("2026-11-19T10:00:00Z");
        for (int i = 0; i < DANGEROUS.size(); i++) {
            String bad = DANGEROUS.get(i);
            UUID a = agent(p, "agent-" + i, "path");
            jdbc.update("UPDATE agent SET name = ?, display_name = ? WHERE id = ?", bad + "-name", bad, a);
            event(p, a, bad, "openai", bad + "-model", 1, 1, 0, "0.5", 200, false, 1, at.plusSeconds(i));
            jdbc.update("UPDATE usage_event SET tags = jsonb_build_object('team', ?::text) WHERE run_id = ?", bad, bad);
        }

        String body = get("/api/projects/{p}/events.csv?from=2026-11-19&to=2026-11-20", p).exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        List<List<String>> rows = parse(body);
        assertThat(rows).hasSize(1 + DANGEROUS.size());
        List<String> header = rows.get(0);
        for (int i = 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            assertThat(row).hasSize(header.size());
            String bad = DANGEROUS.get(i - 1);
            // Each dangerous value comes back intact behind an apostrophe, so it is shown as text.
            assertThat(row.get(header.indexOf("agent"))).isEqualTo("'" + bad + "-name");
            assertThat(row.get(header.indexOf("agent_display_name"))).isEqualTo("'" + bad);
            assertThat(row.get(header.indexOf("run_id"))).isEqualTo("'" + bad);
            assertThat(row.get(header.indexOf("model"))).isEqualTo("'" + bad + "-model");
            assertThat(row.get(header.indexOf("tags"))).startsWith("{"); // a JSON object, never a formula
            for (String cell : row) {
                assertThat(cell).as("cell in row %d", i).doesNotStartWith("=").doesNotStartWith("+")
                        .doesNotStartWith("-").doesNotStartWith("@").doesNotStartWith("\t").doesNotStartWith("\r");
            }
        }
        // A plain value is left alone.
        assertThat(ExportController.field(new StringBuilder(), "refund-agent").toString()).isEqualTo("refund-agent");
        assertThat(ExportController.field(new StringBuilder(), "a,b").toString()).isEqualTo("\"a,b\"");
    }

    @Test
    void aClientThatStopsReadingReleasesTheDatabaseConnection() throws Exception {
        UUID p = project("huge");
        UUID a = agent(p, "a", "header");
        jdbc.update("""
                INSERT INTO usage_event (project_id, agent_id, provider, endpoint, model, status_code, latency_ms,
                                         cost_usd, created_at)
                SELECT ?, ?, 'openai', 'chat.completions', 'gpt-4o', 200, 5, 0.001,
                       TIMESTAMPTZ '2026-11-01T00:00:00Z' + n * interval '10 milliseconds'
                FROM generate_series(1, 200000) AS n
                """, p, a);
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        int idleBefore = pool.getHikariPoolMXBean().getActiveConnections();

        // Read only the first chunk (header + up to 500 rows of 200,000), then cancel.
        DataBuffer first = get("/api/projects/{p}/events.csv?from=2026-11-01&to=2026-11-20", p).exchange()
                .expectStatus().isOk()
                .returnResult(DataBuffer.class).getResponseBody()
                .blockFirst(Duration.ofSeconds(20));
        assertThat(first).isNotNull();
        DataBufferUtils.release(first);

        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (pool.getHikariPoolMXBean().getActiveConnections() > idleBefore && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(pool.getHikariPoolMXBean().getActiveConnections())
                .as("the export's cursor connection went back to the pool").isLessThanOrEqualTo(idleBefore);
    }

    /** Minimal RFC 4180 parser (quoted fields, doubled quotes, CRLF rows). */
    static List<List<String>> parse(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                i++;
            } else {
                cell.append(c);
            }
        }
        return rows;
    }
}
