package org.talaxia.dq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

import com.fasterxml.jackson.databind.JsonNode;

/** Sign-in, users, projects and roles, settings, backups and the audit log. */
class AdminApiTest extends ApiTest {

    long createUser(MockHttpSession admin, String username, boolean isAdmin) throws Exception {
        return body(send(post("/api/admin/users"), admin, Map.of("username", username, "displayName", username.toUpperCase(),
                "password", "password-123", "admin", isAdmin)).andExpect(status().isCreated())).path("id").asLong();
    }

    @Test
    void signInAndOut() throws Exception {
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"wrong-password\"}")).andExpect(status().isUnauthorized());
        // no CSRF token: refused
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"" + ADMIN_PASSWORD + "\"}")).andExpect(status().isForbidden());
        MockHttpSession admin = admin();
        mvc.perform(get("/api/auth/me").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("admin")).andExpect(jsonPath("$.admin").value(true));
        mvc.perform(get("/api/instance")).andExpect(status().isOk());
        mvc.perform(get("/api/version")).andExpect(status().isOk()).andExpect(jsonPath("$.version").value("dev"));
        send(post("/api/auth/logout"), admin, null).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").session(admin)).andExpect(status().isUnauthorized());
    }

    @Test
    void usersAndTheLastAdministrator() throws Exception {
        MockHttpSession admin = admin();
        long ann = createUser(admin, "ann.adm", false);
        send(post("/api/admin/users"), admin, Map.of("username", "ann.adm", "password", "password-123")).andExpect(status().isConflict());
        send(post("/api/admin/users"), admin, Map.of("username", "short", "password", "short")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("A password needs at least 10 characters."));

        // not an administrator: no administration
        MockHttpSession a = login("ann.adm", "password-123");
        mvc.perform(get("/api/admin/users").session(a)).andExpect(status().isForbidden());

        // one's own account stays enabled and administrator
        long me = body(mvc.perform(get("/api/auth/me").session(admin))).path("id").asLong();
        send(put("/api/admin/users/" + me), admin, Map.of("displayName", "Admin", "admin", false, "enabled", true)).andExpect(status().isConflict());

        // a disabled account is signed out at its next request
        send(put("/api/admin/users/" + ann), admin, Map.of("displayName", "Ann", "admin", false, "enabled", false)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").session(a)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"ann.adm\",\"password\":\"password-123\"}")).andExpect(status().isUnauthorized());

        // made administrator: at once, in the session it has
        send(put("/api/admin/users/" + ann), admin, Map.of("displayName", "Ann", "admin", false, "enabled", true)).andExpect(status().isOk());
        MockHttpSession a2 = login("ann.adm", "password-123");
        send(put("/api/admin/users/" + ann), admin, Map.of("displayName", "Ann", "admin", true, "enabled", true)).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").session(a2)).andExpect(status().isOk());

        // password: reset by an administrator, changed by the user
        send(post("/api/admin/users/" + ann + "/password"), admin, Map.of("password", "new-password-1")).andExpect(status().isNoContent());
        MockHttpSession a3 = login("ann.adm", "new-password-1");
        send(post("/api/auth/password"), a3, Map.of("currentPassword", "wrong", "newPassword", "another-pass-1")).andExpect(status().isBadRequest());
        send(post("/api/auth/password"), a3, Map.of("currentPassword", "new-password-1", "newPassword", "another-pass-1")).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").session(a3)).andExpect(status().isOk());
        login("ann.adm", "another-pass-1");
    }

    @Test
    void projectsAndRoles() throws Exception {
        MockHttpSession admin = admin();
        long steward = createUser(admin, "sam.steward", false);
        long viewer = createUser(admin, "vic.viewer", false);
        createUser(admin, "oz.outsider", false);
        long p = body(send(post("/api/admin/projects"), admin, Map.of("name", "Customer 360", "description", "CRM data")).andExpect(status().isCreated()))
                .path("id").asLong();
        send(post("/api/admin/projects"), admin, Map.of("name", "customer 360")).andExpect(status().isConflict());
        send(put("/api/admin/projects/" + p + "/members/" + steward), admin, Map.of("role", "STEWARD")).andExpect(status().isOk());
        send(put("/api/admin/projects/" + p + "/members/" + viewer), admin, Map.of("role", "VIEWER")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].username").value("sam.steward")).andExpect(jsonPath("$[1].role").value("VIEWER"));

        MockHttpSession s = login("sam.steward", "password-123");
        MockHttpSession v = login("vic.viewer", "password-123");
        MockHttpSession o = login("oz.outsider", "password-123");
        mvc.perform(get("/api/projects").session(s)).andExpect(jsonPath("$[0].name").value("Customer 360")).andExpect(jsonPath("$[0].role").value("STEWARD"));
        mvc.perform(get("/api/projects").session(v)).andExpect(jsonPath("$[0].role").value("VIEWER"));
        mvc.perform(get("/api/projects").session(o)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/projects/" + p).session(v)).andExpect(status().isOk()).andExpect(jsonPath("$.members.length()").value(2));
        mvc.perform(get("/api/projects/" + p).session(o)).andExpect(status().isNotFound());
        // connections: Data Stewards only
        mvc.perform(get("/api/projects/" + p + "/connections").session(s)).andExpect(status().isOk());
        mvc.perform(get("/api/projects/" + p + "/connections").session(v)).andExpect(status().isForbidden());
        mvc.perform(get("/api/projects/" + p + "/connections").session(o)).andExpect(status().isNotFound());

        // a role changed takes effect at once; removed: the project is gone for them
        send(put("/api/admin/projects/" + p + "/members/" + viewer), admin, Map.of("role", "STEWARD")).andExpect(status().isOk());
        mvc.perform(get("/api/projects/" + p + "/connections").session(v)).andExpect(status().isOk());
        send(delete("/api/admin/projects/" + p + "/members/" + viewer), admin, null).andExpect(status().isOk());
        mvc.perform(get("/api/projects/" + p).session(v)).andExpect(status().isNotFound());

        // archived: only administrators see it
        send(put("/api/admin/projects/" + p), admin, Map.of("name", "Customer 360", "archived", true)).andExpect(status().isOk());
        mvc.perform(get("/api/projects/" + p).session(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/projects").session(admin)).andExpect(status().isOk());
        send(put("/api/admin/projects/" + p), admin, Map.of("name", "Customer 360", "archived", false)).andExpect(status().isOk());
        mvc.perform(get("/api/projects/" + p).session(s)).andExpect(status().isOk());

        List<String> actions = actions(admin);
        assertThat(actions).contains("projects.created", "projects.memberAdded", "projects.roleChanged", "projects.memberRemoved",
                "projects.archived", "projects.restored");
    }

    @Test
    void settingsBackupsAndAudit() throws Exception {
        MockHttpSession admin = admin();
        mvc.perform(get("/api/admin/settings").session(admin)).andExpect(jsonPath("$.values.queriesPerAnalysis").value(4))
                .andExpect(jsonPath("$.values.frequencyValues").value(20));
        send(put("/api/admin/settings"), admin, Map.of("queriesPerAnalysis", 99)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Queries at a time per analysis: from 1 to 16."));
        send(put("/api/admin/settings"), admin, Map.of("instanceName", "Acme production", "queriesPerAnalysis", 6)).andExpect(status().isOk())
                .andExpect(jsonPath("$.values.queriesPerAnalysis").value(6));
        mvc.perform(get("/api/instance")).andExpect(jsonPath("$.name").value("Acme production"));

        JsonNode b = body(send(post("/api/admin/backups"), admin, null).andExpect(status().isCreated()));
        assertThat(Files.size(dataDir().resolve("backups").resolve(b.path("file").asText()))).isPositive();
        mvc.perform(get("/api/admin/backups").session(admin)).andExpect(jsonPath("$[0].file").exists());

        assertThat(actions(admin)).contains("settings.changed", "backup.made", "auth.signIn");
        mvc.perform(get("/api/admin/audit?action=settings.").session(admin)).andExpect(jsonPath("$[0].details.queriesPerAnalysis.to").value(6));
    }

    List<String> actions(MockHttpSession admin) throws Exception {
        JsonNode events = body(mvc.perform(get("/api/admin/audit?limit=500").session(admin)));
        return java.util.stream.StreamSupport.stream(events.spliterator(), false).map(e -> e.path("action").asText()).toList();
    }
}
