package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Without any setting a meeting researches through Neon batch search, found by agy (user decision 2026-12-06). */
@SpringBootTest(classes = NeonResearchSearch.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NeonResearchSearchDefaultsTest {
    @MockBean SourceDocumentFetcher fetcher;
    @MockBean MeetingCallLogService callLog;
    @MockBean com.aimeeting.room.config.ModelRegistryStore registry;
    @Autowired NeonResearchSearch search;

    @Test
    void neonThroughAgyIsTheDefault() {
        assertTrue(search.enabled());
        assertEquals("agy", search.finder());
        assertEquals("claude-sonnet-5-5", search.judgeModel());
        assertEquals("claude-sonnet-5-5", search.routerModel());
        assertEquals("gemini-4-neon-xhigh", search.reviewerModel());
    }
}
