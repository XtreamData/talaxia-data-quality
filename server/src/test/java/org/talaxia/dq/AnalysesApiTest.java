package org.talaxia.dq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Column analyses on an H2 table through the generic SQL of the indicator library: create, run, results, scores,
 * Counts only, the row filter, versions, failed indicators, who may do what.
 */
class AnalysesApiTest extends ApiTest {
    static String url;
    MockHttpSession admin;
    long project;
    long connection;

    @BeforeEach
    void source() throws Exception {
        if (url == null) {
            url = "jdbc:h2:file:" + dataDir().resolve("profiled").toAbsolutePath().toString().replace('\\', '/');
            try (Connection c = DriverManager.getConnection(url, "sa", "sa-password"); Statement s = c.createStatement()) {
                s.execute("""
                        CREATE TABLE people (id INT PRIMARY KEY, email VARCHAR(60), amount DECIMAL(10,2), born DATE, status VARCHAR(10) DEFAULT 'new')""");
                // 10 rows: email 2 nulls, 2 blanks, 'a@x.se' twice; amount 1 null; status default 'new' 3 times
                s.execute("""
                        INSERT INTO people VALUES
                        (1, 'a@x.se',      10.00, DATE '1980-01-01', 'new'),
                        (2, 'a@x.se',      20.00, DATE '1990-06-15', 'new'),
                        (3, 'bb@y.com',    30.00, DATE '1975-03-03', 'active'),
                        (4, NULL,          40.00, NULL,              'active'),
                        (5, '',            50.00, DATE '2001-12-31', 'new'),
                        (6, '   ',         NULL,  DATE '1969-07-20', 'active'),
                        (7, 'cccc@zz.org', 70.00, DATE '1985-05-05', 'blocked'),
                        (8, NULL,          80.00, DATE '1999-09-09', 'active'),
                        (9, 'd@x.se',      90.00, DATE '1950-02-02', 'active'),
                        (10, 'e@x.se',    100.00, DATE '2010-10-10', 'active')""");
            }
        }
        admin = admin();
        project = body(send(post("/api/admin/projects"), admin, Map.of("name", "Profiling " + System.nanoTime())).andExpect(status().isCreated()))
                .path("id").asLong();
        connection = body(send(post("/api/projects/" + project + "/connections"), admin, Map.of("name", "h2", "form", "JDBC", "url", url, "driver", H2,
                "driverClass", "org.h2.Driver", "flavour", "SQL", "username", "sa", "password", "sa-password")).andExpect(status().isCreated()))
                .path("id").asLong();
    }

    Map<String, Object> column(String name, String kind, List<String> indicators) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", name);
        c.put("type", kind.equals("TEXT") ? "VARCHAR" : kind.equals("NUMBER") ? "DECIMAL" : "DATE");
        c.put("kind", kind);
        c.put("indicators", indicators);
        return c;
    }

    Map<String, Object> analysis(String name, List<Map<String, Object>> columns) {
        Map<String, Object> a = new HashMap<>();
        a.put("name", name);
        a.put("connectionId", connection);
        a.put("containerKind", "schema");
        a.put("container", "PUBLIC");
        a.put("table", "PEOPLE");
        a.put("columns", columns);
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
            out.put(r.path("column").asText() + "." + r.path("indicator").asText(), r.path("ok").asBoolean() ? r.path("value").asText(null) : "FAILED");
        }
        return out;
    }

    @Test
    void profilesTheColumnsWithTheLibrarysSql() throws Exception {
        JsonNode ind = body(mvc.perform(get("/api/indicators?flavour=SQL").session(admin)).andExpect(status().isOk()));
        assertThat(ind.path("groups").size()).isEqualTo(7);
        assertThat(ind.path("groups").get(0).path("indicators").toString()).contains("Null count");

        Map<String, Object> email = column("EMAIL", "TEXT", List.of("nullCount", "blankCount", "distinctCount", "uniqueCount", "duplicateCount",
                "minLength", "maxLength", "avgLength", "minLengthWithBlankAndNull", "avgLengthWithBlankAndNull", "frequencyTable"));
        Map<String, Object> amount = column("AMOUNT", "NUMBER", List.of("nullCount", "minimum", "maximum", "mean", "sum", "median", "range"));
        Map<String, Object> born = column("BORN", "DATE", List.of("nullCount", "minimum", "maximum"));
        Map<String, Object> status = column("STATUS", "TEXT", List.of("defaultValueCount", "frequencyTable", "lowFrequencyTable"));
        status.put("defaultValue", "new");
        status.put("countsOnly", true);
        JsonNode created = body(send(post("/api/projects/" + project + "/analyses"), admin, analysis("People", List.of(email, amount, born, status)))
                .andExpect(status().isCreated()));
        long id = created.path("id").asLong();
        assertThat(created.path("version").asInt()).isEqualTo(1);
        assertThat(created.path("definition").path("frequencyValues").asInt()).isEqualTo(20);

        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        assertThat(d.path("run").path("rowCount").asLong()).isEqualTo(10);
        assertThat(d.path("run").path("product").asText()).startsWith("H2");
        Map<String, String> f = figures(d);
        assertThat(f).containsEntry(".rowCount", "10")
                .containsEntry("EMAIL.nullCount", "2").containsEntry("EMAIL.blankCount", "2")
                // NULL is a value for DISTINCT and GROUP BY, as in tdq-studio-se: a@x.se, bb, '', '   ', cccc, d, e, NULL
                .containsEntry("EMAIL.distinctCount", "8").containsEntry("EMAIL.duplicateCount", "2").containsEntry("EMAIL.uniqueCount", "6")
                .containsEntry("EMAIL.minLength", "6").containsEntry("EMAIL.maxLength", "11")
                // (6+6+8+11+6+6) / 6
                .containsEntry("EMAIL.avgLength", "7.166667")
                .containsEntry("EMAIL.minLengthWithBlankAndNull", "0")
                // (43 + 0 + 3) / 10
                .containsEntry("EMAIL.avgLengthWithBlankAndNull", "4.6")
                .containsEntry("AMOUNT.nullCount", "1").containsEntry("AMOUNT.minimum", "10.00").containsEntry("AMOUNT.maximum", "100.00")
                .containsEntry("AMOUNT.sum", "490.00").containsEntry("AMOUNT.mean", "54.444444").containsEntry("AMOUNT.median", "50")
                .containsEntry("AMOUNT.range", "90")
                .containsEntry("BORN.nullCount", "1").containsEntry("BORN.minimum", "1950-02-02")
                .containsEntry("BORN.maximum", "2010-10-10")
                .containsEntry("STATUS.defaultValueCount", "3");
        // the SQL that gave each figure is kept
        JsonNode nulls = find(d.path("results"), "EMAIL", "nullCount");
        assertThat(nulls.path("sql").asText()).isEqualTo("SELECT COUNT(*) FROM \"PUBLIC\".\"PEOPLE\" WHERE \"EMAIL\" IS NULL");

        // the frequency table: values and counts; Counts only keeps counts, no values
        JsonNode top = d.path("values").path("EMAIL").path("frequencyTable");
        // a@x.se and NULL both twice (their order is the database's), then the others once
        List<String> firstTwo = new ArrayList<>();
        for (int k = 0; k < 2; k++) {
            assertThat(top.get(k).path("count").asLong()).isEqualTo(2);
            firstTwo.add(top.get(k).path("isNull").asBoolean() ? "(null)" : top.get(k).path("value").asText());
        }
        assertThat(firstTwo).containsExactlyInAnyOrder("a@x.se", "(null)");
        assertThat(top.size()).isEqualTo(8);
        JsonNode statusTop = d.path("values").path("STATUS").path("frequencyTable");
        assertThat(statusTop.get(0).path("count").asLong()).isEqualTo(6);
        assertThat(statusTop.get(0).path("hidden").asBoolean()).isTrue();
        assertThat(statusTop.toString()).doesNotContain("active", "blocked");
        assertThat(d.path("values").path("STATUS").path("lowFrequencyTable").get(0).path("count").asLong()).isEqualTo(1);

        // score: EMAIL 6 of 10 pass (2 nulls, 2 blanks), AMOUNT 9, BORN 9; STATUS has no null count: not scored
        assertThat(d.path("scores").path("EMAIL").asDouble()).isEqualTo(60.0);
        assertThat(d.path("scores").path("").asDouble()).isEqualTo(80.0);
        assertThat(d.path("run").path("score").asDouble()).isEqualTo(80.0);

        // the list shows the last run
        JsonNode list = body(mvc.perform(get("/api/projects/" + project + "/analyses").session(admin)).andExpect(status().isOk()));
        assertThat(list.path("analyses").get(0).path("lastRun").path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(list.path("analyses").get(0).path("recent").toString()).isEqualTo("[\"SUCCEEDED\"]");
        assertThat(list.path("runs").path("succeeded").asLong()).isEqualTo(1);

        // a row filter: a new version, and the figures of the filtered rows
        Map<String, Object> changed = analysis("People", List.of(email));
        changed.put("rowFilter", "ID <= 5");
        JsonNode v2 = body(send(put("/api/projects/" + project + "/analyses/" + id), admin, changed).andExpect(status().isOk()));
        assertThat(v2.path("version").asInt()).isEqualTo(2);
        JsonNode d2 = runToEnd(id);
        assertThat(d2.path("run").path("version").asInt()).isEqualTo(2);
        assertThat(figures(d2)).containsEntry(".rowCount", "5").containsEntry("EMAIL.nullCount", "1").containsEntry("EMAIL.blankCount", "1");
        assertThat(find(d2.path("results"), "EMAIL", "nullCount").path("sql").asText()).endsWith("AND (ID <= 5)");

        // the first run still shows what version 1 ran
        JsonNode runs = body(mvc.perform(get("/api/projects/" + project + "/analyses/" + id + "/runs").session(admin)).andExpect(status().isOk()));
        assertThat(runs.size()).isEqualTo(2);
        long first = runs.get(1).path("id").asLong();
        JsonNode old = body(mvc.perform(get("/api/projects/" + project + "/runs/" + first).session(admin)));
        assertThat(old.path("definition").path("columns").size()).isEqualTo(4);

        // the connection is in use: it can't be deleted
        send(delete("/api/projects/" + project + "/connections/" + connection), admin, null).andExpect(status().isConflict());
        mvc.perform(get("/api/projects/" + project + "/connections/" + connection).session(admin)).andExpect(jsonPath("$.usedBy").value(1));
    }

    @Test
    void aFailedIndicatorFailsTheRunAndKeepsTheOthers() throws Exception {
        Map<String, Object> a = analysis("Broken filter", List.of(column("EMAIL", "TEXT", List.of("nullCount", "blankCount"))));
        a.put("rowFilter", "NO_SUCH_COLUMN = 1");
        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, a).andExpect(status().isCreated())).path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).isEqualTo("FAILED");
        assertThat(d.path("run").path("message").asText()).isEqualTo("3 indicators failed.");
        assertThat(find(d.path("results"), "EMAIL", "nullCount").path("error").asText()).contains("NO_SUCH_COLUMN");
        assertThat(d.path("run").path("queriesFailed").asInt()).isEqualTo(3);

        // a database that can't be reached: the run fails with the reason
        Map<String, Object> broken = new HashMap<>(Map.of("name", "down", "form", "JDBC", "url", "jdbc:h2:tcp://127.0.0.1:1/none", "driver", H2,
                "driverClass", "org.h2.Driver", "flavour", "SQL"));
        long down = body(send(post("/api/projects/" + project + "/connections"), admin, broken).andExpect(status().isCreated())).path("id").asLong();
        Map<String, Object> b = analysis("Down", List.of(column("EMAIL", "TEXT", List.of("nullCount"))));
        b.put("connectionId", down);
        long bid = body(send(post("/api/projects/" + project + "/analyses"), admin, b).andExpect(status().isCreated())).path("id").asLong();
        JsonNode db = runToEnd(bid);
        assertThat(db.path("run").path("status").asText()).isEqualTo("FAILED");
        assertThat(db.path("run").path("message").asText()).isNotBlank();
    }

    @Test
    void checksWhatADataStewardSends() throws Exception {
        String path = "/api/projects/" + project + "/analyses";
        send(post(path), admin, analysis("x", List.of(column("AMOUNT", "NUMBER", List.of("minLength"))))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Minimal length is not for AMOUNT (number)."));
        send(post(path), admin, analysis("x", List.of(column("STATUS", "TEXT", List.of("defaultValueCount"))))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Default value count on STATUS needs the default value."));
        Map<String, Object> f = analysis("x", List.of(column("EMAIL", "TEXT", List.of("nullCount"))));
        f.put("rowFilter", "1=1; DROP TABLE PEOPLE");
        send(post(path), admin, f).andExpect(status().isBadRequest());
        send(post(path), admin, analysis("x", List.of())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Choose at least one column."));
        send(post(path), admin, analysis("x", List.of(column("EMAIL", "TEXT", List.of("nope"))))).andExpect(status().isBadRequest());

        // folders, moving, duplicating
        Map<String, Object> ok = analysis("Customers", List.of(column("EMAIL", "TEXT", List.of("nullCount"))));
        ok.put("folder", " CRM / Weekly ");
        JsonNode a = body(send(post(path), admin, ok).andExpect(status().isCreated()));
        assertThat(a.path("folder").asText()).isEqualTo("CRM/Weekly");
        send(post(path), admin, ok).andExpect(status().isConflict());
        long id = a.path("id").asLong();
        JsonNode moved = body(send(post(path + "/" + id + "/move"), admin, Map.of("folder", "Archive")).andExpect(status().isOk()));
        assertThat(moved.path("folder").asText()).isEqualTo("Archive");
        assertThat(moved.path("version").asInt()).isEqualTo(1);
        JsonNode copy = body(send(post(path + "/" + id + "/duplicate"), admin, null).andExpect(status().isCreated()));
        assertThat(copy.path("name").asText()).isEqualTo("Customers (copy)");
        send(delete(path + "/" + copy.path("id").asLong()), admin, null).andExpect(status().isNoContent());
    }

    @Test
    void viewersSeeResultsAndDoNotRun() throws Exception {
        long id = body(send(post("/api/projects/" + project + "/analyses"), admin,
                analysis("Seen", List.of(column("EMAIL", "TEXT", List.of("nullCount"))))).andExpect(status().isCreated())).path("id").asLong();
        long run = runToEnd(id).path("run").path("id").asLong();
        String name = "viewer" + System.nanoTime();
        long user = body(send(post("/api/admin/users"), admin, Map.of("username", name, "displayName", "Vera Viewer", "password", "viewer-password-1",
                "admin", false)).andExpect(status().isCreated())).path("id").asLong();
        send(put("/api/admin/projects/" + project + "/members/" + user), admin, Map.of("role", "VIEWER")).andExpect(status().isOk());
        MockHttpSession viewer = login(name, "viewer-password-1");

        mvc.perform(get("/api/projects/" + project + "/analyses").session(viewer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.analyses[0].name").value("Seen"));
        mvc.perform(get("/api/projects/" + project + "/runs/" + run).session(viewer)).andExpect(status().isOk());
        send(post("/api/projects/" + project + "/analyses/" + id + "/runs"), viewer, null).andExpect(status().isForbidden());
        send(delete("/api/projects/" + project + "/analyses/" + id), viewer, null).andExpect(status().isForbidden());
        send(post("/api/projects/" + project + "/analyses"), viewer, analysis("No", List.of(column("EMAIL", "TEXT", List.of()))))
                .andExpect(status().isForbidden());

        // the audit log has the run
        JsonNode audit = body(mvc.perform(get("/api/admin/audit?q=runs.started").session(admin)));
        List<String> actions = new ArrayList<>();
        audit.forEach(e -> actions.add(e.path("action").asText()));
        assertThat(actions).contains("runs.started");
    }

    @Test
    void patternsShapesDatesAndTheRowsBehindAFigure() throws Exception {
        // the library: system patterns read-only, the project's own
        JsonNode lib = body(mvc.perform(get("/api/projects/" + project + "/patterns").session(admin)).andExpect(status().isOk()));
        assertThat(lib.path("system").size()).isEqualTo(85);
        String email = null;
        for (JsonNode p : lib.path("system")) if (p.path("name").asText().equals("Email Address")) email = p.path("ref").asText();
        assertThat(email).isEqualTo("sys:internet/Email Address");
        send(post("/api/projects/" + project + "/patterns"), admin, Map.of("name", "Bad", "kind", "REGEX", "expressions", Map.of("SQL", "[a-")))
                .andExpect(status().isBadRequest());
        JsonNode se = body(send(post("/api/projects/" + project + "/patterns"), admin,
                Map.of("name", "Swedish domain", "kind", "REGEX", "expressions", Map.of("SQL", "\\.se$"))).andExpect(status().isCreated()));
        String mine = se.path("ref").asText();
        // the tester checks as Data Quality does
        JsonNode t = body(send(post("/api/patterns/test"), admin, Map.of("kind", "REGEX", "expression", "\\.se$", "values", List.of("a@x.se", "b@y.com"))));
        assertThat(t.get(0).path("matches").asBoolean()).isTrue();
        assertThat(t.get(1).path("matches").asBoolean()).isFalse();

        Map<String, Object> e = column("EMAIL", "TEXT", List.of("nullCount", "blankCount", "patternFrequencyTable"));
        e.put("patterns", List.of(email, mine, "sys:internet/Email Gmail from Google"));
        Map<String, Object> born = column("BORN", "DATE", List.of("yearFrequencyTable", "monthFrequencyTable"));
        long id = body(send(post("/api/projects/" + project + "/analyses"), admin, analysis("Shapes", List.of(e, born))).andExpect(status().isCreated()))
                .path("id").asLong();
        JsonNode d = runToEnd(id);
        assertThat(d.path("run").path("status").asText()).as(d.toString()).isEqualTo("SUCCEEDED");
        Map<String, String> f = figures(d);
        // 6 values not null nor blank: a@x.se twice, bb@y.com, cccc@zz.org, d@x.se, e@x.se; all well formed, 4 Swedish
        assertThat(f).containsEntry("EMAIL.match:" + email, "6").containsEntry("EMAIL.nomatch:" + email, "0")
                .containsEntry("EMAIL.match:" + mine, "4").containsEntry("EMAIL.nomatch:" + mine, "2")
                .containsEntry("EMAIL.match:sys:internet/Email Gmail from Google", "0");
        // the generic SQL has no regular expressions: Data Quality checks the distinct values itself
        assertThat(find(d.path("results"), "EMAIL", "match:" + mine).path("sql").asText()).startsWith("-- checked in Data Quality");
        assertThat(find(d.path("results"), "EMAIL", "match:sys:internet/Email Gmail from Google").path("sql").asText()).contains("LIKE '%@gmail.com'");
        // score: 2 nulls, 2 blanks, and the values matching none of the patterns (Email Address: none) → 6 of 10
        assertThat(d.path("scores").path("EMAIL").asDouble()).isEqualTo(60.0);
        assertThat(d.path("values").path("EMAIL").path("patternFrequencyTable").toString()).contains("\"a@a.aa\"", "\"aaaa@aa.aaa\"");
        assertThat(d.path("values").path("BORN").path("yearFrequencyTable").toString()).contains("\"value\":\"1980\"");
        assertThat(d.path("values").path("BORN").path("monthFrequencyTable").toString()).contains("\"value\":\"199006\"");

        // the rows behind figures, fetched live
        long run = d.path("run").path("id").asLong();
        String rows = "/api/projects/" + project + "/runs/" + run + "/rows";
        JsonNode nulls = body(send(post(rows), admin, Map.of("column", "EMAIL", "kind", "null")).andExpect(status().isOk()));
        assertThat(nulls.path("rows").size()).isEqualTo(2);
        assertThat(nulls.path("columns").toString()).isEqualTo("[\"EMAIL\",\"BORN\"]");
        JsonNode notSe = body(send(post(rows), admin, Map.of("column", "EMAIL", "kind", "nomatch", "pattern", mine, "allColumns", true)));
        assertThat(notSe.path("rows").size()).isEqualTo(2);
        assertThat(notSe.path("columns").size()).isEqualTo(5);
        assertThat(notSe.path("sql").asText()).startsWith("-- the rows are checked in Data Quality");
        JsonNode dup = body(send(post(rows), admin, Map.of("column", "EMAIL", "kind", "duplicate")));
        assertThat(dup.path("rows").size()).isEqualTo(2); // a@x.se twice (NULL never equals NULL in IN)
        JsonNode shape = body(send(post(rows), admin, Map.of("column", "EMAIL", "kind", "value", "indicator", "patternFrequencyTable", "value", "a@a.aa")));
        assertThat(shape.path("rows").size()).isEqualTo(4);
        JsonNode year = body(send(post(rows), admin, Map.of("column", "BORN", "kind", "value", "indicator", "yearFrequencyTable", "value", "1980")));
        assertThat(year.path("rows").size()).isEqualTo(1);

        // a pattern in use can't be deleted; an unknown one can't be chosen
        send(delete("/api/projects/" + project + "/patterns/" + se.path("id").asLong()), admin, null).andExpect(status().isConflict());
        Map<String, Object> wrong = column("EMAIL", "TEXT", List.of());
        wrong.put("patterns", List.of("p:999999"));
        send(post("/api/projects/" + project + "/analyses"), admin, analysis("Wrong", List.of(wrong))).andExpect(status().isBadRequest());
    }

    static JsonNode find(JsonNode results, String column, String indicator) {
        for (JsonNode r : results) if (r.path("column").asText().equals(column) && r.path("indicator").asText().equals(indicator)) return r;
        throw new AssertionError("No " + column + "." + indicator + " in " + results);
    }
}
