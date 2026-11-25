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

/** Match analyses (0.5.0) on H2: blocks, Try it, a run, its figures and groups, a group's rows with the master. */
class MatchApiTest extends ApiTest {
    static String url;
    MockHttpSession admin;
    long project;
    long connection;

    @BeforeEach
    void source() throws Exception {
        if (url == null) {
            url = "jdbc:h2:file:" + dataDir().resolve("matching").toAbsolutePath().toString().replace('\\', '/');
            try (Connection c = DriverManager.getConnection(url, "sa", "sa-password"); Statement s = c.createStatement()) {
                s.execute("""
                        CREATE TABLE contacts (id INT PRIMARY KEY, first_name VARCHAR(30), last_name VARCHAR(30), email VARCHAR(60), city VARCHAR(30),
                            updated DATE)""");
                // Anna Svensson three times (a typo, another address), Lars Berg twice (exact), Erik Svensson once
                s.execute("""
                        INSERT INTO contacts VALUES
                        (1, 'Anna', 'Svensson', 'anna.svensson@mail.se', 'Uppsala', DATE '2024-01-01'),
                        (2, 'Ana', 'Svensson', 'anna.svensson@mail.se', 'Uppsala', DATE '2026-05-01'),
                        (3, 'Anna', 'Svenson', 'anna.svenson@mail.se', NULL, DATE '2025-01-01'),
                        (4, 'Erik', 'Svensson', 'erik@telia.se', 'Lund', DATE '2025-01-01'),
                        (5, 'Lars', 'Berg', 'lars.berg@x.se', 'Malmö', DATE '2023-01-01'),
                        (6, 'Lars', 'Berg', 'lars.berg@x.se', 'Malmö', DATE '2024-01-01'),
                        (7, 'Maja', NULL, 'maja@x.se', 'Visby', DATE '2024-01-01')""");
            }
        }
        admin = admin();
        project = body(send(post("/api/admin/projects"), admin, Map.of("name", "Matching " + System.nanoTime())).andExpect(status().isCreated()))
                .path("id").asLong();
        connection = body(send(post("/api/projects/" + project + "/connections"), admin, Map.of("name", "h2", "form", "JDBC", "url", url, "driver", H2,
                "driverClass", "org.h2.Driver", "flavour", "SQL", "username", "sa", "password", "sa-password")).andExpect(status().isCreated()))
                .path("id").asLong();
    }

    Map<String, Object> analysis() {
        Map<String, Object> a = new HashMap<>();
        a.put("name", "Contacts duplicates");
        a.put("kind", "match");
        a.put("connectionId", connection);
        a.put("containerKind", "schema");
        a.put("container", "PUBLIC");
        a.put("table", "CONTACTS");
        a.put("match", Map.of("keyColumns", List.of("ID"), "dateColumn", "UPDATED",
                "blocking", List.of(Map.of("column", "LAST_NAME", "function", "doubleMetaphone")),
                "rules", List.of(Map.of("name", "person", "threshold", 0.85, "confident", 0.98, "columns", List.of(
                        Map.of("column", "FIRST_NAME", "function", "jaroWinkler", "weight", 1),
                        Map.of("column", "LAST_NAME", "function", "jaroWinkler", "weight", 1),
                        Map.of("column", "EMAIL", "function", "levenshtein", "weight", 2))))));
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

    @Test
    void blocksTryItRunGroupsAndAGroupsRows() throws Exception {
        JsonNode functions = body(mvc.perform(get("/api/match/functions").session(admin)).andExpect(status().isOk()));
        assertThat(functions.path("libraries").path("Apache Commons Codec").toString()).contains("doubleMetaphone", "cologne");
        assertThat(functions.path("libraries").path("Apache Commons Text").toString()).contains("jaroWinkler", "levenshtein");

        // the columns tell the key
        JsonNode cols = body(mvc.perform(get("/api/projects/" + project + "/connections/" + connection + "/columns?kind=schema&container=PUBLIC&table=CONTACTS")
                .session(admin)).andExpect(status().isOk()));
        assertThat(cols.get(0).path("primaryKey").asBoolean()).isTrue();
        assertThat(cols.get(1).path("primaryKey").asBoolean()).isFalse();

        // blocks: Svensson / Svenson one block of 4, Berg 2, Maja without a last name not blocked
        JsonNode blocks = body(send(post("/api/projects/" + project + "/match/blocks"), admin, analysis()).andExpect(status().isOk()));
        assertThat(blocks.path("rowsSampled").asInt()).isEqualTo(7);
        assertThat(blocks.path("blocks").asInt()).isEqualTo(2);
        assertThat(blocks.path("largest").asInt()).isEqualTo(4);
        assertThat(blocks.path("notBlocked").asInt()).isEqualTo(1);

        // Try it: the pairs with their values and the similarity of each column
        JsonNode tried = body(send(post("/api/projects/" + project + "/match/try"), admin, analysis()).andExpect(status().isOk()));
        assertThat(tried.path("matched").asInt()).isEqualTo(4);
        assertThat(tried.path("groups").asInt()).isEqualTo(2);
        assertThat(tried.path("pairs").get(0).path("a").has("EMAIL")).isTrue();
        assertThat(tried.path("pairs").get(0).path("similarities").get(0).size()).isEqualTo(3);

        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, analysis()).andExpect(status().isCreated())).path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        Map<String, String> f = new HashMap<>();
        d.path("results").forEach(r -> f.put(r.path("indicator").asText(), r.path("value").asText()));
        assertThat(f).containsEntry("rowCount", "7").containsEntry("match:rowsRead", "7").containsEntry("match:rowsInGroups", "5")
                .containsEntry("match:groups", "2").containsEntry("match:review", "1").containsEntry("match:rowsNotBlocked", "1")
                .containsEntry("match:blocks", "2");
        // the score: rows not in a group
        assertThat(d.path("run").path("score").asDouble()).isEqualTo(100.0 * 2 / 7, org.assertj.core.data.Offset.offset(0.001));
        assertThat(d.path("values").path("").path("match:groupSizes").toString()).contains("\"value\":\"3\",\"isNull\":false,\"hidden\":false,\"count\":1");

        long run = d.path("run").path("id").asLong();
        JsonNode groups = body(mvc.perform(get("/api/projects/" + project + "/runs/" + run + "/groups").session(admin)).andExpect(status().isOk()));
        assertThat(groups.path("total").asInt()).isEqualTo(2);
        assertThat(groups.path("review").asInt()).isEqualTo(1);
        JsonNode first = groups.path("groups").get(0);
        assertThat(first.path("size").asInt()).isEqualTo(3);
        assertThat(first.path("keys").toString()).isEqualTo("[[\"1\"],[\"2\"],[\"3\"]]");
        assertThat(body(mvc.perform(get("/api/projects/" + project + "/runs/" + run + "/groups?key=5").session(admin))).path("total").asInt()).isEqualTo(1);

        JsonNode rows = body(send(post("/api/projects/" + project + "/runs/" + run + "/groups/1/rows"), admin, null).andExpect(status().isOk()));
        assertThat(rows.path("rows").size()).isEqualTo(3);
        // the master: rows 1 and 2 are complete, 2 is the most recent
        assertThat(rows.path("master").asInt()).isEqualTo(1);
        assertThat(rows.path("pairs").toString()).contains("EMAIL");
    }
}
