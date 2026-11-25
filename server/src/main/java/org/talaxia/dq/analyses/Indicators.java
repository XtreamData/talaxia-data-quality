package org.talaxia.dq.analyses;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.springframework.core.io.ClassPathResource;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The indicators of DQ 0.2.0 (simple, text and summary statistics, value frequency), each read from its tdq-studio-se
 * {@code .definition} file (resources/indicators): its description and its SQL template per database flavour, the
 * generic SQL ("SQL") where a flavour has none. Some indicators are worked out from others (inter-quartile range,
 * range) as tdq-studio-se does.
 */
public final class Indicators {
    private Indicators() {}

    /** What a column holds, from its JDBC type: indicators apply by kind. */
    public enum Kind {
        TEXT, NUMBER, DATE, OTHER;

        public static Kind of(int jdbcType) {
            return switch (jdbcType) {
                case java.sql.Types.CHAR, java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR, java.sql.Types.NCHAR, java.sql.Types.NVARCHAR,
                        java.sql.Types.LONGNVARCHAR -> TEXT;
                case java.sql.Types.TINYINT, java.sql.Types.SMALLINT, java.sql.Types.INTEGER, java.sql.Types.BIGINT, java.sql.Types.REAL,
                        java.sql.Types.FLOAT, java.sql.Types.DOUBLE, java.sql.Types.NUMERIC, java.sql.Types.DECIMAL -> NUMBER;
                case java.sql.Types.DATE, java.sql.Types.TIMESTAMP, java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> DATE;
                default -> OTHER;
            };
        }
    }

    /** How a result is read: one value; SUM and COUNT divided; a value at a position of the sorted column; rows of value and count. */
    public enum Shape {
        VALUE, AVERAGE, PERCENTILE, FREQUENCY, DERIVED
    }

    public record Group(String id, String label, String description) {
    }

    /**
     * An indicator. file: its definition (none for one worked out from others: from); percentile: for median and
     * quartiles, the share of the sorted values below it.
     */
    public record Indicator(String id, String group, String label, String file, Set<Kind> kinds, Shape shape, String percentile,
            List<String> from, String description) {
    }

    /** An indicator as a flavour runs it: the template (null: worked out from others), and whether it is the flavour's own. */
    public record Template(String sql, String language) {
    }

    public static final List<Group> GROUPS = List.of(
            new Group("simple", "Simple statistics", "Nulls, blanks, the default value, distinct, unique and duplicate values"),
            new Group("text", "Text statistics", "Lengths of the values: without blanks and nulls, with blanks, with nulls, with both"),
            new Group("summary", "Summary statistics", "Minimum, maximum, mean, median and quartiles of numbers; minimum and maximum of dates"),
            new Group("frequency", "Value frequency", "The most and least frequent values, with their counts"),
            new Group("pattern", "Pattern frequency", "The most and least frequent shapes of the values: letters as a and A, digits as 9"),
            new Group("date", "Date frequency", "How many values fall in each year, quarter, month or ISO week"),
            new Group("matching", "Pattern matching", "Values checked against patterns of the library: regular expressions and SQL LIKE"));

    /** How a frequency table groups the values: as they are, by their shape, or by a part of the date. */
    public enum Expr {
        NONE, PATTERN, YEAR, QUARTER, MONTH, WEEK
    }

    /** Pattern matching, one query per pattern of a column: regular expression or SQL LIKE. Not chosen as indicators. */
    public static final Indicator REGEX_MATCHING = new Indicator("regexMatching", "matching", "Regular expression matching", "Regular Expression Matching",
            Set.of(Kind.TEXT), Shape.VALUE, null, List.of(), null);
    public static final Indicator SQL_MATCHING = new Indicator("sqlMatching", "matching", "SQL pattern matching", "SQL Pattern Matching", Set.of(Kind.TEXT),
            Shape.VALUE, null, List.of(), null);

    private static final Set<Kind> ALL = Set.of(Kind.TEXT, Kind.NUMBER, Kind.DATE, Kind.OTHER);
    private static final Set<Kind> TEXT = Set.of(Kind.TEXT);
    private static final Set<Kind> NUMBER = Set.of(Kind.NUMBER);
    private static final Set<Kind> ORDERED = Set.of(Kind.NUMBER, Kind.DATE);

    /** The row count: once per run, for the table (it is not chosen per column). */
    public static final Indicator ROW_COUNT = new Indicator("rowCount", "simple", "Row count", "Row Count", ALL, Shape.VALUE, null, List.of(), null);

    public static final List<Indicator> LIST;
    static {
        List<Indicator> l = new ArrayList<>();
        l.add(new Indicator("nullCount", "simple", "Null count", "Null Count", ALL, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("blankCount", "simple", "Blank count", "Blank Count", TEXT, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("defaultValueCount", "simple", "Default value count", "Default Value Count", ALL, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("distinctCount", "simple", "Distinct count", "Distinct Count", ALL, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("uniqueCount", "simple", "Unique count", "Unique Count", ALL, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("duplicateCount", "simple", "Duplicate count", "Duplicate Count", ALL, Shape.VALUE, null, List.of(), null));
        // id suffix, definition suffix, label suffix
        String[][] lengths = {{"", "", ""}, {"WithBlank", " With Blank", " with blanks"}, {"WithNull", " With Null", " with nulls"},
                {"WithBlankAndNull", " With Blank and Null", " with blanks and nulls"}};
        for (String[] s : lengths) {
            String with = s[2];
            l.add(new Indicator("minLength" + s[0], "text", "Minimal length" + with, "Minimal Length" + s[1], TEXT, Shape.VALUE, null, List.of(), null));
            l.add(new Indicator("maxLength" + s[0], "text", "Maximal length" + with, "Maximal Length" + s[1], TEXT, Shape.VALUE, null, List.of(), null));
            l.add(new Indicator("avgLength" + s[0], "text", "Average length" + with, "Average Length" + s[1], TEXT, Shape.AVERAGE, null, List.of(), null));
        }
        l.add(new Indicator("minimum", "summary", "Minimum", "Minimum", ORDERED, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("maximum", "summary", "Maximum", "Maximum", ORDERED, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("mean", "summary", "Mean", "Mean", NUMBER, Shape.AVERAGE, null, List.of(), null));
        l.add(new Indicator("median", "summary", "Median", "Median", NUMBER, Shape.PERCENTILE, "0.5", List.of(), null));
        l.add(new Indicator("lowerQuartile", "summary", "Lower quartile", "Lower Quartile", NUMBER, Shape.PERCENTILE, "0.25", List.of(), null));
        l.add(new Indicator("upperQuartile", "summary", "Upper quartile", "Upper Quartile", NUMBER, Shape.PERCENTILE, "0.75", List.of(), null));
        l.add(new Indicator("iqr", "summary", "Inter-quartile range", null, NUMBER, Shape.DERIVED, null, List.of("upperQuartile", "lowerQuartile"),
                "The spread of the middle half of the values: upper quartile minus lower quartile."));
        l.add(new Indicator("range", "summary", "Range", null, NUMBER, Shape.DERIVED, null, List.of("maximum", "minimum"),
                "The difference between the highest and the lowest value."));
        l.add(new Indicator("sum", "summary", "Sum", "Sum", NUMBER, Shape.VALUE, null, List.of(), null));
        l.add(new Indicator("frequencyTable", "frequency", "Frequency table", "Frequency Table", ALL, Shape.FREQUENCY, null, List.of(), null));
        l.add(new Indicator("lowFrequencyTable", "frequency", "Low frequency table", "Low Frequency Table", ALL, Shape.FREQUENCY, null, List.of(), null));
        l.add(new Indicator("patternFrequencyTable", "pattern", "Pattern frequency table", "Pattern Frequency Table", TEXT, Shape.FREQUENCY, null, List.of(),
                null));
        l.add(new Indicator("patternLowFrequencyTable", "pattern", "Pattern low frequency table", "Pattern Low Frequency Table", TEXT, Shape.FREQUENCY, null,
                List.of(), null));
        Set<Kind> dates = Set.of(Kind.DATE);
        for (String part : List.of("Year", "Quarter", "Month", "Week")) {
            String id = part.toLowerCase(java.util.Locale.ROOT);
            l.add(new Indicator(id + "FrequencyTable", "date", part + " frequency table", part + " Frequency Table", dates, Shape.FREQUENCY, null, List.of(),
                    null));
            l.add(new Indicator(id + "LowFrequencyTable", "date", part + " low frequency table", part + " Low Frequency Table", dates, Shape.FREQUENCY, null,
                    List.of(), null));
        }
        LIST = List.copyOf(l);
    }

    /** What a new analysis ticks for a column of each kind. */
    public static final Map<Kind, List<String>> DEFAULTS = Map.of(
            Kind.TEXT, List.of("nullCount", "blankCount", "distinctCount", "uniqueCount", "duplicateCount", "minLength", "maxLength", "avgLength",
                    "frequencyTable", "patternFrequencyTable"),
            Kind.NUMBER, List.of("nullCount", "distinctCount", "uniqueCount", "duplicateCount", "minimum", "maximum", "mean", "median", "lowerQuartile",
                    "upperQuartile"),
            Kind.DATE, List.of("nullCount", "distinctCount", "uniqueCount", "duplicateCount", "minimum", "maximum", "yearFrequencyTable"),
            Kind.OTHER, List.of("nullCount", "distinctCount"));

    /**
     * Indicators a flavour cannot run, though the template exists: what the test kit found, with the reason shown in
     * the grid. Empty for PostgreSQL and MySQL (the test kit of DQ 0.2.0); others are added as the kit covers them.
     */
    static final Map<String, Map<String, String>> UNSUPPORTED = Map.of(
            "Microsoft SQL Server", Map.of(),
            "SQLite", Map.of("median", "SQLite runs the generic SQL, a self-join of the whole table: too slow beyond a few thousand rows.",
                    "lowerQuartile", "SQLite runs the generic SQL, a self-join of the whole table: too slow beyond a few thousand rows.",
                    "upperQuartile", "SQLite runs the generic SQL, a self-join of the whole table: too slow beyond a few thousand rows."));

    /** A template for a language, for databases of this version and later ("": any version). */
    record Versioned(String version, String body) {
    }

    private static final Map<String, Map<String, List<Versioned>>> TEMPLATES = new LinkedHashMap<>();
    private static final Map<String, String> DESCRIPTIONS = new LinkedHashMap<>();
    /** Pattern frequency: per language, the characters replaced and what replaces them (letters a / A, digits 9). */
    private static final Map<String, String[]> MAPPINGS = new LinkedHashMap<>();

    static {
        List<String> files = new ArrayList<>();
        files.add(ROW_COUNT.file());
        files.add(REGEX_MATCHING.file());
        files.add(SQL_MATCHING.file());
        for (Indicator i : LIST) if (i.file() != null) files.add(i.file());
        for (String f : files) read(f);
    }

    public static Expr expr(Indicator i) {
        if (i.group().equals("pattern")) return Expr.PATTERN;
        if (i.group().equals("date")) return Expr.valueOf(i.id().replace("LowFrequencyTable", "").replace("FrequencyTable", "").toUpperCase(java.util.Locale.ROOT));
        return Expr.NONE;
    }

    /** The characters pattern frequency replaces for a flavour (its own mapping, else the generic one). */
    public static String[] mapping(String flavour) {
        return MAPPINGS.getOrDefault(flavour, MAPPINGS.get("SQL"));
    }

    private static void read(String file) {
        try (InputStream in = new ClassPathResource("indicators/" + file + ".definition").getInputStream()) {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setNamespaceAware(false);
            Element root = f.newDocumentBuilder().parse(in).getDocumentElement();
            Map<String, List<Versioned>> byLanguage = new LinkedHashMap<>();
            NodeList exprs = root.getElementsByTagName("sqlGenericExpression");
            for (int k = 0; k < exprs.getLength(); k++) {
                Element e = (Element) exprs.item(k);
                byLanguage.computeIfAbsent(e.getAttribute("language"), x -> new ArrayList<>()).add(new Versioned(e.getAttribute("version"), e.getAttribute("body")));
            }
            TEMPLATES.put(file, byLanguage);
            if (file.startsWith("Pattern Frequency")) {
                NodeList maps = root.getElementsByTagName("charactersMapping");
                for (int k = 0; k < maps.getLength(); k++) {
                    Element e = (Element) maps.item(k);
                    MAPPINGS.putIfAbsent(e.getAttribute("language"), new String[] {e.getAttribute("charactersToReplace"), e.getAttribute("replacementCharacters")});
                }
            }
            NodeList tags = root.getElementsByTagName("taggedValue");
            for (int k = 0; k < tags.getLength(); k++) {
                Element e = (Element) tags.item(k);
                if ("Description".equals(e.getAttribute("tag"))) DESCRIPTIONS.put(file, sentence(e.getAttribute("value")));
            }
        } catch (IOException | javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException e) {
            throw new IllegalStateException("The indicator definition " + file + " could not be read: " + e.getMessage(), e);
        }
    }

    private static String sentence(String s) {
        String t = s.strip();
        if (t.isEmpty()) return t;
        t = Character.toUpperCase(t.charAt(0)) + t.substring(1);
        return t.endsWith(".") ? t : t + ".";
    }

    public static Optional<Indicator> find(String id) {
        if (ROW_COUNT.id().equals(id)) return Optional.of(ROW_COUNT);
        return LIST.stream().filter(i -> i.id().equals(id)).findFirst();
    }

    public static String description(Indicator i) {
        return i.description() != null ? i.description() : DESCRIPTIONS.getOrDefault(i.file(), "");
    }

    /** The flavour's own template, else the generic SQL; empty for an indicator worked out from others. Any database version. */
    public static Optional<Template> template(Indicator i, String flavour) {
        return template(i, flavour, null);
    }

    /**
     * The flavour's own template for the database's version (the one for the highest version not above it, else the
     * one for any version), else the generic SQL; empty for an indicator worked out from others.
     */
    public static Optional<Template> template(Indicator i, String flavour, String dbVersion) {
        if (i.file() == null) return Optional.empty();
        Map<String, List<Versioned>> t = TEMPLATES.getOrDefault(i.file(), Map.of());
        for (String lang : List.of(flavour, "SQL")) {
            List<Versioned> vs = t.get(lang);
            if (vs == null || vs.isEmpty()) continue;
            Versioned best = null;
            for (Versioned v : vs) {
                if (v.version().isEmpty()) {
                    if (best == null) best = v;
                } else if (dbVersion != null && compare(v.version(), dbVersion) <= 0 && (best == null || best.version().isEmpty()
                        || compare(v.version(), best.version()) > 0)) {
                    best = v;
                }
            }
            if (best != null) return Optional.of(new Template(best.body(), lang));
        }
        return Optional.empty();
    }

    /** 8.0 against 8.4.3: by their numbers, as far as both go. */
    static int compare(String a, String b) {
        String[] x = a.split("[^0-9]+");
        String[] y = b.split("[^0-9]+");
        for (int k = 0; k < Math.min(x.length, y.length); k++) {
            if (x[k].isEmpty() || y[k].isEmpty()) continue;
            int c = Long.compare(Long.parseLong(x[k]), Long.parseLong(y[k]));
            if (c != 0) return c;
        }
        return 0;
    }

    /** Why the flavour cannot run the indicator; empty when it can. */
    public static Optional<String> unsupported(Indicator i, String flavour) {
        String r = UNSUPPORTED.getOrDefault(flavour, Map.of()).get(i.id());
        if (r != null) return Optional.of(r);
        for (String f : i.from()) {
            Optional<String> base = unsupported(find(f).orElseThrow(), flavour);
            if (base.isPresent()) return base;
        }
        if (i.file() != null && template(i, flavour).isEmpty()) return Optional.of("No SQL for this database in the indicator library.");
        return Optional.empty();
    }

    /** The values a template needs, as tdq-studio-se names them. */
    public record Fill(String table, String column, String where, String limitRow, String limitOffset, String pattern) {
        public Fill(String table, String column, String where, String limitRow, String limitOffset) {
            this(table, column, where, limitRow, limitOffset, null);
        }
    }

    /** The template with its placeholders filled in. where: the row filter and any condition of the indicator, or null. */
    public static String fill(String template, Fill f) {
        boolean hasWhere = f.where() != null && !f.where().isBlank();
        String s = template.replace("<%=__TABLE_NAME__%>", f.table())
                .replace("<%=__COLUMN_NAMES__%>", f.column())
                .replace("<%=__GROUP_BY_ALIAS__%>", f.column())
                .replace("<%=__WHERE_CLAUSE__%>", hasWhere ? "WHERE " + f.where() : "")
                .replace("<%=__AND_WHERE_CLAUSE__%>", hasWhere ? "AND " + f.where() : "");
        if (f.pattern() != null) s = s.replace("<%=__PATTERN_EXPR__%>", f.pattern());
        if (f.limitRow() != null) {
            long row = Long.parseLong(f.limitRow());
            long offset = Long.parseLong(f.limitOffset());
            s = s.replace("<%=__LIMIT_ROW_PLUS_OFFSET__%>", String.valueOf(row + offset)).replace("<%=__LIMIT_ROW__%>", f.limitRow())
                    .replace("<%=__LIMIT_OFFSET__%>", f.limitOffset());
        }
        return s.replaceAll("[ \\t]{2,}", " ").strip();
    }

    /** A template that reads a value at a position of the sorted column (LIMIT / OFFSET), instead of computing it. */
    public static boolean positional(String template) {
        return template.contains("__LIMIT_OFFSET__") || template.contains("__LIMIT_ROW__");
    }
}
