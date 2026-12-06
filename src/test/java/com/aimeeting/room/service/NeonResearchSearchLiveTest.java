package com.aimeeting.room.service;

import com.aimeeting.room.service.batchsearch.BatchFact;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/** One real batch through the local agy CLI (uses Gemini quota): run with NEON_SEARCH_LIVE=1. */
@EnabledIfEnvironmentVariable(named = "NEON_SEARCH_LIVE", matches = "1")
class NeonResearchSearchLiveTest {

    @Test
    void twoQuestionsThroughTheRealAgy() {
        NeonResearchSearch search = new NeonResearchSearch("neon", "agy",
                System.getProperty("user.home") + "/.local/bin/agy", "gemini-4-neon-xhigh", 20, "", 0,
                mock(SourceDocumentFetcher.class), mock(MeetingCallLogService.class));
        assertNull(search.configurationProblem());

        long start = System.currentTimeMillis();
        List<BatchFact> facts = search.resolve(List.of(
                "阿里巴巴（港股 09988）2026-12-04 的收盘价是多少港元？",
                "恒生科技指数 2026-12-04 的收盘点位是多少？"), "2026-12-05", null);

        System.out.println("NEON_LIVE elapsed " + (System.currentTimeMillis() - start) + " ms");
        facts.forEach(f -> System.out.println("NEON_LIVE " + f));
        assertEquals(2, facts.size());
    }
}
