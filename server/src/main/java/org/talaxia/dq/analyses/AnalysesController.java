package org.talaxia.dq.analyses;

import java.security.Principal;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.Times;
import org.talaxia.dq.audit.Audit;
import org.talaxia.dq.connections.Catalog;
import org.talaxia.dq.connections.Connections;
import org.talaxia.dq.projects.ProjectAccess;
import org.talaxia.dq.settings.Settings;

/**
 * Column analyses and their runs. Members (Viewers too) see analyses, runs and results; Data Stewards and
 * administrators create, change, run and stop them.
 *
 * <pre>
 * GET    /api/indicators?flavour=                       the indicator groups, each indicator's availability for the flavour, defaults
 * GET    /api/projects/{p}/analyses                     {analyses: [Row], runs: {last 7 days}}
 * POST   /api/projects/{p}/analyses {Body}              GET/PUT/DELETE /api/projects/{p}/analyses/{id}
 * POST   /api/projects/{p}/analyses/{id}/move {name, folder}
 * POST   /api/projects/{p}/analyses/{id}/duplicate
 * POST   /api/projects/{p}/analyses/{id}/runs           run it (202)
 * GET    /api/projects/{p}/analyses/{id}/runs           its runs, newest first
 * GET    /api/projects/{p}/runs/{run}                   a run: progress, figures, frequency values, scores
 * POST   /api/projects/{p}/runs/{run}/stop
 * POST   /api/projects/{p}/runs/{run}/rows {Drill.Request}   the first 100 rows behind a figure (Data Stewards), fetched live
 * </pre>
 */
@RestController
public class AnalysesController {

    public record RunView(long id, long analysisId, int version, Runs.Status status, String startedBy, String queuedAt, String startedAt,
            String endedAt, Long millis, String connectionName, String flavour, String product, String rowFilter, Long rowCount, Double score,
            int queriesTotal, int queriesDone, int queriesFailed, String message, String stoppedBy) {
        static RunView of(Runs.Run r) {
            return new RunView(r.id(), r.analysisId(), r.version(), r.status(), r.startedBy(), r.queuedAt(), r.startedAt(), r.endedAt(), r.millis(),
                    r.connectionName(), r.flavour(), r.product(), r.rowFilter(), r.rowCount(), r.score(), r.queriesTotal(), r.queriesDone(),
                    r.queriesFailed(), r.message(), r.stoppedBy());
        }
    }

    /** A line of the analyses list; recent: the statuses of the last 14 runs, oldest first. */
    public record Row(long id, String name, String folder, String kind, long connectionId, String connectionName, String connectionLabel, String flavourLabel,
            String containerKind, String container, String table, int columns, int version, String updatedAt, String updatedBy, RunView lastRun,
            List<Runs.Status> recent) {
    }

    public record View(long id, String name, String folder, String kind, long connectionId, String connectionName, String connectionLabel, String flavour,
            String flavourLabel, String containerKind, String container, String table, Analyses.Definition definition, int version, String createdAt,
            String createdBy, String updatedAt, String updatedBy, RunView activeRun) {
    }

    public record RunDetail(RunView run, String analysisName, Analyses.Definition definition, List<Runs.Result> results,
            Map<String, Map<String, List<Runs.Value>>> values, Map<String, Double> scores) {
    }

    public record IndicatorView(String id, String group, String label, String description, List<Indicators.Kind> kinds, boolean available, String reason,
            List<String> from) {
    }

    public record GroupView(String id, String label, String description, List<IndicatorView> indicators) {
    }

    public record Move(String name, String folder) {
    }

    private final ProjectAccess access;
    private final Analyses analyses;
    private final Runs runs;
    private final RunService service;
    private final Connections connections;
    private final Settings settings;
    private final Audit audit;
    private final Patterns patterns;
    private final Drill drill;
    private final Rules rules;

    public AnalysesController(ProjectAccess access, Analyses analyses, Runs runs, RunService service, Connections connections, Settings settings,
            Audit audit, Patterns patterns, Drill drill, Rules rules) {
        this.rules = rules;
        this.patterns = patterns;
        this.drill = drill;
        this.access = access;
        this.analyses = analyses;
        this.runs = runs;
        this.service = service;
        this.connections = connections;
        this.settings = settings;
        this.audit = audit;
    }

    @GetMapping("/api/indicators")
    public Map<String, Object> indicators(@RequestParam(defaultValue = "SQL") String flavour) {
        List<GroupView> groups = new ArrayList<>();
        for (Indicators.Group g : Indicators.GROUPS) {
            List<IndicatorView> list = Indicators.LIST.stream().filter(i -> i.group().equals(g.id())).map(i -> {
                String reason = Indicators.unsupported(i, flavour).orElse(null);
                return new IndicatorView(i.id(), i.group(), i.label(), Indicators.description(i), i.kinds().stream().sorted().toList(), reason == null,
                        reason, i.from());
            }).toList();
            groups.add(new GroupView(g.id(), g.label(), g.description(), list));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("flavour", flavour);
        out.put("groups", groups);
        out.put("defaults", Indicators.DEFAULTS);
        out.put("frequencyValues", settings.number("frequencyValues"));
        // regular expressions: matched in the database, or (false) by Data Quality on the column's distinct values
        out.put("regexInDatabase", LocalRunner.inDatabase(flavour, null));
        return out;
    }

    @GetMapping("/api/projects/{projectId}/analyses")
    public Map<String, Object> list(@PathVariable long projectId, Principal principal) {
        access.member(projectId, principal);
        Map<Long, Connections.Stored> conns = new LinkedHashMap<>();
        connections.of(projectId).forEach(c -> conns.put(c.id(), c));
        Map<Long, List<Runs.Run>> recent = runs.recent(projectId, 14);
        List<Row> rows = analyses.of(projectId).stream().map(a -> {
            Connections.Stored c = conns.get(a.connectionId());
            List<Runs.Run> rs = recent.getOrDefault(a.id(), List.of());
            List<Runs.Status> statuses = new ArrayList<>(rs.stream().map(Runs.Run::status).toList());
            java.util.Collections.reverse(statuses);
            return new Row(a.id(), a.name(), a.folder(), a.kind(), a.connectionId(), c == null ? "?" : c.name(), c == null ? null : c.label(),
                    c == null ? null : flavourLabel(c.flavour()), a.containerKind(), a.container(), a.table(), size(a.definition()), a.version(),
                    a.updatedAt(), a.updatedBy(), rs.isEmpty() ? null : RunView.of(rs.get(0)), statuses);
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("analyses", rows);
        out.put("runs", runs.since(projectId, Times.daysAgo(7)));
        return out;
    }

    @GetMapping("/api/projects/{projectId}/analyses/{id}")
    public View one(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.member(projectId, principal);
        return view(analysis(projectId, id));
    }

    @PostMapping("/api/projects/{projectId}/analyses")
    @ResponseStatus(HttpStatus.CREATED)
    public View create(@PathVariable long projectId, @RequestBody Analyses.Body body, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Body b = clean(projectId, body);
        Analyses.Analysis a = analyses.create(projectId, b, Analyses.definition(b, settings.number("frequencyValues")), principal.getName());
        audit.record("analyses.created", target(a), describe(a));
        return view(a);
    }

    @PutMapping("/api/projects/{projectId}/analyses/{id}")
    public View update(@PathVariable long projectId, @PathVariable long id, @RequestBody Analyses.Body body, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Analysis before = analysis(projectId, id);
        Analyses.Body b = clean(projectId, body);
        Analyses.Analysis a = analyses.update(projectId, id, b, Analyses.definition(b, settings.number("frequencyValues")), principal.getName());
        Map<String, Object> d = describe(a);
        if (!before.name().equals(a.name())) d.put("renamedFrom", before.name());
        audit.record("analyses.changed", target(a), d);
        return view(a);
    }

    @PostMapping("/api/projects/{projectId}/analyses/{id}/move")
    public View move(@PathVariable long projectId, @PathVariable long id, @RequestBody Move body, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Analysis before = analysis(projectId, id);
        Analyses.Analysis a = analyses.move(projectId, id, Analyses.name(body.name() == null ? before.name() : body.name()),
                body.folder() == null ? before.folder() : Analyses.folder(body.folder()));
        Map<String, Object> d = new LinkedHashMap<>();
        if (!before.name().equals(a.name())) d.put("name", Map.of("from", before.name(), "to", a.name()));
        if (!before.folder().equals(a.folder())) d.put("folder", Map.of("from", before.folder(), "to", a.folder()));
        if (!d.isEmpty()) audit.record("analyses.moved", target(a), d);
        return view(a);
    }

    @PostMapping("/api/projects/{projectId}/analyses/{id}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    public View duplicate(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Analysis from = analysis(projectId, id);
        Analyses.Body b = new Analyses.Body(analyses.freeName(projectId, from.name()), from.folder(), from.kind(), from.connectionId(),
                from.containerKind(), from.container(), from.table(), from.definition().columns(), from.definition().rowFilter(),
                from.definition().frequencyValues(), from.definition().redundancy(), from.definition().dependency(), from.definition().match(),
                from.definition().correlation(), from.definition().rules());
        Analyses.Analysis a = analyses.create(projectId, b, from.definition(), principal.getName());
        Map<String, Object> d = describe(a);
        d.put("copyOf", from.name());
        audit.record("analyses.created", target(a), d);
        return view(a);
    }

    @DeleteMapping("/api/projects/{projectId}/analyses/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Analysis a = analysis(projectId, id);
        runs.active(id).ifPresent(r -> {
            throw new IllegalStateException("The analysis is running: stop the run first.");
        });
        analyses.delete(projectId, id);
        audit.record("analyses.deleted", target(a), describe(a));
    }

    @PostMapping("/api/projects/{projectId}/analyses/{id}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public RunView run(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Analysis a = analysis(projectId, id);
        Runs.Run r = service.start(a, principal.getName());
        audit.record("runs.started", target(a), Map.of("run", r.id(), "version", r.version(), "connection", r.connectionName()));
        return RunView.of(r);
    }

    @GetMapping("/api/projects/{projectId}/analyses/{id}/runs")
    public List<RunView> history(@PathVariable long projectId, @PathVariable long id, @RequestParam(defaultValue = "100") int limit,
            Principal principal) {
        access.member(projectId, principal);
        analysis(projectId, id);
        return runs.of(id, Math.max(1, Math.min(limit, 1000))).stream().map(RunView::of).toList();
    }

    @GetMapping("/api/projects/{projectId}/runs/{runId}")
    public RunDetail runDetail(@PathVariable long projectId, @PathVariable long runId, Principal principal) {
        access.member(projectId, principal);
        Runs.Run r = run(projectId, runId);
        Analyses.Analysis a = analysis(projectId, r.analysisId());
        Analyses.Definition d = analyses.version(a.id(), r.version()).orElse(a.definition());
        List<Runs.Result> results = runs.results(runId);
        return new RunDetail(RunView.of(r), a.name(), d, results, runs.values(runId), RunService.scores(d, r.rowCount(), results));
    }

    @PostMapping("/api/projects/{projectId}/runs/{runId}/stop")
    public RunView stop(@PathVariable long projectId, @PathVariable long runId, Principal principal) {
        access.steward(projectId, principal);
        Runs.Run r = run(projectId, runId);
        Analyses.Analysis a = analysis(projectId, r.analysisId());
        Runs.Run after = service.stop(r, principal.getName());
        if (r.status().active()) audit.record("runs.stopped", target(a), Map.of("run", r.id()));
        return RunView.of(after);
    }

    @PostMapping("/api/projects/{projectId}/runs/{runId}/rows")
    public Drill.Rows rows(@PathVariable long projectId, @PathVariable long runId, @RequestBody Drill.Request body, Principal principal) {
        access.steward(projectId, principal);
        Runs.Run r = run(projectId, runId);
        Analyses.Analysis a = analysis(projectId, r.analysisId());
        Analyses.Definition d = analyses.version(a.id(), r.version()).orElse(a.definition());
        Drill.Rows rows = drill.rows(a, d, body);
        // which rows were looked at, never their values
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", runId);
        details.put("column", body.column());
        details.put("kind", body.kind());
        if (body.indicator() != null) details.put("indicator", body.indicator());
        if (body.pattern() != null) details.put("pattern", body.pattern());
        details.put("rows", rows.rows().size());
        audit.record("rows.viewed", target(a), details);
        return rows;
    }

    // ---------------------------------------------------------------------------------------------------------- helpers

    private Analyses.Body clean(long projectId, Analyses.Body b) {
        String name = Analyses.name(b.name());
        String folder = Analyses.folder(b.folder());
        if (b.connectionId() == null) throw new IllegalArgumentException("Choose a connection.");
        connections.find(projectId, b.connectionId()).orElseThrow(() -> new IllegalArgumentException("The project has no such connection."));
        String kind = b.containerKind() == null ? "none" : b.containerKind();
        if (!List.of("schema", "catalog", "none").contains(kind)) throw new IllegalArgumentException("containerKind: schema, catalog or none.");
        String container = Analyses.trim(b.container());
        if (!"none".equals(kind) && container == null) throw new IllegalArgumentException("Choose a schema.");
        String table = Analyses.trim(b.table());
        if (table == null) throw new IllegalArgumentException("Choose a table.");
        if (!Analyses.KINDS.contains(b.kindValue())) throw new IllegalArgumentException("kind: column, redundancy, dependency, match, correlation or rules.");
        if (b.rules() != null && b.rules().refs() != null) {
            for (String ref : b.rules().refs()) {
                if (rules.find(projectId, ref).isEmpty()) throw new IllegalArgumentException("There is no rule " + ref + " in the libraries.");
            }
        }
        if (b.redundancy() != null && b.redundancy().connectionId() != null) {
            connections.find(projectId, b.redundancy().connectionId())
                    .orElseThrow(() -> new IllegalArgumentException("The project has no such connection for table B."));
        }
        if (b.columns() != null) {
            for (Analyses.ColumnDef c : b.columns()) {
                for (String ref : c.patternRefs()) {
                    if (patterns.find(projectId, ref).isEmpty()) throw new IllegalArgumentException("There is no pattern " + ref + " in the library.");
                }
            }
        }
        return new Analyses.Body(name, folder, b.kindValue(), b.connectionId(), kind, "none".equals(kind) ? null : container, table, b.columns(),
                b.rowFilter(), b.frequencyValues(), b.redundancy(), b.dependency(), b.match(), b.correlation(), b.rules());
    }

    private View view(Analyses.Analysis a) {
        Connections.Stored c = connections.find(a.projectId(), a.connectionId()).orElse(null);
        return new View(a.id(), a.name(), a.folder(), a.kind(), a.connectionId(), c == null ? "?" : c.name(), c == null ? null : c.label(),
                c == null ? null : c.flavour(), c == null ? null : flavourLabel(c.flavour()), a.containerKind(), a.container(), a.table(), a.definition(),
                a.version(), a.createdAt(), a.createdBy(), a.updatedAt(), a.updatedBy(), runs.active(a.id()).map(RunView::of).orElse(null));
    }

    private static String flavourLabel(String flavour) {
        return Catalog.flavour(flavour).map(Catalog.Flavour::label).orElse(flavour);
    }

    private Analyses.Analysis analysis(long projectId, long id) {
        return analyses.find(projectId, id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such analysis."));
    }

    private Runs.Run run(long projectId, long id) {
        return runs.find(projectId, id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such run."));
    }

    private static Audit.Target target(Analyses.Analysis a) {
        return Audit.Target.of("analysis", a.id(), a.name()).inProject(a.projectId());
    }

    /** What the list counts: columns, key columns or dependencies. */
    private static int size(Analyses.Definition d) {
        if (d.redundancy() != null) return d.redundancy().columnsA().size();
        if (d.dependency() != null) return d.dependency().pairs().size();
        if (d.match() != null) return d.match().columns().size();
        if (d.correlation() != null) return d.correlation().items().size();
        if (d.rules() != null) return d.rules().refs().size();
        return d.columns().size();
    }

    private static Map<String, Object> describe(Analyses.Analysis a) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", a.kind());
        d.put("table", (a.container() == null ? "" : a.container() + ".") + a.table());
        Analyses.Redundancy r = a.definition().redundancy();
        if (r != null) d.put("tableB", (r.container() == null ? "" : r.container() + ".") + r.table());
        d.put(a.definition().dependency() != null ? "dependencies" : "columns", size(a.definition()));
        d.put("version", a.version());
        if (!a.folder().isEmpty()) d.put("folder", a.folder());
        return d;
    }
}
