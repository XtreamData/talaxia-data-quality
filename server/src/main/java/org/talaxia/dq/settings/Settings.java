package org.talaxia.dq.settings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * What administrators set in Administration > Settings, kept in dq.db; a setting never saved has its default. The limits
 * and retentions of runs are used from DQ 0.2.0 on (analyses); they are set here from the start.
 */
@Service
public class Settings {

    /** A setting: its key, default, and for numbers the range accepted. */
    public record Def(String key, String label, Object fallback, int min, int max) {
        boolean number() {
            return fallback instanceof Integer;
        }
    }

    public static final List<Def> DEFS = List.of(
            new Def("instanceName", "Installation name", "", 0, 60),
            new Def("queriesPerAnalysis", "Queries at a time per analysis", 4, 1, 16),
            new Def("queryTimeoutMinutes", "Query timeout (minutes)", 5, 1, 120),
            new Def("runsAtOnce", "Runs at once on this server", 4, 1, 32),
            new Def("runTimeLimitMinutes", "Time limit per run (minutes)", 30, 1, 1440),
            new Def("frequencyValues", "Values kept per frequency table", 20, 5, 1000),
            new Def("matchRows", "Rows matched at most (match analysis)", 200_000, 1000, 200_000),
            new Def("matchBlockRows", "Rows per block at most (match analysis)", 1000, 50, 5000),
            new Def("keepRunsDays", "Keep runs for (days, 0: for ever)", 365, 0, 3650),
            new Def("auditRetentionDays", "Keep the audit log for (days, 0: for ever)", 365, 0, 3650),
            new Def("backupsKept", "Backups kept", 7, 1, 90));

    private final JdbcClient db;

    public Settings(JdbcClient db) {
        this.db = db;
    }

    /** Every setting with its value. */
    public Map<String, Object> all() {
        Map<String, String> saved = new LinkedHashMap<>();
        db.sql("SELECT key, value FROM settings").query((rs, n) -> saved.put(rs.getString(1), rs.getString(2))).list();
        Map<String, Object> out = new LinkedHashMap<>();
        for (Def d : DEFS) {
            String v = saved.get(d.key());
            if (v == null) out.put(d.key(), d.fallback());
            else if (d.number()) out.put(d.key(), parse(v, (Integer) d.fallback()));
            else out.put(d.key(), v);
        }
        return out;
    }

    public int number(String key) {
        Object v = all().get(key);
        return v instanceof Integer i ? i : 0;
    }

    public String text(String key) {
        Object v = all().get(key);
        return v == null ? "" : String.valueOf(v);
    }

    public int auditRetentionDays() {
        return number("auditRetentionDays");
    }

    /** Saves the settings given; returns what changed (key → [before, after]) or throws on a wrong value. */
    public Map<String, Object[]> save(Map<String, Object> values) {
        Map<String, Object> before = all();
        Map<String, Object> clean = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            Def d = DEFS.stream().filter(x -> x.key().equals(e.getKey())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("There is no setting " + e.getKey() + "."));
            if (d.number()) {
                int n;
                try {
                    n = e.getValue() instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(e.getValue()).trim());
                } catch (NumberFormatException x) {
                    throw new IllegalArgumentException(d.label() + ": a whole number, please.");
                }
                if (n < d.min() || n > d.max()) throw new IllegalArgumentException(d.label() + ": from " + d.min() + " to " + d.max() + ".");
                clean.put(d.key(), n);
            } else {
                String s = e.getValue() == null ? "" : String.valueOf(e.getValue()).trim();
                if (s.length() > d.max()) throw new IllegalArgumentException(d.label() + ": at most " + d.max() + " characters.");
                clean.put(d.key(), s);
            }
        }
        Map<String, Object[]> changed = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : clean.entrySet()) {
            if (e.getValue().equals(before.get(e.getKey()))) continue;
            db.sql("INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value")
                    .params(e.getKey(), String.valueOf(e.getValue())).update();
            changed.put(e.getKey(), new Object[] {before.get(e.getKey()), e.getValue()});
        }
        return changed;
    }

    private static int parse(String v, int fallback) {
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
