package org.talaxia.dq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import com.fasterxml.jackson.databind.JsonNode;

/** Correlation analyses (0.6.0) on H2: numeric, date and nominal, the grid, the rows behind a group, no score. */
class CorrelationApiTest extends ApiTest {
    static String url;
    MockHttpSession admin;
    long project;
    long connection;

    @BeforeEach
    void source() throws Exception {
        if (url == null) {
            url = "jdbc:h2:file:" + dataDir().resolve("correlating").toAbsolutePath().toString().replace('\\', '/');
            try (Connection c = DriverManager.getConnection(url, "sa", "sa-password"); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE sales (id INT PRIMARY KEY, country VARCHAR(2), status VARCHAR(10), amount DECIMAL(10,2), sold_on DATE)");
                s.execute("""
                        INSERT INTO sales VALUES
                        (1, 'SE', 'paid', 10.00, DATE '2024-01-01'),
                        (2, 'SE', 'paid', 20.00, DATE '2024-02-01'),
                        (3, 'SE', 'shipped', 30.00, DATE '2025-03-01'),
                        (4, 'NO', 'paid', 40.00, DATE '2024-04-01'),
                        (5, 'NO', 'returned', NULL, DATE '2019-05-01'),
                        (6, 'CH', 'shipped', 900.00, DATE '2026-06-01'),
                        (7, NULL, 'paid', 5.00, DATE '2024-07-01')""");
            }
        }
        admin = admin();
        project = body(send(post("/api/admin/projects"), admin, Map.of("name", "Correlating " + System.nanoTime())).andExpect(status().isCreated()))
                .path("id").asLong();
        connection = body(send(post("/api/projects/" + project + "/connections"), admin, Map.of("name", "h2", "form", "JDBC", "url", url, "driver", H2,
                "driverClass", "org.h2.Driver", "flavour", "SQL", "username", "sa", "password", "sa-password")).andExpect(status().isCreated()))
                .path("id").asLong();
    }

    JsonNode runToEnd(long analysis) throws Exception {
        JsonNode run = body(send(post("/api/projects/" + project + "/analyses/" + analysis + "/runs"), admin, null).andExpect(status().isAccepted()));
        long id = run.path("id").asLong();
        for (int k = 0; k < 200; k++) {
            JsonNode d = body(mvc.perform(get("/api/projects/" + project + "/runs/" + id).session(admin)).andExpect(status().isOk()));
            String s = d.path("run").path("status").asText();
            if (!s.equals("QUEUED") && !s.equals("RUNNING")) return d;
            Thread.sleep(50);
        }
        throw new AssertionError("The run did not end.");
    }

    @Test
    void numericDateAndNominalCorrelations() throws Exception {
        Map<String, Object> a = new HashMap<>();
        a.put("name", "Sales by country");
        a.put("kind", "correlation");
        a.put("connectionId", connection);
        a.put("containerKind", "schema");
        a.put("container", "PUBLIC");
        a.put("table", "SALES");
        a.put("correlation", Map.of("items", List.of(
                Map.of("kind", "NUMERIC", "groupBy", List.of("COUNTRY"), "measure", "AMOUNT"),
                Map.of("kind", "DATE", "groupBy", List.of("STATUS"), "measure", "SOLD_ON"),
                Map.of("kind", "NOMINAL", "groupBy", List.of("STATUS", "COUNTRY")))));
        JsonNode created = body(send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isCreated()));
        assertThat(created.path("kind").asText()).isEqualTo("correlation");
        JsonNode d = runToEnd(created.path("id").asLong());
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        // a correlation describes: no score
        assertThat(d.path("run").path("score").isNumber()).isFalse();
        Map<String, String> f = new HashMap<>();
        d.path("results").forEach(r -> f.put(r.path("column").asText() + "." + r.path("indicator").asText(), r.path("value").asText()));
        String num = "COUNTRY × AMOUNT", date = "STATUS × SOLD_ON", nom = "STATUS × COUNTRY";
        assertThat(f).containsEntry(".rowCount", "7")
                .containsEntry(num + ".corr:groups", "4").containsEntry(num + ".corr:rows", "7").containsEntry(num + ".corr:measured", "6")
                .containsEntry(num + ".corr:min", "5.00").containsEntry(num + ".corr:max", "900.00").containsEntry(num + ".corr:avg", "167.5")
                .containsEntry(date + ".corr:first", "2019-05-01").containsEntry(date + ".corr:last", "2026-06-01")
                .containsEntry(nom + ".corr:groups", "6");
        JsonNode top = d.path("values").path(num).path("corr:top");
        assertThat(top.get(0).path("value").asText()).isEqualTo("SE");
        assertThat(top.get(0).path("count").asLong()).isEqualTo(3);
        assertThat(top.get(0).path("extra").path("avg").asText()).isEqualTo("20");
        assertThat(top.get(0).path("extra").path("min").asText()).isEqualTo("10.00");
        // NO: one amount of two
        JsonNode no = find(top, "NO");
        assertThat(no.path("extra").path("measured").asLong()).isEqualTo(1);
        assertThat(find(d.path("values").path(date).path("corr:top"), "returned").path("extra").path("last").asText()).isEqualTo("2019-05-01");

        JsonNode grid = d.path("values").path(nom).path("corr:grid").get(0).path("extra");
        assertThat(grid.path("rows").toString()).isEqualTo("[\"paid\",\"shipped\",\"returned\"]");
        assertThat(grid.path("cols").get(0).asText()).isEqualTo("SE");
        // paid × SE: 2
        assertThat(grid.path("cells").get(0).get(0).asLong()).isEqualTo(2);

        JsonNode rows = body(send(post("/api/projects/" + project + "/runs/" + d.path("run").path("id").asLong() + "/rows"), admin,
                Map.of("column", num, "kind", "group", "parts", List.of("SE"))).andExpect(status().isOk()));
        assertThat(rows.path("rows").size()).isEqualTo(3);
        Map<String, Object> nullGroup = new HashMap<>(Map.of("column", num, "kind", "group"));
        nullGroup.put("parts", java.util.Arrays.asList((String) null));
        assertThat(body(send(post("/api/projects/" + project + "/runs/" + d.path("run").path("id").asLong() + "/rows"), admin, nullGroup))
                .path("rows").size()).isEqualTo(1);
    }

    static JsonNode find(JsonNode values, String value) {
        for (JsonNode v : values) if (value.equals(v.path("value").asText())) return v;
        throw new AssertionError(value + " not in " + values);
    }

    @Test
    void checksEachCorrelation() throws Exception {
        Map<String, Object> a = new HashMap<>();
        a.put("name", "x");
        a.put("kind", "correlation");
        a.put("connectionId", connection);
        a.put("containerKind", "schema");
        a.put("container", "PUBLIC");
        a.put("table", "SALES");
        a.put("correlation", Map.of("items", List.of(Map.of("kind", "NOMINAL", "groupBy", List.of("STATUS")))));
        send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isBadRequest());
        a.put("correlation", Map.of("items", List.of(Map.of("kind", "NUMERIC", "groupBy", List.of("STATUS")))));
        send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isBadRequest());
    }
}
