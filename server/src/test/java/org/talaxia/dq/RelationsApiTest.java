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

/** Redundancy and functional dependency analyses (0.4.0) on H2: figures, scores, drill-downs, table B on another connection. */
class RelationsApiTest extends ApiTest {
    static String url;
    static String urlB;
    MockHttpSession admin;
    long project;
    long connection;
    long connectionB;

    @BeforeEach
    void source() throws Exception {
        if (url == null) {
            url = "jdbc:h2:file:" + dataDir().resolve("relations").toAbsolutePath().toString().replace('\\', '/');
            urlB = "jdbc:h2:file:" + dataDir().resolve("relations-b").toAbsolutePath().toString().replace('\\', '/');
            try (Connection c = DriverManager.getConnection(url, "sa", "sa-password"); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE customers (id INT PRIMARY KEY, postal_code VARCHAR(10), city VARCHAR(20))");
                // postal code 200 has two cities: a conflict; customer 6 has no postal code
                s.execute("""
                        INSERT INTO customers VALUES (1, '100', 'Alpha'), (2, '100', 'Alpha'), (3, '200', 'Beta'), (4, '200', 'Bravo'),
                        (5, '300', 'Delta'), (6, NULL, 'Echo')""");
                s.execute("CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT)");
                // order 13: customer 9 doesn't exist; order 14 has no customer; customers 4, 5, 6 have no orders
                s.execute("INSERT INTO orders VALUES (10, 1), (11, 1), (12, 2), (13, 9), (14, NULL), (15, 3)");
            }
            try (Connection c = DriverManager.getConnection(urlB, "sa", "sa-password"); Statement s = c.createStatement()) {
                // the customers again, keyed by a decimal: 1.00 is customer 1
                s.execute("CREATE TABLE clients (code DECIMAL(10,2) PRIMARY KEY, name VARCHAR(20))");
                s.execute("INSERT INTO clients VALUES (1.00, 'a'), (2.00, 'b'), (3.00, 'c'), (4.00, 'd'), (5.00, 'e'), (6.00, 'f')");
            }
        }
        admin = admin();
        project = body(send(post("/api/admin/projects"), admin, Map.of("name", "Relations " + System.nanoTime())).andExpect(status().isCreated()))
                .path("id").asLong();
        connection = conn("h2", url);
        connectionB = conn("h2-b", urlB);
    }

    long conn(String name, String u) throws Exception {
        return body(send(post("/api/projects/" + project + "/connections"), admin, Map.of("name", name, "form", "JDBC", "url", u, "driver", H2,
                "driverClass", "org.h2.Driver", "flavour", "SQL", "username", "sa", "password", "sa-password")).andExpect(status().isCreated()))
                .path("id").asLong();
    }

    Map<String, Object> analysis(String name, String kind, String table) {
        Map<String, Object> a = new HashMap<>();
        a.put("name", name);
        a.put("kind", kind);
        a.put("connectionId", connection);
        a.put("containerKind", "schema");
        a.put("container", "PUBLIC");
        a.put("table", table);
        return a;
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

    static Map<String, String> figures(JsonNode detail) {
        Map<String, String> out = new HashMap<>();
        for (JsonNode r : detail.path("results")) {
            out.put(r.path("column").asText() + "." + r.path("indicator").asText(),
                    r.path("ok").asBoolean() ? r.path("value").asText(null) : "FAILED " + r.path("error").asText());
        }
        return out;
    }

    JsonNode rows(long run, Map<String, Object> request) throws Exception {
        return body(send(post("/api/projects/" + project + "/runs/" + run + "/rows"), admin, request).andExpect(status().isOk()));
    }

    @Test
    void redundancyBothWaysOnOneConnection() throws Exception {
        Map<String, Object> a = analysis("Orders to customers", "redundancy", "ORDERS");
        a.put("redundancy", Map.of("connectionId", connection, "containerKind", "schema", "container", "PUBLIC", "table", "CUSTOMERS", "columnsA",
                List.of("CUSTOMER_ID"), "columnsB", List.of("ID"), "directions", "BOTH"));
        JsonNode created = body(send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isCreated()));
        assertThat(created.path("kind").asText()).isEqualTo("redundancy");
        JsonNode d = runToEnd(created.path("id").asLong());
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        assertThat(figures(d)).containsEntry(".rowCount", "6").containsEntry(".red:bRows", "6")
                .containsEntry(".red:ab:rows", "6").containsEntry(".red:ab:found", "4").containsEntry(".red:ab:notFound", "1")
                .containsEntry(".red:ab:nullKey", "1")
                .containsEntry(".red:ba:rows", "6").containsEntry(".red:ba:found", "3").containsEntry(".red:ba:notFound", "3")
                .containsEntry(".red:ba:nullKey", "0");
        assertThat(d.path("run").path("score").asDouble()).isCloseTo(66.67, org.assertj.core.data.Offset.offset(0.01));
        assertThat(d.path("scores").path("ba").asDouble()).isEqualTo(50.0);

        long run = d.path("run").path("id").asLong();
        JsonNode orphans = rows(run, Map.of("column", "ab", "kind", "notFound"));
        assertThat(orphans.path("rows").size()).isEqualTo(1);
        assertThat(orphans.path("rows").get(0).get(0).asText()).isEqualTo("13");
        assertThat(rows(run, Map.of("column", "ab", "kind", "nullKey")).path("rows").get(0).get(0).asText()).isEqualTo("14");
        assertThat(rows(run, Map.of("column", "ba", "kind", "notFound")).path("rows").size()).isEqualTo(3);

        // the list shows the kind
        JsonNode list = body(mvc.perform(get("/api/projects/" + project + "/analyses").session(admin)).andExpect(status().isOk()));
        assertThat(list.path("analyses").get(0).path("kind").asText()).isEqualTo("redundancy");
    }

    @Test
    void redundancyAcrossConnectionsComparesTheKeysInDataQuality() throws Exception {
        Map<String, Object> a = analysis("Orders to clients", "redundancy", "ORDERS");
        a.put("redundancy", Map.of("connectionId", connectionB, "containerKind", "schema", "container", "PUBLIC", "table", "CLIENTS", "columnsA",
                List.of("CUSTOMER_ID"), "columnsB", List.of("CODE"), "directions", "AB"));
        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isCreated())).path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        // 1 and 1.00 are one key
        assertThat(figures(d)).containsEntry(".red:ab:rows", "6").containsEntry(".red:ab:found", "4").containsEntry(".red:ab:notFound", "1")
                .containsEntry(".red:ab:nullKey", "1").doesNotContainKey(".red:ba:rows");
        JsonNode orphans = rows(d.path("run").path("id").asLong(), Map.of("column", "ab", "kind", "notFound"));
        assertThat(orphans.path("rows").size()).isEqualTo(1);
        assertThat(orphans.path("rows").get(0).get(0).asText()).isEqualTo("13");
        assertThat(orphans.path("sql").asText()).startsWith("-- keys compared in Data Quality");
    }

    @Test
    void functionalDependencyStrengthAndConflicts() throws Exception {
        Map<String, Object> a = analysis("Address dependencies", "dependency", "CUSTOMERS");
        a.put("dependency", Map.of("pairs", List.of(Map.of("determinant", "POSTAL_CODE", "dependent", "CITY"), Map.of("determinant", "ID", "dependent",
                "CITY"))));
        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isCreated())).path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        String k = "POSTAL_CODE → CITY";
        assertThat(figures(d)).containsEntry(".rowCount", "6")
                .containsEntry(k + ".fd:skipped", "1").containsEntry(k + ".fd:determinants", "3").containsEntry(k + ".fd:pairs", "4")
                .containsEntry(k + ".fd:strength", "75").containsEntry(k + ".fd:conflicts", "1").containsEntry(k + ".fd:conflictRows", "2")
                .containsEntry("ID → CITY.fd:strength", "100").containsEntry("ID → CITY.fd:conflicts", "0");
        JsonNode largest = d.path("values").path(k).path("fd:largest");
        assertThat(largest.get(0).path("value").asText()).isEqualTo("200");
        assertThat(largest.get(0).path("count").asLong()).isEqualTo(2);
        assertThat(d.path("values").path(k).path("fd:split:0").toString()).contains("Beta", "Bravo");
        // the score: the mean strength
        assertThat(d.path("run").path("score").asDouble()).isEqualTo(87.5);

        JsonNode conflict = rows(d.path("run").path("id").asLong(), Map.of("column", k, "kind", "conflict", "value", "200"));
        assertThat(conflict.path("rows").size()).isEqualTo(2);
        JsonNode all = rows(d.path("run").path("id").asLong(), Map.of("column", k, "kind", "conflict"));
        assertThat(all.path("rows").size()).isEqualTo(2);

        // nulls as values: the customer without a postal code is one more determinant
        a.put("dependency", Map.of("pairs", List.of(Map.of("determinant", "POSTAL_CODE", "dependent", "CITY")), "includeNulls", true));
        send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/projects/" + project + "/analyses/" + id), admin, a)
                .andExpect(status().isOk());
        JsonNode d2 = runToEnd(id);
        assertThat(figures(d2)).containsEntry(k + ".fd:determinants", "4").containsEntry(k + ".fd:pairs", "5").containsEntry(k + ".fd:strength", "80")
                .doesNotContainKey(k + ".fd:skipped");
    }

    @Test
    void checksWhatEachKindNeeds() throws Exception {
        Map<String, Object> a = analysis("x", "redundancy", "ORDERS");
        send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isBadRequest());
        a.put("redundancy", Map.of("connectionId", connection, "containerKind", "schema", "container", "PUBLIC", "table", "CUSTOMERS", "columnsA",
                List.of("CUSTOMER_ID", "ID"), "columnsB", List.of("ID")));
        send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isBadRequest());
        Map<String, Object> f = analysis("y", "dependency", "CUSTOMERS");
        f.put("dependency", Map.of("pairs", List.of(Map.of("determinant", "CITY", "dependent", "CITY"))));
        send(post("/api/projects/" + project + "/analyses"), admin, f).andExpect(status().isBadRequest());
        send(post("/api/projects/" + project + "/analyses"), admin, analysis("z", "match", "CUSTOMERS")).andExpect(status().isBadRequest());
    }
}
