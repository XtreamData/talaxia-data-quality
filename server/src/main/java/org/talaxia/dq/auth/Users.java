package org.talaxia.dq.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.talaxia.dq.Times;

/** Data Quality's own accounts (local passwords). Administrators manage the whole app; roles in projects are per project. */
@Service
public class Users implements UserDetailsService {

    public record User(long id, String username, String displayName, String email, boolean admin, boolean enabled, long version,
            String createdAt, String lastSignIn) {
    }

    static final RowMapper<User> ROW = (rs, n) -> new User(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
            rs.getString("email"), rs.getInt("admin") == 1, rs.getInt("enabled") == 1, rs.getLong("version"), rs.getString("created_at"),
            rs.getString("last_sign_in"));

    private final JdbcClient db;
    private final PasswordEncoder encoder;

    public Users(JdbcClient db, PasswordEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        record Row(String username, String hash, boolean admin, boolean enabled) {}
        Row r = db.sql("SELECT username, password_hash, admin, enabled FROM users WHERE username = ?").param(username)
                .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getInt(3) == 1, rs.getInt(4) == 1)).optional()
                .orElseThrow(() -> new UsernameNotFoundException(username));
        return org.springframework.security.core.userdetails.User.withUsername(r.username()).password(r.hash())
                .authorities(authorities(r.admin())).disabled(!r.enabled()).build();
    }

    public static List<GrantedAuthority> authorities(boolean admin) {
        List<GrantedAuthority> out = new ArrayList<>();
        out.add(new SimpleGrantedAuthority("ROLE_USER"));
        if (admin) out.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
        return out;
    }

    public Optional<User> find(String username) {
        return db.sql("SELECT * FROM users WHERE username = ?").param(username).query(ROW).optional();
    }

    public Optional<User> find(long id) {
        return db.sql("SELECT * FROM users WHERE id = ?").param(id).query(ROW).optional();
    }

    public List<User> all() {
        return db.sql("SELECT * FROM users ORDER BY username COLLATE NOCASE").query(ROW).list();
    }

    public long count() {
        return db.sql("SELECT count(*) FROM users").query(Long.class).single();
    }

    public long enabledAdmins() {
        return db.sql("SELECT count(*) FROM users WHERE admin = 1 AND enabled = 1").query(Long.class).single();
    }

    /** -1 when the account is gone; its version otherwise (it grows at each change). */
    public long version(String username) {
        return db.sql("SELECT version FROM users WHERE username = ?").param(username).query(Long.class).optional().orElse(-1L);
    }

    public User create(String username, String displayName, String email, String password, boolean admin) {
        if (find(username).isPresent()) throw new IllegalStateException("There is already a user " + username + ".");
        db.sql("INSERT INTO users (username, display_name, email, password_hash, admin, created_at) VALUES (?, ?, ?, ?, ?, ?)")
                .params(username, displayName, blankToNull(email), encoder.encode(password), admin ? 1 : 0, Times.now()).update();
        return find(username).orElseThrow();
    }

    public void update(long id, String displayName, String email, boolean admin, boolean enabled) {
        db.sql("UPDATE users SET display_name = ?, email = ?, admin = ?, enabled = ?, version = version + 1 WHERE id = ?")
                .params(displayName, blankToNull(email), admin ? 1 : 0, enabled ? 1 : 0, id).update();
    }

    public void setPassword(long id, String password) {
        db.sql("UPDATE users SET password_hash = ?, version = version + 1 WHERE id = ?").params(encoder.encode(password), id).update();
    }

    public boolean passwordMatches(String username, String password) {
        return db.sql("SELECT password_hash FROM users WHERE username = ?").param(username).query(String.class).optional()
                .map(h -> encoder.matches(password, h)).orElse(false);
    }

    public void signedIn(String username) {
        db.sql("UPDATE users SET last_sign_in = ? WHERE username = ?").params(Times.now(), username).update();
    }

    /** At least 10 characters. */
    public static void checkPassword(String password) {
        if (password == null || password.length() < 10) throw new IllegalArgumentException("A password needs at least 10 characters.");
        if (password.length() > 200) throw new IllegalArgumentException("A password has at most 200 characters.");
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
