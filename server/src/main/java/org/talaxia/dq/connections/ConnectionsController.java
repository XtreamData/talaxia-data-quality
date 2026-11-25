package org.talaxia.dq.connections;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.audit.Audit;
import org.talaxia.dq.projects.ProjectAccess;

/**
 * A project's connections: Data Stewards and administrators only (Viewers see results, not connections). Passwords go
 * in, never out.
 *
 * <pre>
 * GET    /api/projects/{p}/connections                   POST /api/projects/{p}/connections {Body}
 * GET    /api/projects/{p}/connections/{id}              PUT  /api/projects/{p}/connections/{id} {Body}
 * DELETE /api/projects/{p}/connections/{id}
 * POST   /api/projects/{p}/connections/test {Body, id?}  the unsaved values (id: the stored password when none is given)
 * POST   /api/projects/{p}/connections/{id}/test         the saved connection; the result is kept
 * GET    /api/projects/{p}/connections/{id}/containers   schemas (or catalogs)
 * GET    /api/projects/{p}/connections/{id}/tables?kind=&amp;container=
 * GET    /api/projects/{p}/connections/{id}/columns?kind=&amp;container=&amp;table=
 * </pre>
 */
@RestController
@RequestMapping("/api/projects/{projectId}/connections")
public class ConnectionsController {

    /** A connection as Data Stewards see it: no password, only whether there is one. */
    public record View(long id, String name, Connections.Form form, String databaseType, String host, Integer port, String database,
            String schema, String url, String driver, String driverClass, String flavour, String flavourLabel, boolean regex, String username,
            boolean hasPassword, String label, String createdAt, String createdBy, String updatedAt, String updatedBy, String testedAt,
            Boolean testOk, String testMessage, long usedBy) {
        static View of(Connections.Stored s) {
            return of(s, 0);
        }

        static View of(Connections.Stored s, long usedBy) {
            Catalog.Flavour f = Catalog.flavour(s.flavour()).orElse(new Catalog.Flavour(s.flavour(), s.flavour(), false));
            return new View(s.id(), s.name(), s.form(), s.databaseType(), s.host(), s.port(), s.database(), s.schema(), s.url(), s.driver(),
                    s.driverClass(), s.flavour(), f.label(), f.regex(), s.username(), s.passwordEnc() != null, s.label(), s.createdAt(), s.createdBy(),
                    s.updatedAt(), s.updatedBy(), s.testedAt(), s.testOk(), s.testMessage(), usedBy);
        }
    }

    /** The test of unsaved values: the form's values, and the connection they change (for its stored password). */
    public record TestBody(Long id, String name, Connections.Form form, String databaseType, String host, Integer port, String database,
            String schema, String url, String driver, String driverClass, String flavour, String username, String password, String label) {
        Connections.Body body() {
            return new Connections.Body(name == null || name.isBlank() ? "test" : name, form, databaseType, host, port, database, schema, url, driver,
                    driverClass, flavour, username, password, label);
        }
    }

    private final ProjectAccess access;
    private final Connections connections;
    private final Secrets secrets;
    private final Jdbc jdbc;
    private final Audit audit;
    private final org.talaxia.dq.analyses.Analyses analyses;

    public ConnectionsController(ProjectAccess access, Connections connections, Secrets secrets, Jdbc jdbc, Audit audit,
            org.talaxia.dq.analyses.Analyses analyses) {
        this.analyses = analyses;
        this.access = access;
        this.connections = connections;
        this.secrets = secrets;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping
    public List<View> list(@PathVariable long projectId, Principal principal) {
        access.steward(projectId, principal);
        return connections.of(projectId).stream().map(c -> View.of(c, analyses.usingConnection(c.id()))).toList();
    }

    @GetMapping("/{id}")
    public View one(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        return View.of(stored(projectId, id), analyses.usingConnection(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public View create(@PathVariable long projectId, @RequestBody Connections.Body body, Principal principal) {
        access.steward(projectId, principal);
        Connections.Clean c = Connections.clean(body);
        Connections.Stored s = connections.create(projectId, c, secrets.encrypt(body.password()), principal.getName());
        audit.record("connections.created", target(s), describe(s));
        return View.of(s);
    }

    @PutMapping("/{id}")
    public View update(@PathVariable long projectId, @PathVariable long id, @RequestBody Connections.Body body, Principal principal) {
        access.steward(projectId, principal);
        Connections.Stored before = stored(projectId, id);
        Connections.Clean c = Connections.clean(body);
        String password = body.password() == null ? before.passwordEnc() : secrets.encrypt(body.password());
        Connections.Stored after = connections.update(projectId, id, c, password, principal.getName());
        Map<String, Object> changed = changes(before, after);
        if (body.password() != null) changed.put("password", body.password().isEmpty() ? "removed" : "changed");
        if (!changed.isEmpty()) audit.record("connections.changed", target(after), changed);
        return View.of(after);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Connections.Stored s = stored(projectId, id);
        long using = analyses.usingConnection(id);
        if (using > 0) {
            throw new IllegalStateException(using + " analys" + (using == 1 ? "is uses" : "es use") + " this connection: delete them or move them to "
                    + "another connection first.");
        }
        connections.delete(projectId, id);
        audit.record("connections.deleted", target(s), describe(s));
    }

    @PostMapping("/test")
    public Jdbc.TestResult testUnsaved(@PathVariable long projectId, @RequestBody TestBody body, Principal principal) {
        access.steward(projectId, principal);
        Connections.Clean c = Connections.clean(body.body());
        String password = body.password();
        if (password == null && body.id() != null) password = secrets.decrypt(stored(projectId, body.id()).passwordEnc());
        return jdbc.test(new Jdbc.Target(c.url(), c.driver(), c.driverClass(), c.username(), password, c.schema()));
    }

    @PostMapping("/{id}/test")
    public Jdbc.TestResult test(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Jdbc.TestResult r = jdbc.test(target(stored(projectId, id), true));
        connections.tested(id, r.ok(), r.ok() ? r.product() + " " + r.productVersion() : r.message());
        return r;
    }

    @GetMapping("/{id}/containers")
    public Jdbc.Containers containers(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        return jdbc.containers(target(stored(projectId, id), true));
    }

    @GetMapping("/{id}/tables")
    public List<Jdbc.Table> tables(@PathVariable long projectId, @PathVariable long id, @RequestParam String kind, @RequestParam String container,
            Principal principal) {
        access.steward(projectId, principal);
        return jdbc.tables(target(stored(projectId, id), true), kind, container);
    }

    @GetMapping("/{id}/columns")
    public List<Jdbc.Column> columns(@PathVariable long projectId, @PathVariable long id, @RequestParam String kind, @RequestParam String container,
            @RequestParam String table, Principal principal) {
        access.steward(projectId, principal);
        return jdbc.columns(target(stored(projectId, id), true), kind, container, table);
    }

    private Connections.Stored stored(long projectId, long id) {
        return connections.find(projectId, id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such connection."));
    }

    private Jdbc.Target target(Connections.Stored s, boolean withPassword) {
        return new Jdbc.Target(s.url(), s.driver(), s.driverClass(), s.username(), withPassword ? secrets.decrypt(s.passwordEnc()) : null, s.schema());
    }

    private static Audit.Target target(Connections.Stored s) {
        return Audit.Target.of("connection", s.id(), s.name()).inProject(s.projectId());
    }

    private static Map<String, Object> describe(Connections.Stored s) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("form", s.form().name());
        d.put("url", s.url());
        d.put("driver", s.driver());
        d.put("flavour", s.flavour());
        if (s.username() != null) d.put("user", s.username());
        return d;
    }

    private static Map<String, Object> changes(Connections.Stored a, Connections.Stored b) {
        Map<String, Object> out = new LinkedHashMap<>();
        put(out, "name", a.name(), b.name());
        put(out, "form", a.form().name(), b.form().name());
        put(out, "url", a.url(), b.url());
        put(out, "schema", a.schema(), b.schema());
        put(out, "driver", a.driver(), b.driver());
        put(out, "driverClass", a.driverClass(), b.driverClass());
        put(out, "flavour", a.flavour(), b.flavour());
        put(out, "user", a.username(), b.username());
        put(out, "label", a.label(), b.label());
        return out;
    }

    private static void put(Map<String, Object> out, String key, String before, String after) {
        if (!Objects.equals(before, after)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", before);
            m.put("to", after);
            out.put(key, m);
        }
    }
}
