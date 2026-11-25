package org.talaxia.dq.projects;

import java.security.Principal;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.talaxia.dq.auth.Users;

/**
 * The projects of the signed-in user (administrators: all that are not archived), and one project with the user's role
 * in it and its members.
 *
 * <pre>
 * GET /api/projects        [{id, name, description, role}]
 * GET /api/projects/{id}   {id, name, description, archived, role, members: [...], connections}
 * </pre>
 */
@RestController
public class ProjectsController {

    public record Mine(long id, String name, String description, ProjectAccess.Standing role) {
    }

    public record Detail(long id, String name, String description, boolean archived, ProjectAccess.Standing role,
            List<Projects.Member> members, long connections) {
    }

    private final Projects projects;
    private final Users users;
    private final ProjectAccess access;

    public ProjectsController(Projects projects, Users users, ProjectAccess access) {
        this.projects = projects;
        this.users = users;
        this.access = access;
    }

    @GetMapping("/api/projects")
    public List<Mine> mine(Principal principal) {
        Users.User u = users.find(principal.getName()).orElseThrow();
        if (u.admin()) {
            return projects.all().stream().filter(p -> !p.archived())
                    .map(p -> new Mine(p.id(), p.name(), p.description(), ProjectAccess.Standing.ADMIN)).toList();
        }
        return projects.of(u.id()).stream().map(p -> new Mine(p.id(), p.name(), p.description(),
                projects.role(p.id(), u.id()).orElseThrow() == Projects.Role.STEWARD ? ProjectAccess.Standing.STEWARD : ProjectAccess.Standing.VIEWER))
                .toList();
    }

    @GetMapping("/api/projects/{id}")
    public Detail one(@PathVariable long id, Principal principal) {
        ProjectAccess.Access a = access.member(id, principal);
        Projects.Project p = a.project();
        return new Detail(p.id(), p.name(), p.description(), p.archived(), a.standing(), projects.members(id), projects.counts(id).connections());
    }
}
