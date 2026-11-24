package org.talaxia.dq.auth;

import java.security.SecureRandom;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.talaxia.dq.DqProperties;
import org.talaxia.dq.audit.Audit;

/**
 * At first start (no users yet): the first administrator, with TALAXIA_DQ_ADMIN_PASSWORD or a generated password,
 * printed once in the log, as in the studio.
 */
@Component
public class FirstAdministrator implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(FirstAdministrator.class);
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private final Users users;
    private final DqProperties props;
    private final Audit audit;

    public FirstAdministrator(Users users, DqProperties props, Audit audit) {
        this.users = users;
        this.props = props;
        this.audit = audit;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (users.count() > 0) return;
        String username = props.adminUsername() == null || props.adminUsername().isBlank() ? "admin" : props.adminUsername().trim();
        String password = props.adminPassword();
        boolean generated = password == null || password.isBlank();
        if (generated) password = generate();
        Users.User u = users.create(username, "Administrator", null, password, true);
        audit.record(null, "users.created", true, Audit.Target.of("user", u.id(), u.username()), Map.of("admin", true, "firstStart", true));
        if (generated) {
            log.warn("Created the initial admin account '{}' with the generated password: {}  (shown once; change it after signing in)", username, password);
        } else {
            log.info("Created the initial admin account '{}'.", username);
        }
    }

    static String generate() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) sb.append(LETTERS.charAt(r.nextInt(LETTERS.length())));
        return sb.toString();
    }
}
