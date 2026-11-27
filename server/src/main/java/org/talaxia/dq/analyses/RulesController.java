package org.talaxia.dq.analyses;

import java.security.Principal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.audit.Audit;
import org.talaxia.dq.connections.Connections;
import org.talaxia.dq.connections.Jdbc;
import org.talaxia.dq.connections.Secrets;
import org.talaxia.dq.projects.ProjectAccess;
import org.talaxia.dq.settings.Settings;

/**
 * The business rule libraries (0.7.0).
 *
 * <pre>
 * GET    /api/projects/{p}/rules                 the installation's rules and the project's, with the analyses using each
 * POST   /api/projects/{p}/rules {Body}          a project rule (Data Stewards)
 * PUT    /api/projects/{p}/rules/{id} {Body}
 * DELETE /api/projects/{p}/rules/{id}            not while an analysis uses it
 * POST   /api/projects/{p}/rules/copy {ref}      a project rule copied from an installation rule
 * POST   /api/projects/{p}/rules/try {Try}       a rule, saved or not, on a table: its counts and first failing rows (Data Stewards)
 * GET    /api/admin/rules                        the installation's rules (administrators)
 * POST   /api/admin/rules {Body}, PUT/DELETE /api/admin/rules/{id}
 * </pre>
 */
@RestController
public class RulesController {

    public record Use(long analysisId, String analysisName, long projectId) {
    }

    public record View(String ref, long id, boolean installation, String name, String folder, String description, int criticality, String condition,
            Rules.Join join, String copiedFrom, String updatedAt, String updatedBy, List<Use> usedBy) {
    }

    /** Try it: a rule (saved or not) on a table of a project connection, with a row filter. */
    public record Try(Rules.Body rule, Long connectionId, String containerKind, String container, String table, String rowFilter) {
    }

    public record Copy(String ref) {
    }

    private final ProjectAccess access;
    private final Rules rules;
    private final Analyses analyses;
    private final Connections connections;
    private final Secrets secrets;
    private final Jdbc jdbc;
    private final Settings settings;
    private final Audit audit;
    private final org.talaxia.dq.projects.Projects projects;

    public RulesController(ProjectAccess access, Rules rules, Analyses analyses, Connections connections, Secrets secrets, Jdbc jdbc, Settings settings,
            Audit audit, org.talaxia.dq.projects.Projects projects) {
        this.access = access;
        this.rules = rules;
        this.analyses = analyses;
        this.connections = connections;
        this.secrets = secrets;
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
        this.projects = projects;
    }

    @GetMapping("/api/projects/{projectId}/rules")
    public Map<String, List<View>> list(@PathVariable long projectId, Principal principal) {
        access.member(projectId, principal);
        Map<String, List<Use>> uses = uses(List.of(projectId));
        Map<String, List<View>> out = new LinkedHashMap<>();
        out.put("installation", rules.installation().stream().map(r -> view(r, uses)).toList());
        out.put("project", rules.of(projectId).stream().map(r -> view(r, uses)).toList());
        return out;
    }

    @PostMapping("/api/projects/{projectId}/rules")
    @ResponseStatus(HttpStatus.CREATED)
    public View create(@PathVariable long projectId, @RequestBody Rules.Body body, Principal principal) {
        access.steward(projectId, principal);
        checkJoin(projectId, body);
        Rules.Rule r = rules.create(projectId, body, principal.getName());
        audit.record("rules.created", target(r), details(r));
        return view(r, uses(List.of(projectId)));
    }

    @PutMapping("/api/projects/{projectId}/rules/{id}")
    public View update(@PathVariable long projectId, @PathVariable long id, @RequestBody Rules.Body body, Principal principal) {
        access.steward(projectId, principal);
        Rules.Rule before = rules.find(projectId, "p:" + id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The project has no such rule (installation rules are changed by administrators)."));
        checkJoin(projectId, body);
        Rules.Rule r = rules.update(projectId, id, body, principal.getName());
        Map<String, Object> d = details(r);
        if (!before.name().equals(r.name())) d.put("renamedFrom", before.name());
        audit.record("rules.changed", target(r), d);
        return view(r, uses(List.of(projectId)));
    }

    @DeleteMapping("/api/projects/{projectId}/rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Rules.Rule r = rules.find(projectId, "p:" + id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The project has no such rule."));
        unused(r, uses(List.of(projectId)));
        rules.delete(projectId, id);
        audit.record("rules.deleted", target(r), details(r));
    }

    @PostMapping("/api/projects/{projectId}/rules/copy")
    @ResponseStatus(HttpStatus.CREATED)
    public View copy(@PathVariable long projectId, @RequestBody Copy body, Principal principal) {
        access.steward(projectId, principal);
        Rules.Rule from = rules.find(projectId, body.ref()).filter(Rules.Rule::installation)
                .orElseThrow(() -> new IllegalArgumentException("There is no installation rule " + body.ref() + "."));
        // the installation rule's name, unless the project has one by that name: "(copy)", "(copy 2)" ...
        String name = from.name();
        List<String> taken = rules.of(projectId).stream().map(x -> x.name().toLowerCase(java.util.Locale.ROOT)).toList();
        for (int n = 1; taken.contains(name.toLowerCase(java.util.Locale.ROOT)); n++) name = from.name() + (n == 1 ? " (copy)" : " (copy " + n + ")");
        Rules.Rule r = rules.create(projectId, new Rules.Body(name, from.folder(), from.description(), from.criticality(), from.condition(), from.join(),
                from.ref()), principal.getName());
        Map<String, Object> d = details(r);
        d.put("copyOf", from.name());
        audit.record("rules.created", target(r), d);
        return view(r, uses(List.of(projectId)));
    }

    @PostMapping("/api/projects/{projectId}/rules/try")
    public Map<String, Object> tryIt(@PathVariable long projectId, @RequestBody Try t, Principal principal) {
        access.steward(projectId, principal);
        if (t.rule() == null) throw new IllegalArgumentException("Send the rule to try.");
        Rules.Body checked = Rules.check(new Rules.Body(t.rule().name() == null || t.rule().name().isBlank() ? "Try" : t.rule().name(), "", null,
                t.rule().criticality(), t.rule().condition(), t.rule().join(), null), false);
        checkJoin(projectId, checked);
        if (t.connectionId() == null) throw new IllegalArgumentException("Choose a connection.");
        if (Analyses.trim(t.table()) == null) throw new IllegalArgumentException("Choose a table.");
        Connections.Stored s = connections.find(projectId, t.connectionId()).orElseThrow(() -> new IllegalArgumentException("The project has no such connection."));
        Rules.Rule rule = new Rules.Rule("try", 0, projectId, checked.name(), "", null, checked.criticality(), checked.condition(), checked.join(), null, null,
                null);
        Map<Long, Jdbc.Target> others = new LinkedHashMap<>();
        if (rule.join() != null && rule.join().connectionId() != null && !rule.join().connectionId().equals(t.connectionId())) {
            Connections.Stored o = connections.find(projectId, rule.join().connectionId()).orElseThrow();
            others.put(o.id(), new Jdbc.Target(o.url(), o.driver(), o.driverClass(), o.username(), secrets.decrypt(o.passwordEnc()), o.schema()));
        }
        String kind = t.containerKind() == null ? "none" : t.containerKind();
        Analyses.Definition d = new Analyses.Definition(List.of(), Rules.condition(t.rowFilter()), 20, null, null, null, null,
                new Analyses.RuleSet(List.of("p:0")));
        Jdbc.Target target = new Jdbc.Target(s.url(), s.driver(), s.driverClass(), s.username(), secrets.decrypt(s.passwordEnc()), s.schema());
        Runner.Job job = new Runner.Job(0, target, s.flavour(), kind, "none".equals(kind) ? null : t.container(), t.table(), d, 1,
                Math.max(1, settings.number("queryTimeoutMinutes")) * 60, Map.of(), null, null, Runner.MatchLimits.DEFAULT,
                new RulesRun.Context(List.of(rule), others));
        Map<String, Object> out;
        try (Connection c = jdbc.open(target)) {
            DatabaseMetaData md = c.getMetaData();
            LocalRunner.Sql sql = new LocalRunner.Sql(job, LocalRunner.quote(md), LocalRunner.version(md));
            out = RulesRun.tried(new RulesRun(job, c, sql, jdbc, new Runner.Stop()), rule);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("table", (t.container() == null ? "" : t.container() + ".") + t.table());
        details.put("failingRowsShown", ((List<?>) out.get("failing")).size());
        audit.record("rules.tried", Audit.Target.of("connection", s.id(), s.name()).inProject(projectId), details);
        return out;
    }

    // ------------------------------------------------------------------------------------------------ installation

    @GetMapping("/api/admin/rules")
    public List<View> installation() {
        Map<String, List<Use>> uses = uses(projects.all().stream().map(org.talaxia.dq.projects.Projects.Project::id).toList());
        return rules.installation().stream().map(r -> view(r, uses)).toList();
    }

    @PostMapping("/api/admin/rules")
    @ResponseStatus(HttpStatus.CREATED)
    public View createInstallation(@RequestBody Rules.Body body, Principal principal) {
        Rules.Rule r = rules.create(null, body, principal.getName());
        audit.record("rules.created", target(r), details(r));
        return view(r, Map.of());
    }

    @PutMapping("/api/admin/rules/{id}")
    public View updateInstallation(@PathVariable long id, @RequestBody Rules.Body body, Principal principal) {
        Rules.Rule before = rules.installationRule(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such rule."));
        Rules.Rule r = rules.update(null, id, body, principal.getName());
        Map<String, Object> d = details(r);
        if (!before.name().equals(r.name())) d.put("renamedFrom", before.name());
        audit.record("rules.changed", target(r), d);
        return view(r, uses(projects.all().stream().map(org.talaxia.dq.projects.Projects.Project::id).toList()));
    }

    @DeleteMapping("/api/admin/rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteInstallation(@PathVariable long id) {
        Rules.Rule r = rules.installationRule(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such rule."));
        unused(r, uses(projects.all().stream().map(org.talaxia.dq.projects.Projects.Project::id).toList()));
        rules.delete(null, id);
        audit.record("rules.deleted", target(r), details(r));
    }

    // ----------------------------------------------------------------------------------------------------- helpers

    /** A join to another connection must be one of the project's. */
    private void checkJoin(long projectId, Rules.Body b) {
        if (b.join() != null && b.join().connectionId() != null && connections.find(projectId, b.join().connectionId()).isEmpty()) {
            throw new IllegalArgumentException("The project has no such connection for the joined table.");
        }
    }

    private static void unused(Rules.Rule r, Map<String, List<Use>> uses) {
        List<Use> used = uses.getOrDefault(r.ref(), List.of());
        if (!used.isEmpty()) {
            throw new IllegalStateException("The rule is used by " + used.size() + " analys" + (used.size() == 1 ? "is" : "es") + " (" + used.get(0).analysisName()
                    + (used.size() > 1 ? " …" : "") + "): remove it there first.");
        }
    }

    private Map<String, List<Use>> uses(List<Long> projectIds) {
        Map<String, List<Use>> out = new LinkedHashMap<>();
        for (long p : projectIds) {
            for (Analyses.Analysis a : analyses.of(p)) {
                if (a.definition().rules() == null) continue;
                for (String ref : a.definition().rules().refs()) out.computeIfAbsent(ref, x -> new ArrayList<>()).add(new Use(a.id(), a.name(), p));
            }
        }
        return out;
    }

    private static View view(Rules.Rule r, Map<String, List<Use>> uses) {
        return new View(r.ref(), r.id(), r.installation(), r.name(), r.folder(), r.description(), r.criticality(), r.condition(), r.join(), r.copiedFrom(),
                r.updatedAt(), r.updatedBy(), uses.getOrDefault(r.ref(), List.of()));
    }

    private static Map<String, Object> details(Rules.Rule r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("library", r.installation() ? "installation" : "project");
        d.put("criticality", r.criticality());
        if (r.join() != null) d.put("joins", r.join().table());
        return d;
    }

    private static Audit.Target target(Rules.Rule r) {
        Audit.Target t = Audit.Target.of("rule", r.id(), r.name());
        return r.projectId() == null ? t : t.inProject(r.projectId());
    }
}
