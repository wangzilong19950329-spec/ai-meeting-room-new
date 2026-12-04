package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The search path without the slice-1 keyword classifier: no answer is replaced by a guessed official series. */
class BatchResearchServiceSearchTest {

    private final List<BatchQuestion> questions304 = BatchSearchFixtures.questionsForBatch("304");

    @Test
    void batch304KeepsOrderAndTiersWithoutTheClassifier() {
        String reply304 = BatchSearchFixtures.read("reply-304.txt");
        List<BatchFact> facts = BatchResearchService.resolve(questions304, prompt -> reply304, JudgeFixtures.CUTOFF, SearchCheck.none());
        assertEquals(questions304.stream().map(BatchQuestion::id).collect(Collectors.toList()),
                facts.stream().map(BatchFact::questionId).collect(Collectors.toList()));
        Map<String, BatchFact> byId = facts.stream().collect(Collectors.toMap(BatchFact::questionId, Function.identity()));
        for (String id : List.of("725", "730", "744")) {
            assertEquals("L", byId.get(id).tier(), id);
            assertEquals("仅搜索", byId.get(id).method(), id);
        }
        assertEquals("4.1", byId.get("730").value());
        for (String id : List.of("733", "740", "742")) {
            assertEquals("G", byId.get(id).tier(), id);
            assertEquals("查不到", byId.get(id).method(), id);
        }
        assertTrue(facts.stream().noneMatch(f -> "官方接口核对".equals(f.method())));
    }

    @Test
    void theUsGermanSpreadIsNoLongerReplacedByTheUsTwoYearChange() {
        BatchQuestion q634 = PlanFixtures.questions106().stream().filter(q -> "634".equals(q.id())).findFirst().orElseThrow();
        String reply = "【问题 1｜编号 634】\n数值：+20\n单位：基点\n数据对应的时期：2026-06-01至2026-12-01\n来源网址：https://example.org/spread\n"
                + "来源发布日期：2026-12-01\n原文引用：spread widened by 20bp\n";
        BatchFact f = BatchResearchService.resolve(List.of(q634), p -> reply, PlanFixtures.CUTOFF_106, SearchCheck.none()).get(0);
        assertEquals("L", f.tier());
        assertEquals("+20", f.value());
        assertEquals("仅搜索", f.method());
    }

    @Test
    void aFailingSearchCallPropagates() {
        BatchFinder failing = prompt -> {
            throw new BatchFinderException("finder failed");
        };
        assertThrows(BatchFinderException.class,
                () -> BatchResearchService.resolve(questions304, failing, JudgeFixtures.CUTOFF, SearchCheck.none()));
    }
}
