package org.talaxia.dq.analyses;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.commons.codec.StringEncoder;
import org.apache.commons.codec.language.Caverphone1;
import org.apache.commons.codec.language.Caverphone2;
import org.apache.commons.codec.language.ColognePhonetic;
import org.apache.commons.codec.language.DaitchMokotoffSoundex;
import org.apache.commons.codec.language.DoubleMetaphone;
import org.apache.commons.codec.language.MatchRatingApproachEncoder;
import org.apache.commons.codec.language.Metaphone;
import org.apache.commons.codec.language.Nysiis;
import org.apache.commons.codec.language.RefinedSoundex;
import org.apache.commons.codec.language.Soundex;
import org.apache.commons.codec.language.bm.BeiderMorseEncoder;
import org.apache.commons.text.similarity.CosineSimilarity;
import org.apache.commons.text.similarity.FuzzyScore;
import org.apache.commons.text.similarity.HammingDistance;
import org.apache.commons.text.similarity.JaccardSimilarity;
import org.apache.commons.text.similarity.JaroWinklerSimilarity;
import org.apache.commons.text.similarity.LevenshteinDistance;
import org.apache.commons.text.similarity.LongestCommonSubsequence;

/**
 * The functions of match analyses: similarities for match rules (0 to 1) and keys for blocking. All of Apache Commons
 * Text's similarities and Commons Codec's phonetic encoders, and a few of Data Quality's own (exact, Jaro, q-grams).
 * Talend's dataquality-record-linkage adds its functions here when its repository can be reached from the build.
 *
 * <p>
 * Values are compared trimmed and in lower case, except by Exact; a phonetic function gives 1 when both values encode
 * the same, else 0.
 */
public final class MatchFunctions {
    private MatchFunctions() {
    }

    public static final String TEXT = "Apache Commons Text";
    public static final String CODEC = "Apache Commons Codec";
    public static final String DQ = "Data Quality";

    /** For: rule (a similarity), blocking (a key), or both (phonetic encoders). needsN: blocking keys of the first or last n characters. */
    public record Function(String id, String label, String library, String description, boolean rule, boolean blocking, boolean needsN) {
    }

    interface Similarity {
        double of(String a, String b);
    }

    private static final Map<String, Function> FUNCTIONS = new LinkedHashMap<>();
    private static final Map<String, Similarity> SIMILARITIES = new HashMap<>();
    private static final Map<String, java.util.function.Supplier<StringEncoder>> ENCODERS = new LinkedHashMap<>();

    private static void similarity(String id, String label, String library, String description, Similarity s) {
        FUNCTIONS.put(id, new Function(id, label, library, description, true, false, false));
        SIMILARITIES.put(id, s);
    }

    private static void encoder(String id, String label, String description, java.util.function.Supplier<StringEncoder> e) {
        FUNCTIONS.put(id, new Function(id, label, CODEC, description, true, true, false));
        ENCODERS.put(id, e);
    }

    static {
        similarity("exact", "Exact", DQ, "The same value, case and spaces included.", (a, b) -> a.equals(b) ? 1 : 0);
        similarity("exactIgnoreCase", "Exact, ignoring case", DQ, "The same value, trimmed, in any case.", (a, b) -> a.equals(b) ? 1 : 0);
        similarity("levenshtein", "Levenshtein", TEXT, "1 − edits ÷ length of the longer value: typos, missing letters.", MatchFunctions::levenshtein);
        similarity("jaro", "Jaro", DQ, "Characters in common and transpositions: short values such as names.", MatchFunctions::jaro);
        similarity("jaroWinkler", "Jaro-Winkler", TEXT, "Jaro, with more weight on a common beginning: names.",
                (a, b) -> new JaroWinklerSimilarity().apply(a, b));
        similarity("qgrams", "q-grams", DQ, "Groups of three characters in common: words in another order, longer values.", MatchFunctions::qgrams);
        similarity("jaccard", "Jaccard", TEXT, "Characters in common ÷ characters of either value.", (a, b) -> new JaccardSimilarity().apply(a, b));
        similarity("cosine", "Cosine (words)", TEXT, "Words in common, in any order: addresses, company names.", MatchFunctions::cosine);
        similarity("hamming", "Hamming", TEXT, "Positions that differ, for values of one length (codes, phone numbers); 0 when lengths differ.",
                MatchFunctions::hamming);
        similarity("longestCommonSubsequence", "Longest common subsequence", TEXT, "The longest run of characters in order in both ÷ the longer length.",
                (a, b) -> Math.max(a.length(), b.length()) == 0 ? 1 : (double) new LongestCommonSubsequence().apply(a, b) / Math.max(a.length(), b.length()));
        similarity("fuzzyScore", "Fuzzy score", TEXT, "Characters of the shorter value found in order in the longer, bonus for runs.",
                MatchFunctions::fuzzy);
        encoder("soundex", "Soundex", "Sounds alike in English (American Soundex).", Soundex::new);
        encoder("refinedSoundex", "Refined Soundex", "Soundex with finer letter groups.", RefinedSoundex::new);
        encoder("metaphone", "Metaphone", "English pronunciation.", Metaphone::new);
        encoder("doubleMetaphone", "Double Metaphone", "English pronunciation and its alternate, for names of many origins.", DoubleMetaphone::new);
        encoder("caverphone1", "Caverphone 1", "New Zealand names (first version).", Caverphone1::new);
        encoder("caverphone2", "Caverphone 2", "New Zealand names.", Caverphone2::new);
        encoder("cologne", "Cologne phonetics", "Kölner Phonetik: German names.", ColognePhonetic::new);
        encoder("nysiis", "NYSIIS", "New York State identification: names.", Nysiis::new);
        encoder("matchRating", "Match rating approach", "Western Airlines' name comparison.", MatchRatingApproachEncoder::new);
        encoder("daitchMokotoff", "Daitch-Mokotoff Soundex", "Slavic and Germanic (Jewish) names; any of a name's codes may agree.", DaitchMokotoffSoundex::new);
        encoder("beiderMorse", "Beider-Morse", "Names of many languages, by their likely pronunciations (slower).", BeiderMorseEncoder::new);
        FUNCTIONS.put("lowerTrim", new Function("lowerTrim", "Lower case, trimmed", DQ, "The value in lower case without leading and trailing spaces.",
                false, true, false));
        FUNCTIONS.put("first", new Function("first", "First n characters", DQ, "The first n characters, lower case.", false, true, true));
        FUNCTIONS.put("last", new Function("last", "Last n characters", DQ, "The last n characters, lower case.", false, true, true));
        // exact also blocks: the value itself
        FUNCTIONS.put("exact", new Function("exact", "Exact", DQ, "The same value, case and spaces included.", true, true, false));
    }

    public static List<Function> all() {
        return List.copyOf(FUNCTIONS.values());
    }

    public static Optional<Function> find(String id) {
        return Optional.ofNullable(id == null ? null : FUNCTIONS.get(id));
    }

    /** Values as compared: trimmed and lower case, except for Exact; blank is null. */
    static String prepare(String function, String v) {
        if (v == null) return null;
        if ("exact".equals(function)) return v.isEmpty() ? null : v;
        String t = v.strip();
        return t.isEmpty() ? null : t.toLowerCase(Locale.ROOT);
    }

    /** The similarity of two prepared values (not null), 0 to 1. */
    static double similarity(String function, String a, String b) {
        Similarity s = SIMILARITIES.get(function);
        if (s != null) return s.of(a, b);
        java.util.function.Supplier<StringEncoder> e = ENCODERS.get(function);
        if (e == null) throw new IllegalArgumentException("There is no matching function " + function + ".");
        if ("matchRating".equals(function)) return new MatchRatingApproachEncoder().isEncodeEquals(a, b) ? 1 : 0;
        if ("daitchMokotoff".equals(function)) {
            Set<String> x = codes(new DaitchMokotoffSoundex().soundex(a));
            Set<String> y = codes(new DaitchMokotoffSoundex().soundex(b));
            x.retainAll(y);
            return x.isEmpty() ? 0 : 1;
        }
        String x = encode(function, a);
        String y = encode(function, b);
        return x != null && !x.isEmpty() && x.equals(y) ? 1 : 0;
    }

    private static Set<String> codes(String s) {
        Set<String> out = new HashSet<>();
        for (String c : s.split("\\|")) if (!c.isBlank()) out.add(c);
        return out;
    }

    /** A phonetic code; null when the encoder can't encode the value (no letters it knows). */
    static String encode(String function, String v) {
        try {
            String code = ENCODERS.get(function).get().encode(v);
            if ("daitchMokotoff".equals(function) && code != null) code = code.split("\\|")[0];
            return code == null || code.isBlank() ? null : code;
        } catch (Exception e) {
            return null;
        }
    }

    /** A blocking key part; null: the row has no key and is not compared. */
    static String key(String function, Integer n, String raw) {
        if (raw == null) return null;
        String v = prepare(function, raw);
        if (v == null) return null;
        return switch (function) {
            case "exact", "lowerTrim" -> v;
            case "first" -> v.substring(0, Math.min(n == null ? 3 : n, v.length()));
            case "last" -> v.substring(Math.max(0, v.length() - (n == null ? 3 : n)));
            default -> encode(function, v);
        };
    }

    // ---------------------------------------------------------------------------------------------- the functions

    static double levenshtein(String a, String b) {
        int max = Math.max(a.length(), b.length());
        return max == 0 ? 1 : 1.0 - (double) LevenshteinDistance.getDefaultInstance().apply(a, b) / max;
    }

    static double hamming(String a, String b) {
        if (a.length() != b.length()) return 0;
        return a.isEmpty() ? 1 : 1.0 - (double) new HammingDistance().apply(a, b) / a.length();
    }

    static double fuzzy(String a, String b) {
        String longer = a.length() >= b.length() ? a : b;
        String shorter = longer == a ? b : a;
        FuzzyScore f = new FuzzyScore(Locale.ROOT);
        int best = f.fuzzyScore(shorter, shorter);
        return best == 0 ? 0 : Math.min(1.0, (double) f.fuzzyScore(longer, shorter) / best);
    }

    static double cosine(String a, String b) {
        java.util.function.Function<String, Map<CharSequence, Integer>> words = s -> {
            Map<CharSequence, Integer> m = new HashMap<>();
            for (String w : s.split("[\\s,.;:/-]+")) if (!w.isEmpty()) m.merge(w, 1, Integer::sum);
            return m;
        };
        Map<CharSequence, Integer> x = words.apply(a);
        Map<CharSequence, Integer> y = words.apply(b);
        if (x.isEmpty() || y.isEmpty()) return x.isEmpty() && y.isEmpty() ? 1 : 0;
        return new CosineSimilarity().cosineSimilarity(x, y);
    }

    /** Jaro similarity. */
    static double jaro(String a, String b) {
        if (a.equals(b)) return 1;
        int la = a.length(), lb = b.length();
        if (la == 0 || lb == 0) return 0;
        int range = Math.max(0, Math.max(la, lb) / 2 - 1);
        boolean[] ma = new boolean[la], mb = new boolean[lb];
        int matches = 0;
        for (int i = 0; i < la; i++) {
            for (int j = Math.max(0, i - range); j < Math.min(lb, i + range + 1); j++) {
                if (!mb[j] && a.charAt(i) == b.charAt(j)) {
                    ma[i] = mb[j] = true;
                    matches++;
                    break;
                }
            }
        }
        if (matches == 0) return 0;
        int t = 0;
        for (int i = 0, j = 0; i < la; i++) {
            if (!ma[i]) continue;
            while (!mb[j]) j++;
            if (a.charAt(i) != b.charAt(j)) t++;
            j++;
        }
        double m = matches;
        return (m / la + m / lb + (m - t / 2.0) / m) / 3.0;
    }

    /** q-grams (q = 3, padded): 1 − grams not shared ÷ all grams, as SimMetrics' q-grams distance which tdq-studio-se uses. */
    static double qgrams(String a, String b) {
        Map<String, Integer> x = grams(a);
        Map<String, Integer> y = grams(b);
        Set<String> all = new HashSet<>(x.keySet());
        all.addAll(y.keySet());
        int diff = 0, total = 0;
        for (String g : all) {
            int p = x.getOrDefault(g, 0), q = y.getOrDefault(g, 0);
            diff += Math.abs(p - q);
            total += p + q;
        }
        return total == 0 ? 1 : 1.0 - (double) diff / total;
    }

    private static Map<String, Integer> grams(String s) {
        String p = "##" + s + "##";
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i + 3 <= p.length(); i++) m.merge(p.substring(i, i + 3), 1, Integer::sum);
        return m;
    }

    /** For the API: the functions grouped by library. */
    public static Map<String, List<Function>> byLibrary() {
        Map<String, List<Function>> out = new LinkedHashMap<>();
        for (Function f : FUNCTIONS.values()) out.computeIfAbsent(f.library(), k -> new ArrayList<>()).add(f);
        return out;
    }
}
