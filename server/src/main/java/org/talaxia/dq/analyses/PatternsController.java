package org.talaxia.dq.analyses;

import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.PatternSyntaxException;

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
import org.talaxia.dq.projects.ProjectAccess;

/**
 * The pattern library as a project sees it: the system patterns (read-only) and the project's own. Members read; Data
 * Stewards add, change and delete the project's patterns (copies of system ones, with a fix, or new ones).
 *
 * <pre>
 * GET    /api/projects/{p}/patterns            {system: [View], project: [View]}
 * POST   /api/projects/{p}/patterns {Body}     PUT/DELETE /api/projects/{p}/patterns/{id}
 * POST   /api/patterns/test {kind, expression, values}   [{value, matches}], checked as Data Quality checks values
 * </pre>
 */
@RestController
public class PatternsController {

    /** A pattern and where it is used: the analyses and columns. */
    public record View(String ref, String name, String folder, Patterns.Kind kind, String description, String purpose, Map<String, String> expressions,
            boolean system, Long id, String copiedFrom, String updatedAt, String updatedBy, List<Use> usedBy) {
    }

    public record Use(long analysisId, String analysisName, String column) {
    }

    public record Test(Patterns.Kind kind, String expression, List<String> values) {
    }

    public record Checked(String value, boolean matches) {
    }

    private final ProjectAccess access;
    private final Patterns patterns;
    private final Analyses analyses;
    private final Audit audit;

    public PatternsController(ProjectAccess access, Patterns patterns, Analyses analyses, Audit audit) {
        this.access = access;
        this.patterns = patterns;
        this.analyses = analyses;
        this.audit = audit;
    }

    @GetMapping("/api/projects/{projectId}/patterns")
    public Map<String, List<View>> list(@PathVariable long projectId, Principal principal) {
        access.member(projectId, principal);
        Map<String, List<Use>> uses = uses(projectId);
        Map<String, List<View>> out = new LinkedHashMap<>();
        out.put("system", patterns.system().stream().map(p -> view(p, uses)).toList());
        out.put("project", patterns.of(projectId).stream().map(p -> view(p, uses)).toList());
        return out;
    }

    @PostMapping("/api/projects/{projectId}/patterns")
    @ResponseStatus(HttpStatus.CREATED)
    public View create(@PathVariable long projectId, @RequestBody Patterns.Body body, Principal principal) {
        access.steward(projectId, principal);
        Patterns.Pattern p = patterns.create(projectId, body, principal.getName());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("kind", p.kind().name());
        if (p.copiedFrom() != null) d.put("copyOf", p.copiedFrom());
        audit.record("patterns.created", target(projectId, p), d);
        return view(p, uses(projectId));
    }

    @PutMapping("/api/projects/{projectId}/patterns/{id}")
    public View update(@PathVariable long projectId, @PathVariable long id, @RequestBody Patterns.Body body, Principal principal) {
        access.steward(projectId, principal);
        Patterns.Pattern before = own(projectId, id);
        Patterns.Pattern p = patterns.update(projectId, id, body, principal.getName());
        Map<String, Object> d = new LinkedHashMap<>();
        if (!before.name().equals(p.name())) d.put("renamedFrom", before.name());
        if (!before.expressions().equals(p.expressions())) d.put("expressions", "changed");
        audit.record("patterns.changed", target(projectId, p), d);
        return view(p, uses(projectId));
    }

    @DeleteMapping("/api/projects/{projectId}/patterns/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long projectId, @PathVariable long id, Principal principal) {
        access.steward(projectId, principal);
        Patterns.Pattern p = own(projectId, id);
        List<Use> used = uses(projectId).getOrDefault(p.ref(), List.of());
        if (!used.isEmpty()) {
            throw new IllegalStateException("The pattern is used by " + used.size() + " column" + (used.size() == 1 ? "" : "s") + " of analyses ("
                    + used.get(0).analysisName() + " · " + used.get(0).column() + (used.size() > 1 ? " …" : "") + "): remove it there first.");
        }
        patterns.delete(projectId, id);
        audit.record("patterns.deleted", target(projectId, p), Map.of("kind", p.kind().name()));
    }

    @PostMapping("/api/patterns/test")
    public List<Checked> test(@RequestBody Test t) {
        if (t.expression() == null || t.expression().isEmpty()) throw new IllegalArgumentException("Enter the expression.");
        java.util.regex.Pattern regex;
        try {
            regex = t.kind() == Patterns.Kind.SQL ? Patterns.likeToRegex(t.expression()) : java.util.regex.Pattern.compile(Patterns.posixToJava(t.expression()));
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Not a regular expression: " + e.getDescription() + ".");
        }
        List<String> values = t.values() == null ? List.of() : t.values();
        if (values.size() > 500) throw new IllegalArgumentException("At most 500 values at a time.");
        List<Checked> out = new ArrayList<>();
        for (String v : values) {
            boolean m = t.kind() == Patterns.Kind.SQL ? regex.matcher(v).matches() : Patterns.matches(regex, v);
            out.add(new Checked(v, m));
        }
        return out;
    }

    private Patterns.Pattern own(long projectId, long id) {
        return patterns.find(projectId, "p:" + id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The project has no such pattern (system patterns can't be changed)."));
    }

    private Map<String, List<Use>> uses(long projectId) {
        Map<String, List<Use>> out = new LinkedHashMap<>();
        for (Analyses.Analysis a : analyses.of(projectId)) {
            for (Analyses.ColumnDef c : a.definition().columns()) {
                for (String ref : c.patternRefs()) out.computeIfAbsent(ref, x -> new ArrayList<>()).add(new Use(a.id(), a.name(), c.name()));
            }
        }
        return out;
    }

    private static View view(Patterns.Pattern p, Map<String, List<Use>> uses) {
        return new View(p.ref(), p.name(), p.folder(), p.kind(), p.description(), p.purpose(), p.expressions(), p.system(), p.id(), p.copiedFrom(),
                p.updatedAt(), p.updatedBy(), uses.getOrDefault(p.ref(), List.of()));
    }

    private static Audit.Target target(long projectId, Patterns.Pattern p) {
        return Audit.Target.of("pattern", p.id(), p.name()).inProject(projectId);
    }
}
