package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchSearchReplyParserTest {

    @Test
    void parsesAllFourRealRepliesMatchingBatchQuestionIds() {
        assertBatchMatches("304", "reply-304.txt", 24);
        assertBatchMatches("305", "reply-305.txt", 24);
        assertBatchMatches("306", "reply-306.txt", 30);
        assertBatchMatches("host", "reply-host.txt", 8);
    }

    @Test
    void parsesNotFoundAndKeyValuesInReply304And306() {
        Map<String, BatchAnswer> r304 = BatchSearchReplyParser.parse(BatchSearchFixtures.read("reply-304.txt"));
        for (String id : Set.of("733", "740", "742")) {
            assertTrue(r304.get(id).notFound(), "Expected notFound=true for " + id);
        }
        assertFalse(r304.get("744").notFound());
        assertFalse(r304.get("745").notFound());
        assertTrue(r304.get("744").value().startsWith("1.09"));
        assertTrue(r304.get("745").value().contains("196,000"));

        Map<String, BatchAnswer> r306 = BatchSearchReplyParser.parse(BatchSearchFixtures.read("reply-306.txt"));
        for (String id : Set.of("773", "777", "799", "800", "801", "802")) {
            assertTrue(r306.get(id).notFound(), "Expected notFound=true for " + id);
        }
        assertTrue(r306.get("787").value().contains("-43,336"));
    }

    private static void assertBatchMatches(String batch, String replyFile, int expectedSize) {
        Set<String> expectedIds = BatchSearchFixtures.questionsForBatch(batch).stream()
                .map(BatchQuestion::id)
                .collect(Collectors.toSet());
        assertEquals(expectedSize, expectedIds.size());

        Map<String, BatchAnswer> parsed = BatchSearchReplyParser.parse(BatchSearchFixtures.read(replyFile));
        assertEquals(expectedIds, parsed.keySet());
    }
}
