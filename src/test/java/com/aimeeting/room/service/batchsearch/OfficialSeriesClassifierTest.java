package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.BatchSearchFixtures.QuestionFixture;
import com.aimeeting.room.service.batchsearch.OfficialSeriesQuery.Kind;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfficialSeriesClassifierTest {

    private static final LocalDate D_0903 = LocalDate.of(2026, 9, 3);
    private static final LocalDate D_1202 = LocalDate.of(2026, 12, 2);

    @Test
    void classifiesExactlyTheExpected17QuestionsAcrossAll86() {
        Map<String, OfficialSeriesQuery> expected = Map.ofEntries(
                Map.entry("718", new OfficialSeriesQuery(Kind.TREASURY_REAL, 10, D_0903, D_1202)),
                Map.entry("725", new OfficialSeriesQuery(Kind.TREASURY_REAL, 10, null, D_1202)),
                Map.entry("726", new OfficialSeriesQuery(Kind.TREASURY_BREAKEVEN, 10, null, D_1202)),
                Map.entry("735", new OfficialSeriesQuery(Kind.TREASURY_NOMINAL, 2, D_0903, D_1202)),
                Map.entry("736", new OfficialSeriesQuery(Kind.TREASURY_BREAKEVEN, 10, D_0903, D_1202)),
                Map.entry("741", new OfficialSeriesQuery(Kind.TREASURY_REAL, 5, D_0903, D_1202)),
                Map.entry("784", new OfficialSeriesQuery(Kind.TREASURY_BREAKEVEN, 10, null, D_1202)),
                Map.entry("786", new OfficialSeriesQuery(Kind.TREASURY_REAL, 10, null, D_1202)),
                Map.entry("796", new OfficialSeriesQuery(Kind.TREASURY_NOMINAL, 2, D_0903, D_1202)),
                Map.entry("724", new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_NET_SHARE, 0, null, null)),
                Map.entry("780", new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_LONG, 0, null, null)),
                Map.entry("781", new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_SHORT, 0, null, null)),
                Map.entry("787", new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_NET_CHANGE, 0,
                        LocalDate.of(2026, 8, 25), LocalDate.of(2026, 11, 24))),
                Map.entry("793", new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_NET_CHANGE, 0,
                        LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 24))),
                Map.entry("730", new OfficialSeriesQuery(Kind.BLS_UNEMPLOYMENT, 0, null, null)),
                Map.entry("795", new OfficialSeriesQuery(Kind.BLS_UNEMPLOYMENT, 0, null, null)),
                Map.entry("731", new OfficialSeriesQuery(Kind.BLS_PAYROLL_CHANGE, 0, null, null))
        );

        List<QuestionFixture> questions = BatchSearchFixtures.loadQuestions108();
        assertEquals(86, questions.size());

        for (QuestionFixture q : questions) {
            Optional<OfficialSeriesQuery> actual = OfficialSeriesClassifier.classify(q.text());
            OfficialSeriesQuery want = expected.get(q.id());
            if (want != null) {
                assertEquals(Optional.of(want), actual, "Mismatch for question " + q.id());
            } else {
                assertTrue(actual.isEmpty(), "Expected empty classification for question " + q.id() + " but got " + actual);
            }
        }
    }
}
