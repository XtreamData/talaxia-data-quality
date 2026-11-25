package org.talaxia.dq.admin;

import java.security.Principal;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.audit.Audit;
import org.talaxia.dq.auth.Users;
import org.talaxia.dq.projects.Projects;
import org.talaxia.dq.settings.Settings;

/**
 * Administration (administrators only): users, projects and their members, settings, the audit log.
 *
 * <pre>
 * GET  /api/admin/users                        POST /api/admin/users {username, displayName, email, password, admin}
 * PUT  /api/admin/users/{id} {displayName, email, admin, enabled}
 * POST /api/admin/users/{id}/password {password}
 * GET  /api/admin/projects                     POST /api/admin/projects {name, description}
 * PUT  /api/admin/projects/{id} {name, description, archived}
 * GET  /api/admin/projects/{id}/members
 * PUT  /api/admin/projects/{id}/members/{userId} {role}      DELETE /api/admin/projects/{id}/members/{userId}
 * GET  /api/admin/settings                     PUT /api/admin/settings {key: value, ...}
 * GET  /api/admin/backups                      POST /api/admin/backups (one now)
 * GET  /api/admin/audit?q=&amp;action=&amp;before=&amp;limit=
 * </pre>
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    public record NewUser(String username, String displayName, String email, String password, boolean admin) {
    }

    public record UserChange(String displayName, String email, boolean admin, boolean enabled) {
    }

    public record NewPassword(String password) {
    }

    public record ProjectBody(String name, String description, Boolean archived) {
    }

    public record ProjectRow(long id, String name, String description, boolean archived, String createdAt, String createdBy,
            long members, long stewards, long connections) {
    }

    public record RoleBody(Projects.Role role) {
    }

    private final Users users;
    private final Projects projects;
    private final Settings settings;
    private final Audit audit;
    private final Backups backups;

    public AdminController(Users users, Projects projects, Settings settings, Audit audit, Backups backups) {
        this.backups = backups;
        this.users = users;
        this.projects = projects;
        this.settings = settings;
        this.audit = audit;
    }

    // users

    @GetMapping("/users")
    public List<Users.User> users() {
        return users.all();
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public Users.User createUser(@RequestBody NewUser body) {
        String username = body.username() == null ? "" : body.username().trim();
        if (!username.matches("[A-Za-z0-9._@-]{2,64}")) {
            throw new IllegalArgumentException("A user name has 2 to 64 letters, digits, dots, dashes, underscores or @.");
        }
        String display = body.displayName() == null || body.displayName().isBlank() ? username : body.displayName().trim();
        Users.checkPassword(body.password());
        Users.User u = users.create(username, display, body.email(), body.password(), body.admin());
        audit.record("users.created", Audit.Target.of("user", u.id(), u.username()), Map.of("admin", u.admin()));
        return u;
    }

    @PutMapping("/users/{id}")
    public Users.User changeUser(@PathVariable long id, @RequestBody UserChange body, Principal principal) {
        Users.User u = users.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such user."));
        boolean self = u.username().equalsIgnoreCase(principal.getName());
        if (self && (!body.enabled() || !body.admin())) {
            throw new IllegalStateException("You cannot disable your own account or take away your own administrator role.");
        }
        if (u.admin() && u.enabled() && (!body.admin() || !body.enabled()) && users.enabledAdmins() <= 1) {
            throw new IllegalStateException("This is the last administrator: make another one first.");
        }
        String display = body.displayName() == null || body.displayName().isBlank() ? u.displayName() : body.displayName().trim();
        users.update(id, display, body.email(), body.admin(), body.enabled());
        Map<String, Object> changed = new LinkedHashMap<>();
        if (!display.equals(u.displayName())) changed.put("displayName", display);
        if (body.admin() != u.admin()) changed.put("admin", body.admin());
        if (body.enabled() != u.enabled()) changed.put("enabled", body.enabled());
        if (!changed.isEmpty()) audit.record("users.changed", Audit.Target.of("user", u.id(), u.username()), changed);
        return users.find(id).orElseThrow();
    }

    @PostMapping("/users/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@PathVariable long id, @RequestBody NewPassword body) {
        Users.User u = users.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such user."));
        Users.checkPassword(body.password());
        users.setPassword(id, body.password());
        audit.record("users.passwordReset", Audit.Target.of("user", u.id(), u.username()), Map.of());
    }

    // projects

    @GetMapping("/projects")
    public List<ProjectRow> projects() {
        return projects.all().stream().map(p -> {
            Projects.Counts c = projects.counts(p.id());
            return new ProjectRow(p.id(), p.name(), p.description(), p.archived(), p.createdAt(), p.createdBy(), c.members(), c.stewards(), c.connections());
        }).toList();
    }

    @PostMapping("/projects")
    @ResponseStatus(HttpStatus.CREATED)
    public Projects.Project createProject(@RequestBody ProjectBody body, Principal principal) {
        Projects.Project p = projects.create(body.name(), body.description(), principal.getName());
        audit.record("projects.created", Audit.Target.of("project", p.id(), p.name()).inProject(p.id()), Map.of());
        return p;
    }

    @PutMapping("/projects/{id}")
    public Projects.Project changeProject(@PathVariable long id, @RequestBody ProjectBody body) {
        Projects.Project p = project(id);
        boolean archived = body.archived() == null ? p.archived() : body.archived();
        projects.update(id, body.name() == null ? p.name() : body.name(), body.description(), archived);
        Projects.Project now = project(id);
        Map<String, Object> changed = new LinkedHashMap<>();
        if (!now.name().equals(p.name())) changed.put("name", Map.of("from", p.name(), "to", now.name()));
        if (now.archived() != p.archived()) changed.put("archived", now.archived());
        if (!java.util.Objects.equals(now.description(), p.description())) changed.put("description", true);
        if (!changed.isEmpty()) {
            String action = now.archived() != p.archived() ? (now.archived() ? "projects.archived" : "projects.restored") : "projects.changed";
            audit.record(action, Audit.Target.of("project", id, now.name()).inProject(id), changed);
        }
        return now;
    }

    @GetMapping("/projects/{id}/members")
    public List<Projects.Member> members(@PathVariable long id) {
        project(id);
        return projects.members(id);
    }

    @PutMapping("/projects/{id}/members/{userId}")
    public List<Projects.Member> setMember(@PathVariable long id, @PathVariable long userId, @RequestBody RoleBody body, Principal principal) {
        Projects.Project p = project(id);
        Users.User u = users.find(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such user."));
        if (body.role() == null) throw new IllegalArgumentException("Choose a role: STEWARD (Data Steward) or VIEWER.");
        boolean added = projects.setMember(id, userId, body.role(), principal.getName());
        audit.record(added ? "projects.memberAdded" : "projects.roleChanged", Audit.Target.of("project", id, p.name()).inProject(id),
                Map.of("user", u.username(), "role", body.role().name()));
        return projects.members(id);
    }

    @DeleteMapping("/projects/{id}/members/{userId}")
    public List<Projects.Member> removeMember(@PathVariable long id, @PathVariable long userId) {
        Projects.Project p = project(id);
        Users.User u = users.find(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such user."));
        if (projects.removeMember(id, userId)) {
            audit.record("projects.memberRemoved", Audit.Target.of("project", id, p.name()).inProject(id), Map.of("user", u.username()));
        }
        return projects.members(id);
    }

    private Projects.Project project(long id) {
        return projects.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such project."));
    }

    // settings and audit

    public record SettingDef(String key, String label, Object fallback, int min, int max) {
    }

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("values", settings.all());
        out.put("definitions", Settings.DEFS.stream().map(d -> new SettingDef(d.key(), d.label(), d.fallback(), d.min(), d.max())).toList());
        return out;
    }

    @PutMapping("/settings")
    public Map<String, Object> saveSettings(@RequestBody Map<String, Object> body) {
        Map<String, Object[]> changed = settings.save(body);
        if (!changed.isEmpty()) {
            Map<String, Object> detail = new LinkedHashMap<>();
            changed.forEach((k, v) -> detail.put(k, Map.of("from", v[0], "to", v[1])));
            audit.record("settings.changed", Audit.Target.none(), detail);
        }
        return settings();
    }

    @GetMapping("/backups")
    public List<Backups.Backup> backups() {
        return backups.list();
    }

    @PostMapping("/backups")
    @ResponseStatus(HttpStatus.CREATED)
    public Backups.Backup backUp() {
        Backups.Backup b = backups.make();
        audit.record("backup.made", Audit.Target.of("backup", b.file(), b.file()), Map.of("size", b.size()));
        return b;
    }

    @GetMapping("/audit")
    public List<Audit.Event> audit(@RequestParam(required = false) String q, @RequestParam(required = false) String action,
            @RequestParam(required = false) Long before, @RequestParam(defaultValue = "100") int limit) {
        return audit.list(q, action, before, limit);
    }
}
