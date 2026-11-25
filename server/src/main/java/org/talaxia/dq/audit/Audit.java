package org.talaxia.dq.audit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.talaxia.dq.Times;
import org.talaxia.dq.settings.Settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The audit log: who did what, when, from where. Sign-ins, users, projects and their members, settings, connections,
 * backups. Passwords never go in. Kept for Settings' audit retention (default 365 days).
 */
@Service
public class Audit {
    private static final Logger log = LoggerFactory.getLogger(Audit.class);

    public record Target(String type, String id, String name, Long projectId) {
        public static Target none() {
            return new Target(null, null, null, null);
        }

        public static Target of(String type, Object id, String name) {
            return new Target(type, id == null ? null : String.valueOf(id), name, null);
        }

        public Target inProject(long projectId) {
            return new Target(type, id, name, projectId);
        }
    }

    public record Event(long id, String at, String username, String action, boolean ok, Long projectId, String targetType,
            String targetId, String targetName, Map<String, Object> details, String ip) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;
    private final Settings settings;

    public Audit(JdbcClient db, ObjectMapper json, Settings settings) {
        this.db = db;
        this.json = json;
        this.settings = settings;
    }

    /** An event by the signed-in user. */
    public void record(String action, Target target, Map<String, ?> details) {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        record(a == null ? null : a.getName(), action, true, target, details);
    }

    public void record(String username, String action, boolean ok, Target target, Map<String, ?> details) {
        String text = null;
        if (details != null && !details.isEmpty()) {
            try {
                text = json.writeValueAsString(details);
            } catch (JsonProcessingException e) {
                text = String.valueOf(details);
            }
        }
        db.sql("""
                INSERT INTO audit_events (at, username, action, ok, project_id, target_type, target_id, target_name, details, ip)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(Times.now(), username, action, ok ? 1 : 0, target.projectId(), target.type(), target.id(), target.name(), text, ip())
                .update();
    }

    /** Newest first; before: an event id (the next page); q: words in the user, action or target. */
    public List<Event> list(String q, String action, Long before, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM audit_events WHERE 1 = 1");
        Map<String, Object> p = new LinkedHashMap<>();
        if (before != null) {
            sql.append(" AND id < :before");
            p.put("before", before);
        }
        if (action != null && !action.isBlank()) {
            sql.append(" AND action LIKE :action");
            p.put("action", action.trim() + "%");
        }
        if (q != null && !q.isBlank()) {
            sql.append(" AND (username LIKE :q OR action LIKE :q OR target_name LIKE :q OR target_id LIKE :q)");
            p.put("q", "%" + q.trim() + "%");
        }
        sql.append(" ORDER BY id DESC LIMIT :limit");
        p.put("limit", Math.max(1, Math.min(limit, 500)));
        return db.sql(sql.toString()).params(p).query((rs, n) -> new Event(rs.getLong("id"), rs.getString("at"), rs.getString("username"),
                rs.getString("action"), rs.getInt("ok") == 1, rs.getObject("project_id") == null ? null : rs.getLong("project_id"), rs.getString("target_type"),
                rs.getString("target_id"), rs.getString("target_name"), details(rs.getString("details")), rs.getString("ip"))).list();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> details(String text) {
        if (text == null) return null;
        try {
            return json.readValue(text, Map.class);
        } catch (JsonProcessingException e) {
            return Map.of("text", text);
        }
    }

    /** Daily: events older than the retention go (0: kept for ever). */
    @Scheduled(cron = "0 17 3 * * *")
    public void prune() {
        int days = settings.auditRetentionDays();
        if (days <= 0) return;
        int gone = db.sql("DELETE FROM audit_events WHERE at < ?").param(Times.daysAgo(days)).update();
        if (gone > 0) log.info("Audit log: {} events older than {} days removed.", gone, days);
    }

    private static String ip() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a) {
            return a.getRequest().getRemoteAddr();
        }
        return null;
    }
}
