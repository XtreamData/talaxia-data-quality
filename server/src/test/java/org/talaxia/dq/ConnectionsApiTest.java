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
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;

import com.fasterxml.jackson.databind.JsonNode;

/** Connections: known and generic JDBC, passwords kept encrypted, the test and browsing through a driver from the studio. */
class ConnectionsApiTest extends ApiTest {

    @Autowired
    JdbcClient db;

    long project(MockHttpSession admin, String name) throws Exception {
        return body(send(post("/api/admin/projects"), admin, Map.of("name", name)).andExpect(status().isCreated())).path("id").asLong();
    }

    @Test
    void knownDatabaseWithAPasswordThatNeverComesBack() throws Exception {
        MockHttpSession admin = admin();
        long p = project(admin, "Known databases");
        Map<String, Object> c = new HashMap<>(Map.of("name", "crm_postgres", "form", "KNOWN", "databaseType", "postgresql", "host", "crm-db.acme.local",
                "database", "crm", "username", "dq_reader", "password", "s3cret-Pass", "label", "PROD"));
        JsonNode created = body(send(post("/api/projects/" + p + "/connections"), admin, c).andExpect(status().isCreated()));
        long id = created.path("id").asLong();
        assertThat(created.path("url").asText()).isEqualTo("jdbc:postgresql://crm-db.acme.local:5432/crm");
        assertThat(created.path("driver").asText()).isEqualTo("org.postgresql:postgresql:42.7.11");
        assertThat(created.path("flavour").asText()).isEqualTo("PostgreSQL");
        assertThat(created.path("hasPassword").asBoolean()).isTrue();
        assertThat(created.has("password")).isFalse();
        assertThat(created.toString()).doesNotContain("s3cret-Pass");

        String stored = db.sql("SELECT password_enc FROM connections WHERE id = ?").param(id).query(String.class).single();
        assertThat(stored).startsWith("v1:").doesNotContain("s3cret-Pass");

        // the same name again; wrong values
        send(post("/api/projects/" + p + "/connections"), admin, c).andExpect(status().isConflict());
        Map<String, Object> bad = new HashMap<>(c);
        bad.put("name", "other");
        bad.put("database", "crm;drop");
        send(post("/api/projects/" + p + "/connections"), admin, bad).andExpect(status().isBadRequest());

        // a change without a password keeps it; an empty one removes it
        c.remove("password");
        c.put("port", 5433);
        send(put("/api/projects/" + p + "/connections/" + id), admin, c).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("jdbc:postgresql://crm-db.acme.local:5433/crm")).andExpect(jsonPath("$.hasPassword").value(true));
        c.put("password", "");
        send(put("/api/projects/" + p + "/connections/" + id), admin, c).andExpect(status().isOk()).andExpect(jsonPath("$.hasPassword").value(false));

        // the audit log says a password changed, never which
        String audit = mvc.perform(get("/api/admin/audit?action=connections.").session(admin)).andReturn().getResponse().getContentAsString();
        assertThat(audit).contains("connections.created", "connections.changed", "\"password\":\"removed\"").doesNotContain("s3cret-Pass");

        send(delete("/api/projects/" + p + "/connections/" + id), admin, null).andExpect(status().isNoContent());
        mvc.perform(get("/api/projects/" + p + "/connections/" + id).session(admin)).andExpect(status().isNotFound());
    }

    @Test
    void genericJdbcThroughADriverFromTheStudio() throws Exception {
        String file = dataDir().resolve("source").toAbsolutePath().toString().replace('\\', '/');
        String url = "jdbc:h2:file:" + file;
        try (Connection c = DriverManager.getConnection(url, "sa", "sa-password"); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS customers (customer_id INT PRIMARY KEY, email VARCHAR(120), birth_date DATE NOT NULL)");
        }
        MockHttpSession admin = admin();
        long p = project(admin, "Generic JDBC");
        Map<String, Object> c = new HashMap<>(Map.of("name", "warehouse_h2", "form", "JDBC", "url", url, "driver", H2, "driverClass", "org.h2.Driver",
                "flavour", "SQL", "username", "sa", "password", "sa-password"));

        // the unsaved form's test
        send(post("/api/projects/" + p + "/connections/test"), admin, c).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.product").value("H2"));
        int downloads = driverDownloads;

        long id = body(send(post("/api/projects/" + p + "/connections"), admin, c).andExpect(status().isCreated())).path("id").asLong();
        send(post("/api/projects/" + p + "/connections/" + id + "/test"), admin, null).andExpect(jsonPath("$.ok").value(true));
        // the driver is kept: fetched once
        assertThat(driverDownloads).isEqualTo(downloads);
        mvc.perform(get("/api/projects/" + p + "/connections/" + id).session(admin)).andExpect(jsonPath("$.testOk").value(true))
                .andExpect(jsonPath("$.flavourLabel").value("Generic SQL"));

        JsonNode containers = body(mvc.perform(get("/api/projects/" + p + "/connections/" + id + "/containers").session(admin)).andExpect(status().isOk()));
        assertThat(containers.path("kind").asText()).isEqualTo("schema");
        assertThat(containers.path("current").asText()).isEqualTo("PUBLIC");
        mvc.perform(get("/api/projects/" + p + "/connections/" + id + "/tables?kind=schema&container=PUBLIC").session(admin))
                .andExpect(jsonPath("$[0].name").value("CUSTOMERS"));
        mvc.perform(get("/api/projects/" + p + "/connections/" + id + "/columns?kind=schema&container=PUBLIC&table=CUSTOMERS").session(admin))
                .andExpect(jsonPath("$[1].name").value("EMAIL")).andExpect(jsonPath("$[1].nullable").value(true))
                .andExpect(jsonPath("$[2].nullable").value(false));

        // the test of the unsaved form uses the stored password when none is typed
        Map<String, Object> form = new HashMap<>(c);
        form.remove("password");
        form.put("id", id);
        send(post("/api/projects/" + p + "/connections/test"), admin, form).andExpect(jsonPath("$.ok").value(true));

        // a wrong password: the database's words
        form.put("password", "wrong");
        send(post("/api/projects/" + p + "/connections/test"), admin, form).andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Wrong user name or password")));

        // a driver the studio does not have
        Map<String, Object> missing = new HashMap<>(c);
        missing.put("driver", "org.example:nothing:1.0");
        send(post("/api/projects/" + p + "/connections/test"), admin, missing).andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("The studio has no driver org.example:nothing:1.0")));

        // browsing a broken connection: 502 with the reason
        Map<String, Object> broken = new HashMap<>(c);
        broken.put("name", "broken");
        broken.put("url", "jdbc:h2:tcp://127.0.0.1:1/none");
        long bid = body(send(post("/api/projects/" + p + "/connections"), admin, broken).andExpect(status().isCreated())).path("id").asLong();
        mvc.perform(get("/api/projects/" + p + "/connections/" + bid + "/containers").session(admin)).andExpect(status().isBadGateway());
    }

    @Test
    void theDialogsLists() throws Exception {
        MockHttpSession admin = admin();
        mvc.perform(get("/api/catalog").session(admin)).andExpect(jsonPath("$.databases[0].id").value("postgresql"))
                .andExpect(jsonPath("$.flavours[?(@.id == 'Microsoft SQL Server')].regex").value(false));
        JsonNode d = body(mvc.perform(get("/api/drivers").session(admin)).andExpect(status().isOk()));
        assertThat(d.path("studio").path("ok").asBoolean()).isTrue();
        assertThat(d.path("drivers").toString()).contains("com.ibm.db2:jcc:11.5.9.0", "org.postgresql:postgresql:42.7.11");
    }
}
