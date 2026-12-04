package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.PageCheckFixtures.PageCase;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchResearchServicePagesTest {

    private static final String CUTOFF = "2026-12-02 18:00";
    private static final List<String> UPGRADED_IDS = List.of(
            "752", "753", "754", "755", "759", "760", "761", "762", "765", "766");
    private static final List<String> STAY_L_IDS = List.of("749", "768");

    private final OfficialSeriesSource source = BatchSearchFixtures.stubOfficialSource();
    private final List<BatchQuestion> questions305 = BatchSearchFixtures.questionsForBatch("305");
    private final String reply305 = BatchSearchFixtures.read("reply-305.txt");

    @Test
    void upgradesPassingOfficialPagesInQuestionOrder() {
        PageSource stubPages = batch305PageSource();
        List<BatchFact> facts = BatchResearchService.resolve(
                questions305, prompt -> reply305, source, CUTOFF, stubPages);

        assertEquals(
                questions305.stream().map(BatchQuestion::id).collect(Collectors.toList()),
                facts.stream().map(BatchFact::questionId).collect(Collectors.toList()));

        Map<String, BatchFact> byId = facts.stream()
                .collect(Collectors.toMap(BatchFact::questionId, Function.identity()));

        for (String id : UPGRADED_IDS) {
            BatchFact fact = byId.get(id);
            assertEquals("F", fact.tier(), "Expected tier F for " + id);
            assertEquals("官方原页面核对", fact.method(), "Expected 官方原页面核对 for " + id);
            assertFalse(fact.note().isBlank(), "Expected non-blank note for " + id);
        }

        for (String id : STAY_L_IDS) {
            BatchFact fact = byId.get(id);
            assertEquals("L", fact.tier(), "Expected tier L for " + id);
            assertEquals("仅搜索", fact.method(), "Expected 仅搜索 for " + id);
        }
    }

    @Test
    void leavesAnswersAsLWhenPageSourceThrows() {
        PageSource throwingPages = url -> {
            throw new RuntimeException("page fetch failed");
        };

        List<BatchFact> facts = BatchResearchService.resolve(
                questions305, prompt -> reply305, source, CUTOFF, throwingPages);

        Map<String, BatchFact> byId = facts.stream()
                .collect(Collectors.toMap(BatchFact::questionId, Function.identity()));

        for (String id : UPGRADED_IDS) {
            BatchFact fact = byId.get(id);
            assertEquals("L", fact.tier(), "Expected tier L for " + id);
            assertEquals("仅搜索", fact.method(), "Expected 仅搜索 for " + id);
        }
        for (String id : STAY_L_IDS) {
            BatchFact fact = byId.get(id);
            assertEquals("L", fact.tier(), "Expected tier L for " + id);
            assertEquals("仅搜索", fact.method(), "Expected 仅搜索 for " + id);
        }
        assertTrue(facts.stream().noneMatch(f -> "官方原页面核对".equals(f.method())));
    }

    @Test
    void fourArgResolveDoesNotPerformOfficialPageCheck() {
        List<BatchFact> facts = BatchResearchService.resolve(
                questions305, prompt -> reply305, source, CUTOFF);

        assertTrue(facts.stream().noneMatch(f -> "官方原页面核对".equals(f.method())));
    }

    private PageSource batch305PageSource() {
        Set<String> batchIds = questions305.stream()
                .map(BatchQuestion::id)
                .collect(Collectors.toSet());
        Map<String, String> pagesByUrl = new HashMap<>();
        for (PageCase c : PageCheckFixtures.loadCases()) {
            if (!batchIds.contains(c.id())) {
                continue;
            }
            OfficialSources.firstOfficialUrl(c.source())
                    .ifPresent(url -> pagesByUrl.putIfAbsent(url, c.pageText()));
        }
        return pagesByUrl::get;
    }
}
