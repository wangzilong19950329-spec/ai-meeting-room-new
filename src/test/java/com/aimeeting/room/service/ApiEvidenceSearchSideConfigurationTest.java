package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelRegistryStore;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static com.aimeeting.room.service.ApiEvidenceSearchConfigurationFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ApiEvidenceSearchSideConfigurationTest {
    private ApiEvidenceSearchConfigurationFixture api;
    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void setUp() throws IOException {
        api = new ApiEvidenceSearchConfigurationFixture();
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        when(registry.getByModelId(anyString())).thenAnswer(invocation -> api.resolve(invocation.getArgument(0)));
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().remove("systemProperties");
        context.getEnvironment().getPropertySources().remove("systemEnvironment");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("c1-test", Map.of(
                "AI_MEETING_API_SEARCH_ENGINE", "gpt",
                "AI_MEETING_API_SEARCH_BASE", "http://127.0.0.1:1",
                "AI_MEETING_API_SEARCH_SIDE_A", "side-a-id",
                "AI_MEETING_API_SEARCH_SIDE_B", "side-b-id",
                "AI_MEETING_API_SEARCH_MODEL", "search-id")));
        context.getBeanFactory().registerSingleton("registry", registry);
        context.register(ApiEvidenceSearch.class, SourceDocumentFetcher.class);
        context.refresh();
    }

    @AfterEach
    void stop() {
        if (context != null) context.close();
        if (api != null) api.close();
    }

    @Test
    void differentGptModelsInTheSameFamilySearchAndAcceptProgramFetchedQuotes() {
        api.put("side-a-id", ASTRA, "a");

        JSONObject packet = assertDoesNotThrow(() -> context.getBean(ApiEvidenceSearch.class)
                .search("meeting-c1", QUESTION, AS_OF, 10_000));

        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        assertEquals(1, packet.getJSONArray("claims").size());
        JSONObject review = packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("B").getJSONObject("review");
        assertNotNull(review, "different configured models still need an explicit review");
        assertEquals("CONFIRM", review.getString("verdict"));
        JSONObject fact = packet.getJSONArray("claims").getJSONObject(0);
        assertAll(
                () -> assertEquals("101.811", fact.getString("value")),
                () -> assertEquals(QUOTE_A, fact.getJSONArray("quotes").getJSONObject(0).getString("text")),
                () -> assertEquals(QUOTE_B, fact.getJSONArray("quotes").getJSONObject(1).getString("text")),
                () -> assertEquals(List.of(api.page(true)), fact.getJSONArray("sourceUrls")),
                () -> assertEquals(List.of(api.page(false)), fact.getJSONArray("reviewLinks")),
                () -> assertEquals(3, api.searches.get(), "two extractions plus the reviewer's requested search"),
                () -> assertTrue(api.pages.containsAll(List.of("/pages/a", "/pages/b"))),
                () -> assertTrue(api.chatModels.containsAll(List.of(ASTRA, SOL))),
                () -> assertTrue(packet.getJSONArray("provisionalClaims").isEmpty()),
                () -> assertEquals(1, MeetingReviewedEvidenceService.acceptPacket(packet, "meeting-c1", QUESTION).results.size()));
    }

    @Test
    void distinctRegistryEntriesForTheSameModelAreRefusedBeforeAnyRequest() {
        api.put("side-a-id", SOL, "a");

        MeetingReviewedEvidenceService.EvidenceRejected refusal = assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class, () -> context.getBean(ApiEvidenceSearch.class)
                        .search("meeting-c1", QUESTION, AS_OF, 10_000));

        assertTrue(refusal.getMessage().contains("SAME_MODEL") || refusal.getMessage().contains("同一模型")
                || refusal.getMessage().contains("相同模型"), refusal.getMessage());
        assertTrue(api.requests.isEmpty(), "duplicate resolved models must be rejected before HTTP or page fetching");
    }
}
