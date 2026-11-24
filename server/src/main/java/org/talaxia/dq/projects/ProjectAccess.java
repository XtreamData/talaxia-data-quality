package org.talaxia.dq.projects;

import java.security.Principal;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.auth.Users;

/**
 * Who may do what in a project. Administrators: everything in every project. Data Stewards: connections, analyses and
 * the rows behind a figure. Viewers: results only. Anyone else: the project is not there for them (404).
 */
@Service
public class ProjectAccess {

    /** The user's standing in a project: ADMIN acts as a Data Steward everywhere. */
    public enum Standing {
        ADMIN, STEWARD, VIEWER;

        public boolean steward() {
            return this != VIEWER;
        }
    }

    public record Access(Projects.Project project, Users.User user, Standing standing) {
    }

    private final Projects projects;
    private final Users users;

    public ProjectAccess(Projects projects, Users users) {
        this.projects = projects;
        this.users = users;
    }

    /** Any member (or an administrator); archived projects only for administrators. */
    public Access member(long projectId, Principal principal) {
        Users.User u = users.find(principal.getName()).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        Projects.Project p = projects.find(projectId).orElseThrow(ProjectAccess::notFound);
        if (u.admin()) return new Access(p, u, Standing.ADMIN);
        if (p.archived()) throw notFound();
        Projects.Role role = projects.role(projectId, u.id()).orElseThrow(ProjectAccess::notFound);
        return new Access(p, u, role == Projects.Role.STEWARD ? Standing.STEWARD : Standing.VIEWER);
    }

    /** A Data Steward of the project, or an administrator. */
    public Access steward(long projectId, Principal principal) {
        Access a = member(projectId, principal);
        if (!a.standing().steward()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the project's Data Stewards may do this.");
        }
        return a;
    }

    static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such project, or you are not a member of it.");
    }
}
