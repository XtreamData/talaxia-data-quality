package org.talaxia.dq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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

/** Business rules and table analyses (0.7.0) on H2: the libraries, Try it, a run, joins in one connection and across two, failing rows. */
class RulesApiTest extends ApiTest {
    static String url;
    static String urlB;
    MockHttpSession admin;
    long project;
    long connection;
    long connectionB;

    @BeforeEach
    void source() throws Exception {
        if (url == null) {
            String u = "jdbc:h2:file:" + dataDir().resolve("ruled").toAbsolutePath().toString().replace('\\', '/');
            String ub = "jdbc:h2:file:" + dataDir().resolve("ruled-b").toAbsolutePath().toString().replace('\\', '/');
            try (Connection c = DriverManager.getConnection(u, "sa", "sa-password"); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE customers (id INT PRIMARY KEY, status VARCHAR(10), birth_date DATE, email VARCHAR(40))");
                // 2: status in capitals; 3: no birth date; 4: born in the future, e-mail without @
                s.execute("""
                        INSERT INTO customers VALUES (1, 'active', DATE '1980-01-01', 'a@x.se'), (2, 'Active', DATE '1990-01-01', 'b@x.se'),
                        (3, 'active', NULL, 'c@x.se'), (4, 'blocked', DATE '2099-01-01', 'dx.se'), (5, 'inactive', DATE '1970-01-01', 'e@x.se'),
                        (6, 'active', DATE '1985-01-01', 'f@x.se')""");
                s.execute("CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT)");
                // 12: customer 9 doesn't exist; 13: no customer
                s.execute("INSERT INTO orders VALUES (10, 1), (11, 2), (12, 9), (13, NULL), (14, 5)");
            }
            try (Connection c = DriverManager.getConnection(ub, "sa", "sa-password"); Statement s = c.createStatement()) {
                s.execute("CREATE TABLE clients (code DECIMAL(10,2) PRIMARY KEY)");
                s.execute("INSERT INTO clients VALUES (1.00), (2.00), (3.00), (4.00), (5.00), (6.00)");
            }
            url = u;
            urlB = ub;
        }
        admin = admin();
        project = body(send(post("/api/admin/projects"), admin, Map.of("name", "Rules " + System.nanoTime())).andExpect(status().isCreated())).path("id").asLong();
        connection = conn("h2", url);
        connectionB = conn("h2-b", urlB);
    }

    long conn(String name, String u) throws Exception {
        return body(send(post("/api/projects/" + project + "/connections"), admin, Map.of("name", name, "form", "JDBC", "url", u, "driver", H2,
                "driverClass", "org.h2.Driver", "flavour", "SQL", "username", "sa", "password", "sa-password")).andExpect(status().isCreated()))
                .path("id").asLong();
    }

    String rule(String name, String condition, Map<String, Object> join) throws Exception {
        Map<String, Object> r = new HashMap<>();
        r.put("name", name);
        r.put("criticality", 4);
        if (condition != null) r.put("condition", condition);
        if (join != null) r.put("join", join);
        return body(send(post("/api/projects/" + project + "/rules"), admin, r).andExpect(status().isCreated())).path("ref").asText();
    }

    Map<String, Object> analysis(String name, String table, List<String> refs) {
        Map<String, Object> a = new HashMap<>();
        a.put("name", name);
        a.put("kind", "rules");
        a.put("connectionId", connection);
        a.put("containerKind", "schema");
        a.put("container", "PUBLIC");
        a.put("table", table);
        a.put("rules", Map.of("refs", refs));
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

    static Map<String, String> figures(JsonNode d) {
        Map<String, String> f = new HashMap<>();
        d.path("results").forEach(r -> f.put(r.path("column").asText() + "." + r.path("indicator").asText(),
                r.path("ok").asBoolean() ? r.path("value").asText() : "FAILED " + r.path("error").asText()));
        return f;
    }

    JsonNode failing(long run, String ref) throws Exception {
        return body(send(post("/api/projects/" + project + "/runs/" + run + "/rows"), admin, Map.of("column", ref, "kind", "failed")).andExpect(status().isOk()));
    }

    @Test
    void ruleOnOneTableTheLibrariesAndTryIt() throws Exception {
        // an installation rule, shared by every project
        String status = body(send(post("/api/admin/rules"), admin, Map.of("name", "Known status", "criticality", 5, "condition",
                "status IN ('active', 'inactive', 'blocked')")).andExpect(status().isCreated())).path("ref").asText();
        assertThat(status).startsWith("i:");
        String birth = rule("Born in the past", "birth_date <= CURRENT_DATE", null);
        String email = rule("E-mail has an @", "email LIKE '%@%'", null);
        JsonNode lib = body(mvc.perform(get("/api/projects/" + project + "/rules").session(admin)).andExpect(status().isOk()));
        assertThat(lib.path("installation").toString()).contains("Known status");
        assertThat(lib.path("project").size()).isEqualTo(2);

        // Try it: a row with an unknown birth date fails, as one in the future
        JsonNode tried = body(send(post("/api/projects/" + project + "/rules/try"), admin, Map.of("rule", Map.of("condition", "birth_date <= CURRENT_DATE"),
                "connectionId", connection, "containerKind", "schema", "container", "PUBLIC", "table", "CUSTOMERS")).andExpect(status().isOk()));
        assertThat(tried.path("rows").asLong()).isEqualTo(6);
        assertThat(tried.path("failed").asLong()).isEqualTo(2);
        assertThat(tried.path("failing").size()).isEqualTo(2);
        // one condition only
        send(post("/api/projects/" + project + "/rules"), admin, Map.of("name", "bad", "condition", "1 = 1; DROP TABLE customers"))
                .andExpect(status().isBadRequest());

        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, analysis("Customer rules", "CUSTOMERS", List.of(status, birth, email)))
                .andExpect(status().isCreated())).path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        assertThat(figures(d)).containsEntry(".rowCount", "6").containsEntry(status + ".rule:met", "5").containsEntry(status + ".rule:failed", "1")
                .containsEntry(birth + ".rule:failed", "2").containsEntry(email + ".rule:failed", "1").containsEntry(".rules:allMet", "3");
        // the score: rows that meet every rule
        assertThat(d.path("run").path("score").asDouble()).isEqualTo(50.0);
        assertThat(d.path("scores").path(birth).asDouble()).isCloseTo(66.67, org.assertj.core.data.Offset.offset(0.01));

        long run = d.path("run").path("id").asLong();
        JsonNode rows = failing(run, birth);
        assertThat(rows.path("rows").size()).isEqualTo(2);
        assertThat(failing(run, "").path("rows").size()).isEqualTo(3);

        // a rule in use can't be deleted; a copy of an installation rule is the project's
        send(delete("/api/admin/rules/" + status.substring(2)), admin, null).andExpect(status().isConflict());
        JsonNode copy = body(send(post("/api/projects/" + project + "/rules/copy"), admin, Map.of("ref", status)).andExpect(status().isCreated()));
        assertThat(copy.path("ref").asText()).startsWith("p:");
        assertThat(copy.path("copiedFrom").asText()).isEqualTo(status);
    }

    @Test
    void joinsInOneConnectionAndAcrossTwo() throws Exception {
        String exists = rule("Customer exists", null, Map.of("table", "CUSTOMERS", "columnsA", List.of("CUSTOMER_ID"), "columnsB", List.of("ID")));
        String active = rule("Customer is active", "b.status = 'active'", Map.of("table", "CUSTOMERS", "columnsA", List.of("CUSTOMER_ID"), "columnsB",
                List.of("ID")));
        String across = rule("Client exists", null, Map.of("connectionId", connectionB, "containerKind", "schema", "container", "PUBLIC", "table", "CLIENTS",
                "columnsA", List.of("CUSTOMER_ID"), "columnsB", List.of("CODE")));
        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, analysis("Order rules", "ORDERS", List.of(exists, active, across)))
                .andExpect(status().isCreated())).path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        // orders 10, 11, 14 have a customer; only 10's is active; 1 and 1.00 are one key across connections
        assertThat(figures(d)).containsEntry(exists + ".rule:met", "3").containsEntry(active + ".rule:met", "1").containsEntry(across + ".rule:met", "3")
                .containsEntry(across + ".rule:failed", "2").containsEntry(".rules:allMet", "1");
        long run = d.path("run").path("id").asLong();
        // across connections: the missing key (12) and the null one (13)
        assertThat(failing(run, across).path("rows").size()).isEqualTo(2);
        assertThat(failing(run, active).path("rows").size()).isEqualTo(4);
    }
}
