package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.PageCheckFixtures.PageCase;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A page read that fails once (a timeout in the meeting 108 replay) must not cost every question citing that page. */
class BatchResearchServicePageRetryTest {

    private final List<BatchQuestion> questions305 = BatchSearchFixtures.questionsForBatch("305");
    private final String reply305 = BatchSearchFixtures.read("reply-305.txt");

    @Test
    void aFirstFailedReadOfAPageIsRetriedAndNotRemembered() {
        Set<String> batchIds = questions305.stream().map(BatchQuestion::id).collect(Collectors.toSet());
        Map<String, String> pagesByUrl = new HashMap<>();
        for (PageCase c : PageCheckFixtures.loadCases()) {
            if (batchIds.contains(c.id())) {
                OfficialSources.firstOfficialUrl(c.source()).ifPresent(url -> pagesByUrl.putIfAbsent(url, c.pageText()));
            }
        }
        Set<String> failedOnce = new HashSet<>();
        PageSource flaky = url -> failedOnce.add(url) ? null : pagesByUrl.get(url);

        List<BatchFact> facts = BatchResearchService.resolve(
                questions305, prompt -> reply305, BatchSearchFixtures.stubOfficialSource(), "2026-12-02 18:00", flaky);

        Map<String, BatchFact> byId = facts.stream().collect(Collectors.toMap(BatchFact::questionId, Function.identity()));
        for (String id : List.of("752", "753", "754", "755", "759", "760", "761", "762", "765", "766")) {
            assertEquals("官方原页面核对", byId.get(id).method(), "page check lost for " + id);
        }
    }
}
