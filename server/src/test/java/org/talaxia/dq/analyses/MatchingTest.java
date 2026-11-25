package org.talaxia.dq.analyses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The matching functions and the grouping, without a database. */
class MatchingTest {

    @Test
    void everyFunctionGivesASimilarityFromZeroToOne() {
        for (MatchFunctions.Function f : MatchFunctions.all()) {
            if (!f.rule()) continue;
            double same = MatchFunctions.similarity(f.id(), "svensson", "svensson");
            double other = MatchFunctions.similarity(f.id(), "svensson", "xqzt");
            assertThat(same).as(f.id()).isEqualTo(1.0, within(1e-9));
            assertThat(other).as(f.id()).isBetween(0.0, 1.0).isLessThan(1.0);
        }
        assertThat(MatchFunctions.similarity("jaro", "martha", "marhta")).isEqualTo(0.944444, within(1e-5));
        assertThat(MatchFunctions.similarity("jaroWinkler", "martha", "marhta")).isEqualTo(0.961111, within(1e-5));
        assertThat(MatchFunctions.similarity("levenshtein", "kitten", "sitting")).isEqualTo(1 - 3 / 7.0, within(1e-9));
        assertThat(MatchFunctions.similarity("soundex", "robert", "rupert")).isEqualTo(1.0);
        assertThat(MatchFunctions.similarity("cologne", "meyer", "maier")).isEqualTo(1.0);
        assertThat(MatchFunctions.similarity("cosine", "storgatan 12 b", "b storgatan 12")).isEqualTo(1.0, within(1e-9));
        // the libraries: Commons Text, Commons Codec and Data Quality's own
        assertThat(MatchFunctions.byLibrary()).containsKeys(MatchFunctions.TEXT, MatchFunctions.CODEC, MatchFunctions.DQ);
    }

    @Test
    void valuesAreComparedTrimmedInLowerCaseExceptByExact() {
        assertThat(MatchFunctions.prepare("jaroWinkler", "  Anna ")).isEqualTo("anna");
        assertThat(MatchFunctions.prepare("exact", " Anna")).isEqualTo(" Anna");
        assertThat(MatchFunctions.prepare("levenshtein", "   ")).isNull();
        assertThat(MatchFunctions.key("first", 3, "Svensson")).isEqualTo("sve");
        assertThat(MatchFunctions.key("doubleMetaphone", null, "Svensson")).isEqualTo(MatchFunctions.key("doubleMetaphone", null, "Svenson"));
        assertThat(MatchFunctions.key("soundex", null, "1234")).isNull();
    }

    @Test
    void pairsJoinGroupsAndAGroupWithAPairBelowConfidentIsToReview() {
        Analyses.Match m = Analyses.match(new Analyses.Match(List.of("id"), List.of(new Analyses.BlockingKey("last", "soundex", null)),
                List.of(new Analyses.Rule("person", List.of(new Analyses.RuleColumn("first", "jaroWinkler", 1.0, null),
                        new Analyses.RuleColumn("last", "jaroWinkler", 1.0, null), new Analyses.RuleColumn("email", "levenshtein", 1.0, null)), 0.85, 0.95)),
                null, null));
        List<String> cols = m.columns();
        List<String[]> rows = List.of(
                new String[] {"1", "svensson", "anna", "anna@x.se"},
                new String[] {"2", "svensson", "ana", "anna@x.se"},
                new String[] {"3", "svenson", "anna", "anna.s@x.se"},
                new String[] {"4", "svensson", "erik", "erik@y.se"},
                new String[] {"5", "berg", "lars", "lars@z.se"},
                new String[] {"6", "berg", "lars", "lars@z.se"},
                new String[] {"7", null, "lars", "lars@z.se"});
        assertThat(cols).containsExactly("id", "last", "first", "email");
        Matching.Outcome o = Matching.run(m, cols, rows, 1000, () -> false);
        assertThat(o.rowsNotBlocked()).isEqualTo(1);
        assertThat(o.groups()).hasSize(2);
        assertThat(o.groups().get(0).rows()).containsExactly(0, 1, 2);
        assertThat(o.groups().get(0).review()).isTrue();
        assertThat(o.groups().get(1).rows()).containsExactly(4, 5);
        assertThat(o.groups().get(1).review()).isFalse();
        assertThat(o.rowsInGroups()).isEqualTo(5);
        assertThat(Matching.sizes(o.groups())).containsEntry("2", 1L).containsEntry("3", 1L);
        // a block over the limit is not compared
        Matching.Outcome small = Matching.run(m, cols, rows, 2, () -> false);
        assertThat(small.blocksTooLarge()).isEqualTo(1);
        assertThat(small.groups()).hasSize(1);
    }
}
