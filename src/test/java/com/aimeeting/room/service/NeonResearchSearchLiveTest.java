package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.service.batchsearch.BatchFact;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real batches through Neon (uses Gemini quota): NEON_SEARCH_LIVE=1 for agy, NEON_SEARCH_LIVE=proxy for the proxy. */
class NeonResearchSearchLiveTest {

    private static final List<String> QUESTIONS = List.of(
            "阿里巴巴（港股 09988）2026-12-04 的收盘价是多少港元？",
            "恒生科技指数 2026-12-04 的收盘点位是多少？");

    @Test
    @EnabledIfEnvironmentVariable(named = "NEON_SEARCH_LIVE", matches = "1")
    void twoQuestionsThroughTheRealAgy() {
        NeonResearchSearch search = new NeonResearchSearch("neon", "agy",
                System.getProperty("user.home") + "/.local/bin/agy", "gemini-4-neon-xhigh", 20, "", 0,
                mock(SourceDocumentFetcher.class), mock(MeetingCallLogService.class));
        run(search);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "NEON_SEARCH_LIVE", matches = "proxy")
    void twoQuestionsThroughTheRealProxy() throws Exception {
        // The registry file is only read here; the store's own loader is not used on the real file.
        JSONArray entries = JSON.parseArray(Files.readString(
                Path.of(System.getProperty("user.home"), ".aimeeting-room", "model-registry.json"), StandardCharsets.UTF_8));
        ModelEntry neon = null;
        for (int i = 0; i < entries.size() && neon == null; i++) {
            JSONObject e = entries.getJSONObject(i);
            if ("gemini-4-neon-xhigh".equals(e.getString("modelId"))) neon = e.toJavaObject(ModelEntry.class);
        }
        assertNotNull(neon, "no gemini-4-neon-xhigh entry in the registry");
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        when(registry.getByModelId("gemini-4-neon-xhigh")).thenReturn(neon);
        NeonResearchSearch search = new NeonResearchSearch(new NeonResearchSearch.Settings("neon", "proxy", "",
                "gemini-4-neon-xhigh", Duration.ofMinutes(20), "", Duration.ZERO)
                .withProxy("gemini-4-neon-xhigh", 4, Duration.ofMinutes(10)),
                mock(SourceDocumentFetcher.class), mock(MeetingCallLogService.class), registry);
        run(search);
    }

    private static void run(NeonResearchSearch search) {
        assertNull(search.configurationProblem());
        long start = System.currentTimeMillis();
        List<BatchFact> facts = search.resolve(QUESTIONS, "2026-12-05", null);
        System.out.println("NEON_LIVE " + search.finder() + " elapsed " + (System.currentTimeMillis() - start) + " ms");
        facts.forEach(f -> System.out.println("NEON_LIVE " + f));
        assertEquals(2, facts.size());
    }
}
