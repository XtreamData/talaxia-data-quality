package org.talaxia.dq.auth;

import java.security.Principal;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.audit.Audit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Signing in and out, the signed-in user, changing one's own password. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record Login(String username, String password) {
    }

    public record Me(long id, String username, String displayName, String email, boolean admin) {
        static Me of(Users.User u) {
            return new Me(u.id(), u.username(), u.displayName(), u.email(), u.admin());
        }
    }

    public record PasswordChange(String currentPassword, String newPassword) {
    }

    private final AuthenticationManager authentication;
    private final SecurityContextRepository contexts;
    private final Users users;
    private final Audit audit;

    public AuthController(AuthenticationManager authentication, SecurityContextRepository contexts, Users users, Audit audit) {
        this.authentication = authentication;
        this.contexts = contexts;
        this.users = users;
        this.audit = audit;
    }

    /** Makes the XSRF-TOKEN cookie before the first change (signing in). */
    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName());
    }

    @PostMapping("/login")
    public Me login(@RequestBody Login body, HttpServletRequest request, HttpServletResponse response) {
        String username = body.username() == null ? "" : body.username().trim();
        try {
            authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, body.password() == null ? "" : body.password()));
        } catch (AuthenticationException e) {
            audit.record(username.isEmpty() ? null : username, "auth.signIn", false, Audit.Target.none(), Map.of("reason", e.getClass().getSimpleName()));
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Wrong user name or password, or the account is disabled.");
        }
        Users.User u = users.find(username).orElseThrow();
        request.getSession(true);
        request.changeSessionId();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(SessionFilter.token(u));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        SessionFilter.signedIn(request, u);
        users.signedIn(u.username());
        audit.record(u.username(), "auth.signIn", true, Audit.Target.none(), Map.of());
        return Me.of(u);
    }

    @GetMapping("/me")
    public Me me(Principal principal) {
        return Me.of(users.find(principal.getName()).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED)));
    }

    @PostMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void password(@RequestBody PasswordChange body, Principal principal, HttpServletRequest request) {
        Users.User u = users.find(principal.getName()).orElseThrow();
        if (!users.passwordMatches(u.username(), body.currentPassword() == null ? "" : body.currentPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The current password is wrong.");
        }
        try {
            Users.checkPassword(body.newPassword());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        users.setPassword(u.id(), body.newPassword());
        // this session stays signed in: it sees the new version
        SessionFilter.signedIn(request, users.find(u.id()).orElseThrow());
        audit.record("auth.passwordChanged", Audit.Target.of("user", u.id(), u.username()), Map.of());
    }
}
