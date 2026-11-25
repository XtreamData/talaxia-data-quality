package org.talaxia.dq.auth;

import java.io.IOException;
import java.util.Optional;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * Signed-in sessions follow what an administrator changes on the account: a disabled or removed account is signed out
 * at its next request (401), a changed administrator flag takes effect at once. The account is read again only when its
 * version changed.
 */
public class SessionFilter extends OncePerRequestFilter {
    static final String VERSION = SessionFilter.class.getName() + ".version";

    private final Users users;
    private final SecurityContextRepository contexts;

    public SessionFilter(Users users, SecurityContextRepository contexts) {
        this.users = users;
        this.contexts = contexts;
    }

    public static Authentication token(Users.User u) {
        return UsernamePasswordAuthenticationToken.authenticated(u.username(), null, Users.authorities(u.admin()));
    }

    public static void signedIn(HttpServletRequest request, Users.User u) {
        request.getSession(true).setAttribute(VERSION, u.version());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        HttpSession session = request.getSession(false);
        if (auth != null && auth.isAuthenticated() && session != null && auth instanceof UsernamePasswordAuthenticationToken) {
            long now = users.version(auth.getName());
            Object seen = session.getAttribute(VERSION);
            if (seen == null || !seen.equals(now)) {
                Optional<Users.User> u = users.find(auth.getName());
                if (u.isEmpty() || !u.get().enabled()) {
                    session.invalidate();
                    SecurityContextHolder.clearContext();
                } else {
                    SecurityContext context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(token(u.get()));
                    SecurityContextHolder.setContext(context);
                    contexts.saveContext(context, request, response);
                    session.setAttribute(VERSION, u.get().version());
                }
            }
        }
        chain.doFilter(request, response);
    }
}
