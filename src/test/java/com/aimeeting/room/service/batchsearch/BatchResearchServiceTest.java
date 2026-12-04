package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchResearchServiceTest {

    private final OfficialSeriesSource source = BatchSearchFixtures.stubOfficialSource();
    private final List<BatchQuestion> questions304 = BatchSearchFixtures.questionsForBatch("304");

    @Test
    void resolvesBatch304FactsInQuestionOrder() {
        String reply304 = BatchSearchFixtures.read("reply-304.txt");
        List<BatchFact> facts = BatchResearchService.resolve(
                questions304, prompt -> reply304, source, "2026-12-02 18:00");

        assertEquals(questions304.stream().map(BatchQuestion::id).collect(Collectors.toList()),
                facts.stream().map(BatchFact::questionId).collect(Collectors.toList()));

        Map<String, BatchFact> byId = facts.stream()
                .collect(Collectors.toMap(BatchFact::questionId, Function.identity()));

        for (String id : List.of("725", "726", "735", "736", "741", "730", "731")) {
            assertEquals("F", byId.get(id).tier(), "Expected tier F for " + id);
            assertEquals("官方接口核对", byId.get(id).method(), "Expected 官方接口核对 for " + id);
        }

        assertEquals("L", byId.get("744").tier());
        assertEquals("仅搜索", byId.get("744").method());

        for (String id : List.of("733", "740", "742")) {
            assertEquals("G", byId.get(id).tier(), "Expected tier G for " + id);
            assertEquals("查不到", byId.get(id).method(), "Expected 查不到 for " + id);
        }
    }

    @Test
    void overridesValueWithOfficialValueAndNotesBothOnMismatch() {
        String modifiedReply = BatchSearchFixtures.read("reply-304.txt")
                .replace("【问题 6｜编号 730】\n数值：4.1", "【问题 6｜编号 730】\n数值：4.3");

        List<BatchFact> facts = BatchResearchService.resolve(
                questions304, prompt -> modifiedReply, source, "2026-12-02 18:00");
        BatchFact f730 = facts.stream()
                .filter(f -> "730".equals(f.questionId()))
                .findFirst()
                .orElseThrow();

        assertEquals("F", f730.tier());
        assertEquals("官方接口核对", f730.method());
        assertEquals("4.1", f730.value());
        assertEquals(4.1, f730.officialValue(), 0.001);
        assertTrue(f730.note().contains("4.3"), "Expected note to contain 4.3: " + f730.note());
        assertTrue(f730.note().contains("4.1"), "Expected note to contain 4.1: " + f730.note());
    }

    @Test
    void propagatesBatchFinderException() {
        BatchFinder failing = prompt -> {
            throw new BatchFinderException("finder failed");
        };
        assertThrows(BatchFinderException.class,
                () -> BatchResearchService.resolve(questions304, failing, source, "2026-12-02 18:00"));
    }
}
