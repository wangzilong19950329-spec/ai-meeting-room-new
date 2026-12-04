package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.BatchSearchFixtures.QuestionFixture;
import com.aimeeting.room.service.batchsearch.Verification.Status;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OfficialSeriesVerifierTest {

    private final OfficialSeriesSource source = BatchSearchFixtures.stubOfficialSource();

    @Test
    void matchesAll17OfficialSeriesAnswersFromRealReplies() {
        Map<String, String> questions = BatchSearchFixtures.loadQuestions108().stream()
                .collect(Collectors.toMap(QuestionFixture::id, QuestionFixture::text));
        Map<String, BatchAnswer> answers = loadAllRealAnswers();

        List<String> expectedMatchIds = List.of(
                "718", "725", "726", "735", "736", "741", "784", "786", "796",
                "724", "780", "781", "787", "793", "730", "795", "731"
        );
        for (String id : expectedMatchIds) {
            OfficialSeriesQuery query = OfficialSeriesClassifier.classify(questions.get(id)).orElseThrow();
            Verification v = OfficialSeriesVerifier.verify(query, answers.get(id), source);
            assertEquals(Status.MATCH, v.status(), "Expected MATCH for question " + id + ": " + v.note());
        }

        assertEquals(49.0, verifyId(questions, answers, "718").officialValue(), 0.001);
        assertEquals(2.91, verifyId(questions, answers, "725").officialValue(), 0.001);
        assertEquals(2.16, verifyId(questions, answers, "726").officialValue(), 0.001);
        assertEquals(52.0, verifyId(questions, answers, "735").officialValue(), 0.001);
        assertEquals(-19.0, verifyId(questions, answers, "736").officialValue(), 0.001);
        assertEquals(57.0, verifyId(questions, answers, "741").officialValue(), 0.001);
        assertEquals(2.16, verifyId(questions, answers, "784").officialValue(), 0.001);
        assertEquals(2.91, verifyId(questions, answers, "786").officialValue(), 0.001);
        assertEquals(52.0, verifyId(questions, answers, "796").officialValue(), 0.001);
        assertEquals(27.147, verifyId(questions, answers, "724").officialValue(), 0.001);
        assertEquals(-43336.0, verifyId(questions, answers, "787").officialValue(), 0.001);
        assertEquals(-1531.0, verifyId(questions, answers, "793").officialValue(), 0.001);
        assertEquals(4.1, verifyId(questions, answers, "730").officialValue(), 0.001);
        assertEquals(4.1, verifyId(questions, answers, "795").officialValue(), 0.001);
        assertEquals(165.0, verifyId(questions, answers, "731").officialValue(), 0.001);
    }

    @Test
    void detectsMismatchAndUnavailable() {
        Map<String, String> questions = BatchSearchFixtures.loadQuestions108().stream()
                .collect(Collectors.toMap(QuestionFixture::id, QuestionFixture::text));
        Map<String, BatchAnswer> answers = loadAllRealAnswers();

        BatchAnswer a718 = answers.get("718");
        Verification m718 = OfficialSeriesVerifier.verify(
                OfficialSeriesClassifier.classify(questions.get("718")).orElseThrow(),
                withValue(a718, "+45"),
                source
        );
        assertEquals(Status.MISMATCH, m718.status());
        assertEquals(49.0, m718.officialValue(), 0.001);

        BatchAnswer a730 = answers.get("730");
        Verification m730 = OfficialSeriesVerifier.verify(
                OfficialSeriesClassifier.classify(questions.get("730")).orElseThrow(),
                withValue(a730, "4.3"),
                source
        );
        assertEquals(Status.MISMATCH, m730.status());
        assertEquals(4.1, m730.officialValue(), 0.001);

        BatchAnswer a780 = answers.get("780");
        Verification missingCftc = OfficialSeriesVerifier.verify(
                OfficialSeriesClassifier.classify(questions.get("780")).orElseThrow(),
                withPeriod(a780, "统计日2026-12-01"),
                source
        );
        assertEquals(Status.UNAVAILABLE, missingCftc.status());

        Verification missingBls = OfficialSeriesVerifier.verify(
                OfficialSeriesClassifier.classify(questions.get("730")).orElseThrow(),
                withPeriod(a730, "2026年12月"),
                source
        );
        assertEquals(Status.UNAVAILABLE, missingBls.status());
    }

    private Verification verifyId(Map<String, String> questions, Map<String, BatchAnswer> answers, String id) {
        OfficialSeriesQuery query = OfficialSeriesClassifier.classify(questions.get(id)).orElseThrow();
        return OfficialSeriesVerifier.verify(query, answers.get(id), source);
    }

    private static Map<String, BatchAnswer> loadAllRealAnswers() {
        Map<String, BatchAnswer> all = new HashMap<>();
        for (String file : List.of("reply-host.txt", "reply-304.txt", "reply-305.txt", "reply-306.txt")) {
            all.putAll(BatchSearchReplyParser.parse(BatchSearchFixtures.read(file)));
        }
        return all;
    }

    private static BatchAnswer withValue(BatchAnswer a, String value) {
        return new BatchAnswer(a.id(), value, a.unit(), a.period(), a.source(),
                a.publishedDate(), a.quote(), a.notFound(), a.raw());
    }

    private static BatchAnswer withPeriod(BatchAnswer a, String period) {
        return new BatchAnswer(a.id(), a.value(), a.unit(), period, a.source(),
                a.publishedDate(), a.quote(), a.notFound(), a.raw());
    }
}
