package org.talaxia.dq.analyses;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.PatternSyntaxException;

import javax.xml.parsers.DocumentBuilderFactory;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.talaxia.dq.Times;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The pattern library: the system patterns of tdq-studio-se (read-only, from resources/patterns) and each project's own
 * patterns (in dq.db), often copies of system ones with a fix. A pattern is a regular expression (REGEX) or a SQL LIKE
 * pattern (SQL), with an expression per database language and a generic one ("SQL").
 *
 * <p>References: {@code sys:<folder>/<name>} for a system pattern, {@code p:<id>} for a project's.
 */
@Service
public class Patterns {

    public enum Kind {
        REGEX, SQL
    }

    /**
     * A pattern. expressions: language → the expression itself (no quotes, no SQL string escaping), as the library's
     * languages name them; "SQL" is the generic one.
     */
    public record Pattern(String ref, String name, String folder, Kind kind, String description, String purpose, Map<String, String> expressions,
            boolean system, Long id, String copiedFrom, String updatedAt, String updatedBy) {
    }

    /** What a Data Steward sends for a project pattern. */
    public record Body(String name, String folder, Kind kind, String description, Map<String, String> expressions, String copiedFrom) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;
    private final List<Pattern> system;

    public Patterns(JdbcClient db, ObjectMapper json) throws IOException {
        this.db = db;
        this.json = json;
        this.system = readSystem();
    }

    // ------------------------------------------------------------------------------------------------------- the library

    static List<Pattern> readSystem() throws IOException {
        List<Pattern> out = new ArrayList<>();
        PathMatchingResourcePatternResolver r = new PathMatchingResourcePatternResolver();
        for (Resource res : r.getResources("classpath*:patterns/**/*.pattern")) {
            String path = URLDecoder.decode(res.getURL().toString(), StandardCharsets.UTF_8).replace('\\', '/');
            int at = path.lastIndexOf("/patterns/");
            String[] parts = path.substring(at + "/patterns/".length()).split("/");
            // parts: regex|sql, folder, file
            String folder = parts.length >= 3 ? parts[1] : "";
            try (InputStream in = res.getInputStream()) {
                out.add(read(in, folder, "sql".equals(parts[0])));
            } catch (Exception e) {
                throw new IllegalStateException("The pattern " + path + " could not be read: " + e.getMessage(), e);
            }
        }
        out.sort(Comparator.comparing((Pattern p) -> p.folder().toLowerCase(Locale.ROOT)).thenComparing(p -> p.name().toLowerCase(Locale.ROOT)));
        return List.copyOf(out);
    }

    private static Pattern read(InputStream in, String folder, boolean like) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Element root = f.newDocumentBuilder().parse(in).getDocumentElement();
        String name = root.getAttribute("name").strip();
        String description = null;
        String purpose = null;
        NodeList tags = root.getElementsByTagName("taggedValue");
        for (int k = 0; k < tags.getLength(); k++) {
            Element e = (Element) tags.item(k);
            if ("Description".equals(e.getAttribute("tag"))) description = blank(e.getAttribute("value"));
            if ("Purpose".equals(e.getAttribute("tag"))) purpose = blank(e.getAttribute("value"));
        }
        Map<String, String> expressions = new LinkedHashMap<>();
        boolean sqlLike = like;
        NodeList comps = root.getElementsByTagName("components");
        for (int k = 0; k < comps.getLength(); k++) {
            Element c = (Element) comps.item(k);
            if ("SQL like".equalsIgnoreCase(c.getAttribute("expressionType"))) sqlLike = true;
            NodeList ex = c.getElementsByTagName("expression");
            for (int j = 0; j < ex.getLength(); j++) {
                Element e = (Element) ex.item(j);
                String lang = e.getAttribute("language");
                if (lang.equals("Mysql")) lang = "MySQL";
                expressions.putIfAbsent(lang, raw(e.getAttribute("body"), lang));
            }
        }
        String ref = "sys:" + folder + "/" + name;
        return new Pattern(ref, name, folder, sqlLike ? Kind.SQL : Kind.REGEX, description, purpose, expressions, true, null, null, null, null);
    }

    /** The library keeps expressions as SQL string literals ('...'); MySQL's also double their backslashes. */
    static String raw(String body, String language) {
        String b = body.strip();
        if (b.length() >= 2 && b.startsWith("'") && b.endsWith("'")) b = b.substring(1, b.length() - 1).replace("''", "'");
        if (language.equalsIgnoreCase("MySQL")) b = b.replace("\\\\", "\\");
        return b;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    public List<Pattern> system() {
        return system;
    }

    public List<Pattern> of(long projectId) {
        return db.sql("SELECT * FROM patterns WHERE project_id = ? ORDER BY folder COLLATE NOCASE, name COLLATE NOCASE").param(projectId)
                .query((rs, n) -> new Pattern("p:" + rs.getLong("id"), rs.getString("name"), rs.getString("folder"), Kind.valueOf(rs.getString("kind")),
                        rs.getString("description"), null, map(rs.getString("expressions")), false, rs.getLong("id"), rs.getString("copied_from"),
                        rs.getString("updated_at"), rs.getString("updated_by")))
                .list();
    }

    /** A pattern the project can use: a system one, or one of its own. */
    public Optional<Pattern> find(long projectId, String ref) {
        if (ref == null) return Optional.empty();
        if (ref.startsWith("sys:")) return system.stream().filter(p -> p.ref().equals(ref)).findFirst();
        if (ref.startsWith("p:")) {
            try {
                long id = Long.parseLong(ref.substring(2));
                return of(projectId).stream().filter(p -> p.id() == id).findFirst();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    public Pattern create(long projectId, Body b, String by) {
        Body c = clean(b);
        taken(projectId, c.name(), -1);
        String now = Times.now();
        db.sql("""
                INSERT INTO patterns (project_id, name, folder, kind, description, expressions, copied_from, created_at, created_by, updated_at, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(projectId, c.name(), c.folder(), c.kind().name(), c.description(), write(c.expressions()), c.copiedFrom(), now, by, now, by).update();
        long id = db.sql("SELECT id FROM patterns WHERE project_id = ? AND name = ?").params(projectId, c.name()).query(Long.class).single();
        return find(projectId, "p:" + id).orElseThrow();
    }

    public Pattern update(long projectId, long id, Body b, String by) {
        Body c = clean(b);
        taken(projectId, c.name(), id);
        db.sql("UPDATE patterns SET name = ?, folder = ?, kind = ?, description = ?, expressions = ?, updated_at = ?, updated_by = ? "
                + "WHERE project_id = ? AND id = ?")
                .params(c.name(), c.folder(), c.kind().name(), c.description(), write(c.expressions()), Times.now(), by, projectId, id).update();
        return find(projectId, "p:" + id).orElseThrow();
    }

    public boolean delete(long projectId, long id) {
        return db.sql("DELETE FROM patterns WHERE project_id = ? AND id = ?").params(projectId, id).update() > 0;
    }

    private void taken(long projectId, String name, long except) {
        if (db.sql("SELECT count(*) FROM patterns WHERE project_id = ? AND name = ? AND id <> ?").params(projectId, name, except)
                .query(Long.class).single() > 0) {
            throw new IllegalStateException("The project already has a pattern " + name + ".");
        }
    }

    static Body clean(Body b) {
        String name = b.name() == null ? "" : b.name().strip();
        if (name.isEmpty()) throw new IllegalArgumentException("A pattern needs a name.");
        if (name.length() > 80) throw new IllegalArgumentException("A pattern name has at most 80 characters.");
        String folder = b.folder() == null ? "" : b.folder().strip();
        if (folder.length() > 60) throw new IllegalArgumentException("A folder name has at most 60 characters.");
        Kind kind = b.kind() == null ? Kind.REGEX : b.kind();
        Map<String, String> ex = new LinkedHashMap<>();
        if (b.expressions() != null) {
            for (Map.Entry<String, String> e : b.expressions().entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null || e.getValue().isEmpty()) continue;
                if (e.getValue().length() > 2000) throw new IllegalArgumentException("An expression has at most 2000 characters.");
                ex.put(e.getKey().strip(), e.getValue());
            }
        }
        if (!ex.containsKey("SQL")) throw new IllegalArgumentException("Enter the expression (the generic one, used where a database has none of its own).");
        if (kind == Kind.REGEX) {
            for (Map.Entry<String, String> e : ex.entrySet()) {
                try {
                    java.util.regex.Pattern.compile(e.getValue());
                } catch (PatternSyntaxException x) {
                    throw new IllegalArgumentException("The " + e.getKey() + " expression is not a regular expression: " + x.getDescription() + ".");
                }
            }
        }
        String description = b.description() == null || b.description().isBlank() ? null : b.description().strip();
        if (description != null && description.length() > 500) throw new IllegalArgumentException("A description has at most 500 characters.");
        return new Body(name, folder, kind, description, ex, b.copiedFrom());
    }

    private Map<String, String> map(String text) {
        try {
            return json.readValue(text, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A pattern in dq.db could not be read.");
        }
    }

    private String write(Map<String, String> m) {
        try {
            return json.writeValueAsString(m);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------------------------ the expression for a database

    /** The library languages to look in for a flavour, in order: its own, then the generic SQL, then the others. */
    static List<String> languages(String flavour) {
        List<String> l = new ArrayList<>();
        switch (flavour) {
            case "MySQL" -> l.add("MySQL");
            case "Oracle" -> l.add("Oracle");
            case "PostgreSQL" -> l.add("PostgreSQL");
            default -> l.add(flavour);
        }
        for (String x : List.of("SQL", "Java", "PostgreSQL", "Oracle", "MySQL")) if (!l.contains(x)) l.add(x);
        return l;
    }

    /** The expression a flavour runs (the language it came from, and the expression). */
    public static Map.Entry<String, String> expression(Pattern p, String flavour) {
        for (String lang : languages(flavour)) {
            String e = p.expressions().get(lang);
            if (e != null) return Map.entry(lang, e);
        }
        Map.Entry<String, String> any = p.expressions().entrySet().iterator().next();
        return Map.entry(any.getKey(), any.getValue());
    }

    /** The regular expression Data Quality itself checks values with (Java; POSIX classes such as [:digit:] translated). */
    public static String java(Pattern p) {
        for (String lang : List.of("Java", "SQL", "PostgreSQL", "Oracle", "MySQL")) {
            String e = p.expressions().get(lang);
            if (e != null) return posixToJava(e);
        }
        return posixToJava(p.expressions().values().iterator().next());
    }

    /** [[:digit:]] → [\p{Digit}] and the other POSIX classes, which Java's regular expressions don't know. */
    static String posixToJava(String regex) {
        String r = regex;
        String[][] classes = {{"[:digit:]", "\\p{Digit}"}, {"[:alpha:]", "\\p{Alpha}"}, {"[:alnum:]", "\\p{Alnum}"}, {"[:upper:]", "\\p{Upper}"},
                {"[:lower:]", "\\p{Lower}"}, {"[:punct:]", "\\p{Punct}"}, {"[:xdigit:]", "\\p{XDigit}"}, {"[:space:]", "\\s"}, {"[:blank:]", " \\t"},
                {"[:cntrl:]", "\\p{Cntrl}"}, {"[:print:]", "\\p{Print}"}, {"[:graph:]", "\\p{Graph}"}};
        for (String[] c : classes) r = r.replace(c[0], c[1]);
        return r;
    }

    /** The expression as a SQL string literal for the flavour (MySQL reads backslashes in literals as escapes). */
    public static String literal(String expression, String flavour) {
        String e = expression.replace("'", "''");
        if (flavour.equals("MySQL")) e = e.replace("\\", "\\\\");
        return "'" + e + "'";
    }

    /** Checks values against a regular expression, as Data Quality does: found anywhere, the pattern's anchors decide. */
    public static boolean matches(java.util.regex.Pattern regex, String value) {
        return value != null && regex.matcher(value).find();
    }

    /** A SQL LIKE pattern as a Java regular expression (% any characters, _ one), for the tester. */
    public static java.util.regex.Pattern likeToRegex(String like) {
        StringBuilder sb = new StringBuilder("^");
        for (char ch : like.toCharArray()) {
            if (ch == '%') sb.append(".*");
            else if (ch == '_') sb.append('.');
            else sb.append(java.util.regex.Pattern.quote(String.valueOf(ch)));
        }
        return java.util.regex.Pattern.compile(sb.append('$').toString(), java.util.regex.Pattern.DOTALL);
    }
}
