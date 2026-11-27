package org.talaxia.dq.analyses;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Service;
import org.talaxia.dq.connections.Jdbc;

/**
 * The runner of stage 1: the Data Quality server opens read-only connections to the source database (as many as the
 * queries it runs at a time), fills each indicator's SQL template for the column and sends it.
 *
 * <ul>
 * <li>One value: the first column of the first row.</li>
 * <li>Average (text lengths, mean): the template gives SUM and COUNT; DQ divides.</li>
 * <li>Median and quartiles: where the template reads the value at a position of the sorted column (LIMIT ... OFFSET, as
 * for PostgreSQL and MySQL), DQ counts the values, reads the one or two around the position and interpolates as
 * PERCENTILE_CONT does; otherwise the template's own value.</li>
 * <li>Frequency tables: rows of value and count, at most the values kept (the driver's row limit).</li>
 * <li>Inter-quartile range and range: from the quartiles, and from the maximum and minimum.</li>
 * </ul>
 */
@Service
public class LocalRunner implements Runner {
    private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Jdbc jdbc;

    public LocalRunner(Jdbc jdbc) {
        this.jdbc = jdbc;
    }

    /** One query of the plan: what it finds, for which column; derived figures are worked out at the end. */
    record Query(String column, Indicators.Indicator indicator, Analyses.ColumnDef def, Patterns.Pattern pattern) {
        Query(String column, Indicators.Indicator indicator, Analyses.ColumnDef def) {
            this(column, indicator, def, null);
        }
    }

    @Override
    public void run(Job job, Listener listener, Stop stop) {
        List<Connection> open = new ArrayList<>();
        try {
            Connection first = jdbc.open(job.target());
            open.add(first);
            DatabaseMetaData md = first.getMetaData();
            String product = md.getDatabaseProductName() + " " + md.getDatabaseProductVersion();
            Sql sql = new Sql(job, quote(md), version(md));
            String kind = Analyses.Definition.kindOf(job.definition());
            if ("match".equals(kind)) {
                MatchRun.run(job, listener, stop, first, sql, product);
                return;
            }
            if ("rules".equals(kind)) {
                new RulesRun(job, first, sql, jdbc, stop).run(listener, product);
                return;
            }
            if ("correlation".equals(kind)) {
                new Correlations(job, listener, stop, first, sql).run(product);
                return;
            }
            if (!"column".equals(kind)) {
                Relations relations = new Relations(jdbc, job, listener, stop, first, sql, product);
                if ("redundancy".equals(kind)) relations.redundancy(open);
                else relations.dependency();
                return;
            }
            List<Query> plan = plan(job);
            listener.started(product, plan.size());

            ConcurrentLinkedQueue<Query> todo = new ConcurrentLinkedQueue<>(plan);
            Map<String, Runs.Result> done = new ConcurrentHashMap<>();
            int workers = Math.max(1, Math.min(job.parallel(), plan.size()));
            List<Thread> threads = new ArrayList<>();
            AtomicReference<RuntimeException> failure = new AtomicReference<>();
            for (int w = 0; w < workers; w++) {
                Connection c;
                if (w == 0) {
                    c = first;
                } else {
                    try {
                        c = jdbc.open(job.target());
                        open.add(c);
                    } catch (RuntimeException e) {
                        break; // fewer connections than asked: the others share the work
                    }
                }
                Connection conn = c;
                Thread t = Thread.ofVirtual().name("run-" + job.runId() + "-" + w).start(() -> {
                    Query q;
                    while (!stop.stopped() && (q = todo.poll()) != null) {
                        try {
                            Runs.Result r = execute(conn, job, sql, q, listener, stop);
                            done.put(q.column() + "\u0000" + q.indicator().id(), r);
                            if (q.indicator() == Indicators.ROW_COUNT && r.ok() && r.value() != null) listener.rowCount(Long.parseLong(r.value()));
                            listener.progress(r.ok());
                        } catch (RuntimeException e) {
                            failure.compareAndSet(null, e);
                        }
                    }
                });
                threads.add(t);
            }
            for (Thread t : threads) t.join();
            if (failure.get() != null) throw failure.get();
            if (!stop.stopped()) derived(job, done, listener);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop.stop();
        } finally {
            for (Connection c : open) {
                try {
                    c.close();
                } catch (SQLException e) {
                    // closed already
                }
            }
        }
    }

    /** The queries: the row count, then per column each chosen indicator and what a derived one needs. */
    static List<Query> plan(Job job) {
        List<Query> plan = new ArrayList<>();
        plan.add(new Query("", Indicators.ROW_COUNT, null));
        for (Analyses.ColumnDef c : job.definition().columns()) {
            Set<String> ids = new LinkedHashSet<>();
            for (String id : c.indicators()) {
                Indicators.Indicator i = Indicators.find(id).orElseThrow();
                if (i.shape() == Indicators.Shape.DERIVED) ids.addAll(i.from());
                else ids.add(id);
            }
            for (String id : ids) {
                Indicators.Indicator i = Indicators.find(id).orElseThrow();
                if (Indicators.unsupported(i, job.flavour()).isPresent()) continue;
                plan.add(new Query(c.name(), i, c));
            }
            for (String ref : c.patternRefs()) {
                Patterns.Pattern p = job.patterns() == null ? null : job.patterns().get(ref);
                if (p == null) continue;
                plan.add(new Query(c.name(), p.kind() == Patterns.Kind.SQL ? Indicators.SQL_MATCHING : Indicators.REGEX_MATCHING, c, p));
            }
        }
        return plan;
    }

    /** The SQL of an indicator for a column (positional templates with their position given). */
    static final class Sql {
        final Job job;
        final String quote;
        final String table;
        final String version;
        final Map<String, Long> present = new ConcurrentHashMap<>();

        Sql(Job job, String quote) {
            this(job, quote, null);
        }

        Sql(Job job, String quote, String version) {
            this.job = job;
            this.quote = quote;
            this.version = version;
            this.table = table(quote, job.containerKind(), job.container(), job.table());
        }

        /** A table's name as SQL: quoted, with its schema or catalog. */
        static String table(String quote, String containerKind, String container, String table) {
            String t = q(quote, table);
            return "none".equals(containerKind) || container == null || container.isBlank() ? t : q(quote, container) + "." + t;
        }

        static String q(String quote, String name) {
            return quote.isEmpty() ? name : quote + name.replace(quote, quote + quote) + quote;
        }

        String q(String name) {
            return q(quote, name);
        }

        String filter() {
            String f = job.definition().rowFilter();
            return f == null || f.isBlank() ? null : "(" + f + ")";
        }

        String where(String condition) {
            String f = filter();
            if (condition == null) return f;
            return f == null ? condition : condition + " AND " + f;
        }

        String fill(String template, String column, String condition, Long row, Long offset) {
            return Indicators.fill(template, new Indicators.Fill(table, q(column), where(condition), row == null ? null : String.valueOf(row),
                    offset == null ? null : String.valueOf(offset)));
        }

        /** Default value count compares the column with its default: a number as it is, anything else as text. */
        String defaultCondition(Analyses.ColumnDef c) {
            String v = c.defaultValue();
            boolean number = c.kindValue() == Indicators.Kind.NUMBER && v.matches("-?\\d+(\\.\\d+)?");
            return q(c.name()) + " = " + (number ? v : "'" + v.replace("'", "''") + "'");
        }

        /** The column as a frequency table groups it: itself, its shape (letters a / A, digits 9), or a part of the date. */
        String expr(Indicators.Expr e, String column) {
            String c = q(column);
            String f = job.flavour();
            boolean toChar = List.of("PostgreSQL", "Oracle", "Snowflake", "Vertica Database", "EXASolution", "Netezza").contains(f);
            return switch (e) {
                case NONE -> c;
                case PATTERN -> {
                    String[] m = Indicators.mapping(f);
                    if (f.equals("MySQL")) {
                        // MySQL has no TRANSLATE: one REPLACE per character (REPLACE is case-sensitive)
                        String x = c;
                        for (int k = 0; k < m[0].length(); k++) {
                            char from = m[0].charAt(k);
                            char to = m[1].charAt(k);
                            if (from != to) x = "REPLACE(" + x + ",'" + from + "','" + to + "')";
                        }
                        yield x;
                    }
                    yield "TRANSLATE(" + c + ",'" + m[0] + "','" + m[1] + "')";
                }
                case YEAR -> toChar ? "TO_CHAR(" + c + ",'YYYY')" : f.equals("MySQL") ? "DATE_FORMAT(" + c + ",'%Y')" : "EXTRACT(YEAR FROM " + c + ")";
                case QUARTER -> toChar ? "TO_CHAR(" + c + ",'YYYY-\"Q\"Q')"
                        : f.equals("MySQL") ? "CONCAT(YEAR(" + c + "),'-Q',QUARTER(" + c + "))"
                                : "EXTRACT(YEAR FROM " + c + ")*10+EXTRACT(QUARTER FROM " + c + ")";
                case MONTH -> toChar ? "TO_CHAR(" + c + ",'YYYY-MM')" : f.equals("MySQL") ? "DATE_FORMAT(" + c + ",'%Y-%m')"
                        : "EXTRACT(YEAR FROM " + c + ")*100+EXTRACT(MONTH FROM " + c + ")";
                case WEEK -> toChar ? "TO_CHAR(" + c + ",'IYYY-\"W\"IW')" : f.equals("MySQL") ? "DATE_FORMAT(" + c + ",'%x-W%v')"
                        : "EXTRACT(YEAR FROM " + c + ")*100+EXTRACT(WEEK FROM " + c + ")";
            };
        }

        /** Not null and not blank: the values pattern matching checks. */
        String present(String column) {
            String c = q(column);
            String trim = List.of("Microsoft SQL Server", "DB2", "Adaptive Server Enterprise | Sybase Adaptive Server IQ").contains(job.flavour())
                    ? "LTRIM(RTRIM(" + c + "))" : "TRIM(" + c + ")";
            return c + " IS NOT NULL AND " + trim + " <> ''";
        }

        String countPresent(String column) {
            String w = where(q(column) + " IS NOT NULL");
            return "SELECT COUNT(*) FROM " + table + " WHERE " + w;
        }
    }

    private Runs.Result execute(Connection c, Job job, Sql sql, Query q, Listener listener, Stop stop) {
        Indicators.Indicator i = q.indicator();
        if (q.pattern() != null) return matching(c, job, sql, q, listener, stop);
        Indicators.Template t = Indicators.template(i, job.flavour(), sql.version).orElseThrow();
        String column = q.column().isEmpty() ? "" : q.column();
        long start = System.nanoTime();
        String text = null;
        try {
            switch (i.shape()) {
                case VALUE -> {
                    String condition = i.id().equals("defaultValueCount") ? sql.defaultCondition(q.def()) : null;
                    text = sql.fill(t.sql(), column, condition, null, null);
                    Object[] row = first(c, job, text, stop);
                    return report(listener, result(q, row == null ? null : value(row[0], q.def()), text, start));
                }
                case AVERAGE -> {
                    text = sql.fill(t.sql(), column, null, null, null);
                    Object[] row = first(c, job, text, stop);
                    String v = row == null ? null : row.length >= 2 ? divide(row[0], row[1]) : value(row[0], q.def());
                    return report(listener, result(q, v, text, start));
                }
                case PERCENTILE -> {
                    String v;
                    if (Indicators.positional(t.sql())) {
                        Long n = sql.present.get(column);
                        if (n == null) {
                            Object[] r = first(c, job, sql.countPresent(column), stop);
                            n = r == null || r[0] == null ? 0L : ((Number) r[0]).longValue();
                            sql.present.put(column, n);
                        }
                        if (n == 0) {
                            text = sql.fill(t.sql(), column, null, 1L, 0L);
                            v = null;
                        } else {
                            BigDecimal pos = new BigDecimal(i.percentile()).multiply(BigDecimal.valueOf(n - 1));
                            long lo = pos.setScale(0, RoundingMode.FLOOR).longValueExact();
                            BigDecimal frac = pos.subtract(BigDecimal.valueOf(lo));
                            long rows = frac.signum() == 0 || lo + 1 >= n ? 1 : 2;
                            text = sql.fill(t.sql(), column, null, rows, lo);
                            List<Object> vs = column(c, job, text, (int) rows, stop);
                            BigDecimal a = number(vs.get(0));
                            BigDecimal b = vs.size() > 1 ? number(vs.get(1)) : a;
                            v = plain(a.add(frac.multiply(b.subtract(a))));
                        }
                    } else {
                        text = sql.fill(t.sql(), column, null, null, null);
                        Object[] row = first(c, job, text, stop);
                        v = row == null || row[0] == null ? null : plain(number(row[0]));
                    }
                    return report(listener, result(q, v, text, start));
                }
                case FREQUENCY -> {
                    text = Indicators.fill(t.sql(), new Indicators.Fill(sql.table, sql.expr(Indicators.expr(i), column), sql.where(null), null, null));
                    List<Runs.Value> values = frequency(c, job, text, q.def(), stop);
                    Runs.Result r = result(q, String.valueOf(values.size()), text, start);
                    listener.result(r, values);
                    return r;
                }
                default -> throw new IllegalStateException(i.id());
            }
        } catch (SQLException e) {
            String message = stop.stopped() ? "Stopped." : Jdbc.sqlMessage(e);
            Runs.Result r = new Runs.Result(column, i.id(), null, false, message, text, (System.nanoTime() - start) / 1_000_000);
            listener.result(r, null);
            return r;
        }
    }

    /**
     * Pattern matching: how many of the column's values (not null, not blank) match the pattern, and how many don't. A
     * regular expression runs in the database where its flavour has one (the library's template for it), otherwise
     * Data Quality reads the distinct values with their counts and checks them itself; a SQL LIKE pattern always runs in
     * the database. Two figures: match:&lt;ref&gt; and nomatch:&lt;ref&gt;.
     */
    private Runs.Result matching(Connection c, Job job, Sql sql, Query q, Listener listener, Stop stop) {
        Patterns.Pattern p = q.pattern();
        String column = q.column();
        long start = System.nanoTime();
        String text = null;
        try {
            long matched;
            long total;
            if (p.kind() == Patterns.Kind.REGEX && !inDatabase(job.flavour(), sql.version)) {
                text = "SELECT " + sql.q(column) + ", COUNT(*) FROM " + sql.table + " WHERE " + sql.where(sql.present(column)) + " GROUP BY " + sql.q(column);
                java.util.regex.Pattern regex = java.util.regex.Pattern.compile(Patterns.java(p));
                long[] counts = {0, 0};
                Statement s = statement(c, job, stop);
                try (s; ResultSet rs = s.executeQuery(text)) {
                    while (rs.next()) {
                        String v = rs.getString(1);
                        long n = rs.getLong(2);
                        counts[1] += n;
                        if (Patterns.matches(regex, v)) counts[0] += n;
                    }
                } finally {
                    stop.remove(s);
                }
                matched = counts[0];
                total = counts[1];
                text = "-- checked in Data Quality with the Java expression " + Patterns.java(p) + "\n" + text;
            } else {
                Indicators.Indicator i = p.kind() == Patterns.Kind.SQL ? Indicators.SQL_MATCHING : Indicators.REGEX_MATCHING;
                Indicators.Template t = Indicators.template(i, job.flavour(), sql.version).orElseThrow();
                String literal = Patterns.literal(Patterns.expression(p, job.flavour()).getValue(), job.flavour());
                text = Indicators.fill(t.sql(), new Indicators.Fill(sql.table, sql.q(column), sql.where(sql.present(column)), null, null, literal));
                Object[] row = first(c, job, text, stop);
                matched = row == null || row[0] == null ? 0 : ((Number) row[0]).longValue();
                total = row == null || row.length < 2 || row[1] == null ? 0 : ((Number) row[1]).longValue();
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            Runs.Result m = new Runs.Result(column, "match:" + p.ref(), String.valueOf(matched), true, null, text, ms);
            listener.result(m, null);
            listener.result(new Runs.Result(column, "nomatch:" + p.ref(), String.valueOf(total - matched), true, null, text, ms), null);
            return m;
        } catch (SQLException | RuntimeException e) {
            String message = stop.stopped() ? "Stopped." : e instanceof SQLException x ? Jdbc.sqlMessage(x) : e.getMessage();
            Runs.Result r = new Runs.Result(column, "match:" + p.ref(), null, false, message, text, (System.nanoTime() - start) / 1_000_000);
            listener.result(r, null);
            return r;
        }
    }

    /** Whether a flavour matches regular expressions in the database (else Data Quality checks the distinct values). */
    static boolean inDatabase(String flavour, String version) {
        boolean regex = org.talaxia.dq.connections.Catalog.flavour(flavour).map(org.talaxia.dq.connections.Catalog.Flavour::regex).orElse(false);
        return regex && Indicators.template(Indicators.REGEX_MATCHING, flavour, version).filter(t -> !t.language().equals("SQL")).isPresent();
    }

    static String version(DatabaseMetaData md) {
        try {
            return md.getDatabaseMajorVersion() + "." + md.getDatabaseMinorVersion();
        } catch (SQLException | RuntimeException e) {
            return null;
        }
    }

    private static Runs.Result report(Listener listener, Runs.Result r) {
        listener.result(r, null);
        return r;
    }

    private static Runs.Result result(Query q, String value, String sql, long start) {
        return new Runs.Result(q.column(), q.indicator().id(), value, true, null, sql, (System.nanoTime() - start) / 1_000_000);
    }

    /** Inter-quartile range and range, from the figures they are made of. */
    private static void derived(Job job, Map<String, Runs.Result> done, Listener listener) {
        for (Analyses.ColumnDef c : job.definition().columns()) {
            for (String id : c.indicators()) {
                Indicators.Indicator i = Indicators.find(id).orElseThrow();
                if (i.shape() != Indicators.Shape.DERIVED || Indicators.unsupported(i, job.flavour()).isPresent()) continue;
                Runs.Result a = done.get(c.name() + "\u0000" + i.from().get(0));
                Runs.Result b = done.get(c.name() + "\u0000" + i.from().get(1));
                if (a == null || b == null || !a.ok() || !b.ok()) {
                    listener.result(new Runs.Result(c.name(), id, null, false, "Not worked out: " + i.from().get(0) + " or " + i.from().get(1) + " failed.",
                            null, 0L), null);
                    continue;
                }
                String v = a.value() == null || b.value() == null ? null : plain(new BigDecimal(a.value()).subtract(new BigDecimal(b.value())));
                listener.result(new Runs.Result(c.name(), id, v, true, null, null, 0L), null);
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------ JDBC

    static Statement statement(Connection c, Job job, Stop stop) throws SQLException {
        Statement s = c.createStatement();
        try {
            s.setQueryTimeout(job.queryTimeoutSeconds());
        } catch (SQLException e) {
            // a driver without query timeouts: the run's time limit still ends it
        }
        stop.add(s);
        return s;
    }

    static Object[] first(Connection c, Job job, String sql, Stop stop) throws SQLException {
        Statement s = statement(c, job, stop);
        try (s; ResultSet rs = s.executeQuery(sql)) {
            if (!rs.next()) return null;
            int n = rs.getMetaData().getColumnCount();
            Object[] row = new Object[n];
            for (int k = 0; k < n; k++) row[k] = rs.getObject(k + 1);
            return row;
        } finally {
            stop.remove(s);
        }
    }

    private static List<Object> column(Connection c, Job job, String sql, int max, Stop stop) throws SQLException {
        Statement s = statement(c, job, stop);
        try (s) {
            s.setMaxRows(max);
            try (ResultSet rs = s.executeQuery(sql)) {
                List<Object> out = new ArrayList<>();
                while (rs.next() && out.size() < max) out.add(rs.getObject(1));
                if (out.isEmpty()) throw new SQLException("The database gave no value at the position asked.");
                return out;
            }
        } finally {
            stop.remove(s);
        }
    }

    private static List<Runs.Value> frequency(Connection c, Job job, String sql, Analyses.ColumnDef def, Stop stop) throws SQLException {
        int max = job.definition().frequencyValues();
        Statement s = statement(c, job, stop);
        try (s) {
            s.setMaxRows(max);
            try (ResultSet rs = s.executeQuery(sql)) {
                ResultSetMetaData md = rs.getMetaData();
                int countColumn = md.getColumnCount();
                List<Runs.Value> out = new ArrayList<>();
                while (rs.next() && out.size() < max) {
                    Object v = rs.getObject(1);
                    long count = rs.getLong(countColumn);
                    if (v == null) out.add(new Runs.Value(null, true, false, count));
                    else if (def.hidden()) out.add(new Runs.Value(null, false, true, count));
                    else out.add(new Runs.Value(value(v, def), false, false, count));
                }
                return out;
            }
        } finally {
            stop.remove(s);
        }
    }

    static String quote(DatabaseMetaData md) {
        try {
            String q = md.getIdentifierQuoteString();
            return q == null || q.isBlank() ? "" : q.strip();
        } catch (SQLException e) {
            return "\"";
        }
    }

    // ---------------------------------------------------------------------------------------------------------- values

    /**
     * A value as Data Quality keeps it: decimals with the column's scale (12.50, as the database has it), dates ISO,
     * CHAR without its padding. Worked-out figures (averages, quartiles) are trimmed instead: {@link #plain}.
     */
    static String value(Object o, Analyses.ColumnDef def) {
        if (o == null) return null;
        if (o instanceof BigDecimal b) return b.toPlainString();
        if (o instanceof Double || o instanceof Float) return plain(BigDecimal.valueOf(((Number) o).doubleValue()));
        if (o instanceof Number n) return n.toString();
        if (o instanceof java.sql.Timestamp ts) return time(ts.toLocalDateTime());
        if (o instanceof LocalDateTime t) return time(t);
        if (o instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (o instanceof LocalDate d) return d.toString();
        if (o instanceof java.time.OffsetDateTime t) return t.toString();
        if (o instanceof byte[]) return "(binary)";
        if (o instanceof Boolean b) return b.toString();
        String s = o.toString();
        if (def != null && def.type() != null && def.type().toUpperCase(java.util.Locale.ROOT).matches("N?CHAR|BPCHAR|CHARACTER")) s = s.stripTrailing();
        return s;
    }

    private static String time(LocalDateTime t) {
        String s = t.format(SECONDS);
        return t.getNano() == 0 ? s : s + "." + String.format("%09d", t.getNano()).replaceAll("0+$", "");
    }

    static String plain(BigDecimal b) {
        if (b.signum() == 0) return "0";
        BigDecimal r = b.scale() > 6 ? b.setScale(6, RoundingMode.HALF_UP) : b;
        r = r.stripTrailingZeros();
        return r.toPlainString();
    }

    private static BigDecimal number(Object o) {
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return new BigDecimal(n.toString());
        return new BigDecimal(String.valueOf(o).strip());
    }

    private static String divide(Object sum, Object count) {
        if (sum == null || count == null) return null;
        BigDecimal c = number(count);
        if (c.signum() == 0) return null;
        return plain(number(sum).divide(c, MathContext.DECIMAL128));
    }
}
