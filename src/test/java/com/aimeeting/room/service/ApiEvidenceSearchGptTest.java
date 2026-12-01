package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dao.AiMeetingCallLogMapper;
import com.aimeeting.room.dto.MeetingUsageVO;
import com.aimeeting.room.entity.AiMeetingCallLog;
import com.aimeeting.room.service.ai.GenericAiClient;
import com.aimeeting.room.service.ai.WebSearchService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Configuration and public search boundaries; every HTTP endpoint and CLI executable belongs to the test. */
class ApiEvidenceSearchGptTest {
    private static final String QUESTION = "【当日】【市场】截至2026-10-23收盘，美元指数（DXY）收盘水平是多少？";
    private static final String ASOF = "2026-10-25";
    private static final String REQUEST_ID = "meeting-g1";
    private static final String SONNET = "claude-sonnet-5-5";
    private static final String SOL = "gpt-6.1-sol";
    private static final String QUERY_A = "美元指数 10月23日 收盘 原始公告";
    private static final String QUERY_B = "DXY October 23 closing level";
    private static final String QUOTE_A = "2026-10-23 DXY closed at 101.811 points.";
    private static final String QUOTE_B = "DXY closing level on 2026-10-23 was 101.811 points.";
    private static final long MEETING_ID = 71001L;

    @TempDir Path dir;
    private final LocalApis api = new LocalApis();
    private final ModelRegistryStore registry = mock(ModelRegistryStore.class);
    private final SourceDocumentFetcher fetcher = mock(SourceDocumentFetcher.class);
    private final List<String> fetched = new CopyOnWriteArrayList<>();
    private final Map<String, String> documents = new LinkedHashMap<>();
    private final List<AiMeetingCallLog> rows = new CopyOnWriteArrayList<>();
    private final List<AnnotationConfigApplicationContext> contexts = new ArrayList<>();

    ApiEvidenceSearchGptTest() {
        addEntry("c7d505d2", SONNET, api.base() + "/sides/v1/chat/completions", "openai", "");
        addEntry("sol-id", SOL, api.base() + "/gpt/v1/chat/completions", "openai", "local-sol-key");
        documents.put(api.pageA(), QUOTE_A);
        documents.put(api.pageB(), QUOTE_B);
        when(fetcher.fetchText(anyString())).thenAnswer(invocation -> {
            String url = invocation.getArgument(0);
            fetched.add(url);
            return documents.get(url);
        });
    }

    @AfterEach
    void stop() throws IOException {
        for (AnnotationConfigApplicationContext context : contexts) context.close();
        api.stop();
        Path pid = dir.resolve("pid.txt");
        if (Files.exists(pid)) {
            ProcessHandle.of(Long.parseLong(Files.readString(pid).trim())).ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    @Test
    void gptSearchUsesResponsesAndProgramPagesWithoutCallingDeepSeek() {
        addDeepSeekKey();
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        JSONObject packet = assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000));

        assertAll(
                () -> assertEquals(0, api.deepRequests.size(), "gpt mode must never contact the DeepSeek base URL"),
                () -> assertEquals(3, api.webRequests.size(), "both sides and the reviewer request a Responses search"),
                () -> assertEquals(3, fetched.size(), "extraction and review pages come from SourceDocumentFetcher"),
                () -> assertFact(packet));
        for (JSONObject request : api.webRequests) {
            JSONObject body = request.getJSONObject("body");
            assertEquals("/gpt/v1/responses", request.getString("path"));
            assertEquals(SOL, body.getString("model"), "the default search model is gpt-6.1-sol");
            assertEquals("Bearer local-sol-key", request.getString("authorization"));
            assertTrue(body.getJSONArray("tools").stream().anyMatch(tool ->
                    "web_search".equals(((JSONObject) tool).getString("type"))), body.toJSONString());
            String prompt = String.valueOf(body.get("input")) + " " + body.getString("instructions");
            assertTrue(prompt.contains(ASOF), prompt);
            assertTrue(prompt.contains("8"), "the prompt must cap results at SEARCH_RESULTS: " + prompt);
            assertTrue(prompt.contains("JSON") && prompt.contains("url") && prompt.contains("title"), prompt);
            assertTrue(prompt.contains("date") || prompt.contains("日期"), prompt);
            assertTrue(prompt.contains("之前") || prompt.contains("及以前") || prompt.contains("不晚于")
                    || prompt.contains("on or before"), "the prompt must exclude future publications: " + prompt);
        }
        String prompts = api.webRequests.toString();
        assertTrue(prompts.contains(QUERY_A) && prompts.contains(QUERY_B), prompts);
        assertTrue(fetched.containsAll(List.of(api.pageA(), api.pageB())));
    }

    @Test
    void theSearchModelCanBeSelectedByRegistryId() {
        addDeepSeekKey();
        addEntry("search-id", "gpt-5.6-luna", api.base() + "/search/v1/chat/completions", "openai", "search-key");
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt",
                "AI_MEETING_API_SEARCH_MODEL", "search-id"), fetcher).getBean(ApiEvidenceSearch.class);

        assertFact(assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000)));

        assertEquals(3, api.webRequests.size());
        for (JSONObject request : api.webRequests) {
            assertEquals("/search/v1/responses", request.getString("path"));
            assertEquals("gpt-5.6-luna", request.getJSONObject("body").getString("model"));
            assertEquals("Bearer search-key", request.getString("authorization"));
        }
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void futureResultsAreNeverFetchedAndUnreadablePagesAreSkipped() {
        addDeepSeekKey();
        api.includeRejectedPages = true;
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        JSONObject packet = assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000));

        assertFact(packet);
        assertTrue(fetched.contains(api.base() + "/pages/unreadable"), "an unreadable page is attempted");
        assertFalse(fetched.contains(api.base() + "/pages/future"), "a YYYY-MM-DD after as-of must be excluded");
        assertTrue(fetched.containsAll(List.of(api.pageA(), api.pageB())), "valid pages survive a failed fetch");
        assertEquals(3, packet.getJSONObject("audit").getIntValue("fetchCalls"));
        for (String prompt : api.extractPrompts) {
            assertFalse(prompt.contains("/pages/unreadable") || prompt.contains("/pages/future"), prompt);
        }
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void inventedQuotesAreRejectedEvenWhenBothModelsAgree() {
        addDeepSeekKey();
        api.inventQuotes = true;
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        JSONObject packet = assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000));

        assertEquals(2, fetched.size(), "the quote check must use program-fetched text");
        assertEquals("UNVERIFIED", packet.getString("status"), packet.toJSONString());
        assertTrue(packet.getJSONArray("claims").isEmpty());
        assertTrue(packet.getJSONArray("provisionalClaims").isEmpty());
        for (String side : List.of("A", "B")) {
            JSONObject checked = packet.getJSONObject("audit").getJSONObject("sides").getJSONObject(side);
            assertEquals("FAILED", checked.getString("status"));
            assertTrue(checked.getJSONArray("problems").toString().contains("quote not found verbatim"), checked.toJSONString());
        }
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void failingGptSearchHasTheSameRejectionAsFailingDeepSeekSearch() {
        addDeepSeekKey();
        api.searchStatus = 400;
        ApiEvidenceSearch legacy = context(Map.of(), fetcher).getBean(ApiEvidenceSearch.class);
        String legacyReason = assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> legacy.search(REQUEST_ID, QUESTION, ASOF, 10_000)).getMessage();
        assertEquals("API_HTTP_400", legacyReason);
        api.deepRequests.clear();
        rows.clear();
        ApiEvidenceSearch gpt = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(MEETING_ID, 1, null, "evidence_search")) {
            assertEquals(legacyReason, assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                    () -> gpt.search(REQUEST_ID, QUESTION, ASOF, 10_000)).getMessage());
        }

        assertAll(
                () -> assertEquals(0, api.deepRequests.size(), "a failed GPT search cannot fall back to DeepSeek"),
                () -> assertEquals(4, api.webRequests.size(), "each failed query is retried once, like DeepSeek"),
                () -> assertTrue(fetched.isEmpty()));
        assertEquals(4, rows.stream().filter(row -> "gpt-web-search".equals(row.getModel())).count(),
                "every failed attempt must be recorded");
        assertTrue(rows.stream().filter(row -> "gpt-web-search".equals(row.getModel()))
                .allMatch(row -> "http_400".equals(row.getStatus())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not JSON", "{\"results\":[]}", "{\"results\":[{\"title\":\"没有链接\"}]}"})
    void unusableGptSearchRepliesAreFailuresRatherThanEmptyPackets(String reply) {
        addDeepSeekKey();
        api.webReply = reply;
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000), "no usable search is a failure, not found-nothing");

        assertFalse("API_SEARCH_MODEL_MISSING".equals(rejected.getMessage()), rejected.getMessage());
        assertTrue(rejected.getMessage().startsWith("API_"), rejected.getMessage());
        assertFalse(api.webRequests.isEmpty());
        assertTrue(fetched.isEmpty());
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void gptWorksWithoutADeepSeekKeyButDeepSeekStillRequiresOne() {
        ApiEvidenceSearch gpt = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);
        ApiEvidenceSearch legacy = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "deepseek"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        assertAll(
                () -> assertFact(assertDoesNotThrow(() -> gpt.search(REQUEST_ID, QUESTION, ASOF, 10_000),
                        "gpt mode needs no DeepSeek registry entry or key")),
                () -> assertEquals("API_SEARCH_MODEL_MISSING", assertThrows(
                        MeetingReviewedEvidenceService.EvidenceRejected.class,
                        () -> legacy.search(REQUEST_ID, QUESTION, ASOF, 10_000)).getMessage()));
        assertEquals(0, api.deepRequests.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"sol-id", SOL})
    void identicalModelsSelectedByIdAndNameAreRefusedBeforeAnyRequest(String sideA) {
        addDeepSeekKey();
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt",
                "AI_MEETING_API_SEARCH_SIDE_A", sideA, "AI_MEETING_API_SEARCH_SIDE_B", SOL), fetcher)
                .getBean(ApiEvidenceSearch.class);

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000));

        assertTrue(rejected.getMessage().contains("SAME_MODEL"), "identify the duplicate model: " + rejected.getMessage());
        assertTrue(api.chatRequests.isEmpty() && api.webRequests.isEmpty() && api.deepRequests.isEmpty());
        assertTrue(fetched.isEmpty());
    }

    @Test
    void providerApiWithGptReturnsReviewedEvidenceWithoutDeepSeekConfiguration() {
        MeetingReviewedEvidenceService service = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(MeetingReviewedEvidenceService.class);

        MeetingReviewedEvidenceService.ReviewedEvidence result = assertDoesNotThrow(
                () -> service.search(REQUEST_ID, QUESTION, ASOF, 10_000));

        assertFact(result.packet);
        assertEquals(1, result.results.size());
        assertEquals("api-two-model-reviewed", result.results.get(0).provider);
        assertEquals(api.pageA(), result.results.get(0).url);
        assertEquals(0, api.webhookRequests.get(), "provider api must bypass the webhook and its token");
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void claudeCliSideUsesTheLocalExecutableAndItsAnswer() throws Exception {
        addDeepSeekKey();
        useClaudeCli("success");
        AnnotationConfigApplicationContext context = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher);
        ApiEvidenceSearch search = context.getBean(ApiEvidenceSearch.class);

        JSONObject packet;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(MEETING_ID, 1, null, "evidence_search")) {
            packet = assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000));
        }

        assertFact(packet);
        assertEquals(SONNET, packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("A").getString("model"));
        assertEquals(2, cliCalls(), "the executable must plan and extract");
        String prompts = Files.readString(dir.resolve("prompts.txt"));
        assertTrue(prompts.contains(QUESTION) && prompts.contains(ASOF) && prompts.contains(QUOTE_A), prompts);
        List<String> args = Files.readAllLines(dir.resolve("args.txt"));
        assertTrue(args.contains("--model") && args.contains(SONNET) && args.contains("--no-session-persistence"), args.toString());
        assertTrue(api.chatRequests.stream().noneMatch(request -> SONNET.equals(request.getString("model"))));
        assertEquals(2, rows.stream().filter(row -> SONNET.equals(row.getModel())).count());
        assertEquals(0, context.getBean(MeetingCallLogService.class).usage(MEETING_ID).getTotal().getMeteredCalls());
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void twoConsecutiveClaudeCliFailuresEndTheQuestionAsUnknown() throws Exception {
        addDeepSeekKey();
        useClaudeCli("fail");
        AnnotationConfigApplicationContext context = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher);
        ApiEvidenceSearch search = context.getBean(ApiEvidenceSearch.class);

        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(MEETING_ID, 1, null, "evidence_search")) {
            assertEquals("API_OUTCOME_UNKNOWN", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                    () -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000)).getMessage());
        }

        assertEquals(2, cliCalls(), "two CLI failures, not an HTTP request to the executable path");
        assertEquals(2, rows.stream().filter(row -> SONNET.equals(row.getModel())).count());
        assertTrue(rows.stream().filter(row -> SONNET.equals(row.getModel()))
                .allMatch(row -> !"ok".equals(row.getStatus()) && !"success".equals(row.getStatus())));
        assertEquals(0, context.getBean(MeetingCallLogService.class).usage(MEETING_ID).getTotal().getMeteredCalls());
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void theQuestionDeadlineAlsoBoundsAClaudeCliCall() throws Exception {
        addDeepSeekKey();
        useClaudeCli("slow");
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertEquals("API_OUTCOME_UNKNOWN", assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> search.search(REQUEST_ID, QUESTION, ASOF, 500)).getMessage()));

        assertEquals(1, cliCalls(), "the deadline must expire during the executable call");
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void everyGptModeRequestIsRecordedWithoutPaidMetering() {
        addDeepSeekKey();
        AnnotationConfigApplicationContext context = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher);
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(MEETING_ID, 2, 11L, "evidence_search")) {
            assertFact(assertDoesNotThrow(() -> context.getBean(ApiEvidenceSearch.class)
                    .search(REQUEST_ID, QUESTION, ASOF, 10_000)));
        }

        assertAll(
                () -> assertEquals(3, rows.stream().filter(row -> "gpt-web-search".equals(row.getModel())).count()),
                () -> assertEquals(3, rows.stream().filter(row -> "program-fetch".equals(row.getModel())).count()),
                () -> assertEquals(2, rows.stream().filter(row -> SONNET.equals(row.getModel())).count()),
                () -> assertEquals(4, rows.stream().filter(row -> SOL.equals(row.getModel())).count()));
        assertEquals(12, rows.size(), "include review planning, search, fetch and review without duplicate records");
        for (AiMeetingCallLog row : rows) {
            assertEquals(MEETING_ID, row.getMeetingId());
            assertEquals(2, row.getRoundNumber());
            assertEquals(11L, row.getMemberId());
            assertEquals("evidence_search", row.getStage());
            assertNotNull(row.getDurationMs());
            assertTrue(row.getDurationMs() >= 0);
            assertTrue("ok".equals(row.getStatus()) || "success".equals(row.getStatus()), row.toString());
            assertFalse(MeetingCallLogService.CHANNEL_API_SEARCH.equals(row.getChannel()),
                    "the existing api_search channel bills DeepSeek tool calls");
        }
        MeetingUsageVO.UsageLine total = context.getBean(MeetingCallLogService.class).usage(MEETING_ID).getTotal();
        assertEquals(0, total.getMeteredCalls(), "free requests must not enter paid token metering");
        assertEquals(12, total.getUnmeteredCalls());
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void longProgramPagesKeepTheHeadAndTailWithinTheExistingPageLimit() {
        addDeepSeekKey();
        documents.put(api.pageA(), longPage(QUOTE_A));
        documents.put(api.pageB(), longPage(QUOTE_B));
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), fetcher)
                .getBean(ApiEvidenceSearch.class);

        assertFact(assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000)));

        assertEquals(2, api.extractPrompts.size());
        for (String prompt : api.extractPrompts) {
            assertTrue(prompt.contains("PAGE_HEAD") && prompt.contains("PAGE_TAIL"), "retain both ends of a long page");
            assertFalse(prompt.contains("MIDDLE_MUST_BE_OMITTED"));
            assertTrue(prompt.length() < 32_000, "PAGE_CHARS is 30,000 plus prompt and omission marker");
        }
        assertEquals(0, api.deepRequests.size());
    }

    @Test
    void aPdfCanSupplyTheProgramCheckedQuote() throws Exception {
        addDeepSeekKey();
        api.pdfPages = true;
        api.pdfA = pdf(QUOTE_A);
        api.pdfB = pdf(QUOTE_B);
        ApiEvidenceSearch search = context(Map.of("AI_MEETING_API_SEARCH_ENGINE", "gpt"), new SourceDocumentFetcher())
                .getBean(ApiEvidenceSearch.class);

        JSONObject packet = assertDoesNotThrow(() -> search.search(REQUEST_ID, QUESTION, ASOF, 10_000));

        assertFact(packet);
        assertEquals(3, api.pageRequests.size(), "extraction and review must read the local PDF bytes");
        assertTrue(api.pageRequests.stream().allMatch(path -> path.endsWith(".pdf")));
        assertEquals(0, api.deepRequests.size());
    }

    private AnnotationConfigApplicationContext context(Map<String, Object> overrides, SourceDocumentFetcher sourceFetcher) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        contexts.add(context);
        context.getEnvironment().getPropertySources().remove("systemProperties");
        context.getEnvironment().getPropertySources().remove("systemEnvironment");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("AI_MEETING_API_SEARCH_BASE", api.deepBase());
        properties.put("AI_MEETING_API_SEARCH_KEY_MODEL", "deepseek-v4-pro");
        properties.put("AI_MEETING_API_SEARCH_SIDE_A", "c7d505d2");
        properties.put("AI_MEETING_API_SEARCH_SIDE_A_NAME", "");
        properties.put("AI_MEETING_API_SEARCH_SIDE_B", SOL);
        properties.put("AI_MEETING_API_SEARCH_SIDE_B_NAME", "");
        properties.put("AI_MEETING_REVIEWED_SEARCH_ENABLED", "true");
        properties.put("AI_MEETING_REVIEWED_SEARCH_PROVIDER", "api");
        properties.put("AI_MEETING_REVIEWED_SEARCH_URL", api.base() + "/webhook");
        properties.put("AI_MEETING_REVIEWED_SEARCH_TOKEN", "");
        properties.putAll(overrides);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("g1-test", properties));
        AiMeetingCallLogMapper mapper = mock(AiMeetingCallLogMapper.class);
        when(mapper.insert(any(AiMeetingCallLog.class))).thenAnswer(invocation -> {
            rows.add(invocation.getArgument(0));
            return 1;
        });
        when(mapper.selectByMeetingId(MEETING_ID)).thenAnswer(invocation -> new ArrayList<>(rows));
        context.getBeanFactory().registerSingleton("registry", registry);
        context.getBeanFactory().registerSingleton("sourceDocumentFetcher", sourceFetcher);
        context.getBeanFactory().registerSingleton("callLogMapper", mapper);
        context.getBeanFactory().registerSingleton("webSearch", mock(WebSearchService.class));
        // Register only the exercised components: no application scan, database or server startup.
        context.register(ApiEvidenceSearch.class, MeetingReviewedEvidenceService.class,
                GenericAiClient.class, MeetingCallLogService.class);
        context.refresh();
        return context;
    }

    private void addDeepSeekKey() {
        addEntry("deepseek-id", "deepseek-v4-pro", api.deepBase() + "/v1/chat/completions", "openai", "unused-ds-key");
    }

    private void addEntry(String id, String model, String url, String format, String key) {
        ModelEntry entry = new ModelEntry();
        entry.setId(id);
        entry.setModelId(model);
        entry.setEnabled(true);
        entry.setApiUrl(url);
        entry.setApiFormat(format);
        entry.setApiKey(key);
        when(registry.getByModelId(id)).thenReturn(entry);
        when(registry.getByModelId(model)).thenReturn(entry);
    }

    private void useClaudeCli(String mode) throws Exception {
        Files.writeString(dir.resolve("plan.json"), cliReply(plan(true)));
        Files.writeString(dir.resolve("answer.json"), cliReply(answer(QUOTE_A)));
        Files.writeString(dir.resolve("failure.json"), "{\"is_error\":true,\"result\":\"API Error: 503 local fixture\"}");
        String body = "#!/bin/sh\n"
                + "printf '%s\\n' \"$$\" > " + shellQuote(dir.resolve("pid.txt")) + "\n"
                + "printf '%s\\n' \"$@\" >> " + shellQuote(dir.resolve("args.txt")) + "\n"
                + "printf 'call\\n' >> " + shellQuote(dir.resolve("calls.txt")) + "\n"
                + "prompt=$(cat)\nprintf '%s\\n' \"$prompt\" >> " + shellQuote(dir.resolve("prompts.txt")) + "\n";
        if ("fail".equals(mode)) {
            body += "cat " + shellQuote(dir.resolve("failure.json")) + "\nexit 1\n";
        } else if ("slow".equals(mode)) {
            body += "exec sleep 3\n";
        } else {
            body += "case \"$prompt\" in\n  *'写 1–3 条搜索词'*) cat " + shellQuote(dir.resolve("plan.json"))
                    + ";;\n  *) cat " + shellQuote(dir.resolve("answer.json")) + ";;\nesac\n";
        }
        Path binary = dir.resolve("claude-stub");
        Files.writeString(binary, body);
        assertTrue(binary.toFile().setExecutable(true));
        addEntry("c7d505d2", SONNET, binary.toString(), "claude-cli", "");
    }

    private int cliCalls() throws IOException {
        Path calls = dir.resolve("calls.txt");
        return Files.exists(calls) ? Files.readAllLines(calls).size() : 0;
    }

    private static String shellQuote(Path path) {
        return "'" + path.toString().replace("'", "'\"'\"'") + "'";
    }

    private static String cliReply(String reply) {
        return new JSONObject(true).fluentPut("type", "result").fluentPut("is_error", false).fluentPut("result", reply)
                .fluentPut("usage", Map.of("input_tokens", 100, "output_tokens", 20)).toJSONString();
    }

    private void assertFact(JSONObject packet) {
        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        assertEquals(REQUEST_ID, packet.getString("requestId"));
        assertEquals(ASOF, packet.getString("asOf"));
        assertEquals(1, packet.getJSONArray("claims").size());
        JSONObject claim = packet.getJSONArray("claims").getJSONObject(0);
        assertEquals("101.811", claim.getString("value"));
        JSONObject review = packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("B").getJSONObject("review");
        assertNotNull(review, "even agreement on different pages must have a review");
        assertEquals("CONFIRM", review.getString("verdict"));
        assertEquals("VERIFIED", review.getString("status"));
        assertEquals(api.pageA(), claim.getJSONArray("sourceUrls").getString(0));
        assertEquals(api.pageB(), claim.getJSONArray("reviewLinks").getString(0));
        assertEquals(2, claim.getJSONArray("quotes").size());
        assertTrue(packet.getJSONArray("provisionalClaims").isEmpty());
        assertEquals(1, MeetingReviewedEvidenceService.acceptPacket(packet, REQUEST_ID, QUESTION).results.size());
    }

    private static String plan(boolean sideA) {
        return new JSONObject(true).fluentPut("queries", List.of(sideA ? QUERY_A : QUERY_B)).toJSONString();
    }

    private static String answer(String quote) {
        return new JSONObject(true).fluentPut("answer", new JSONObject(true).fluentPut("value", "101.811")
                .fluentPut("unit", "点").fluentPut("period", "2026-10-23").fluentPut("statement", "10月23日美元指数收于101.811"))
                .fluentPut("quotes", List.of(Map.of("page", "P1", "text", quote)))
                .fluentPut("components", List.of()).fluentPut("operation", "none").toJSONString();
    }

    private static String longPage(String quote) {
        return "PAGE_HEAD\n" + quote + "\n" + "a".repeat(18_000) + "MIDDLE_MUST_BE_OMITTED"
                + "b".repeat(18_000) + "\nPAGE_TAIL";
    }

    private static byte[] pdf(String quote) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream text = new PDPageContentStream(document, page)) {
                text.beginText();
                text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                text.newLineAtOffset(40, 700);
                text.showText(quote);
                for (int i = 0; i < 6; i++) {
                    text.newLineAtOffset(0, -16);
                    text.showText("This public market bulletin records the final closing level for that trading session.");
                }
                text.endText();
            }
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static final class LocalApis {
        final HttpServer server;
        final HttpServer deepSeek;
        final List<String> deepRequests = new CopyOnWriteArrayList<>();
        final List<JSONObject> webRequests = new CopyOnWriteArrayList<>();
        final List<JSONObject> chatRequests = new CopyOnWriteArrayList<>();
        final List<String> extractPrompts = new CopyOnWriteArrayList<>();
        final List<String> pageRequests = new CopyOnWriteArrayList<>();
        final AtomicInteger webhookRequests = new AtomicInteger();
        volatile int searchStatus = 200;
        volatile String webReply;
        volatile boolean includeRejectedPages;
        volatile boolean inventQuotes;
        volatile boolean pdfPages;
        volatile byte[] pdfA;
        volatile byte[] pdfB;

        LocalApis() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                deepSeek = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            server.createContext("/", this::handle);
            deepSeek.createContext("/", this::handleDeepSeek);
            server.start();
            deepSeek.start();
        }

        void stop() {
            server.stop(0);
            deepSeek.stop(0);
        }

        String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        String deepBase() { return "http://127.0.0.1:" + deepSeek.getAddress().getPort(); }
        String pageA() { return base() + "/pages/a" + (pdfPages ? ".pdf" : ""); }
        String pageB() { return base() + "/pages/b" + (pdfPages ? ".pdf" : ""); }

        void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/responses")) {
                JSONObject body = body(exchange);
                webRequests.add(new JSONObject(true).fluentPut("path", path).fluentPut("body", body)
                        .fluentPut("authorization", exchange.getRequestHeaders().getFirst("Authorization")));
                String text = webReply == null ? results(body.toJSONString()).toJSONString() : webReply;
                JSONObject envelope = new JSONObject(true).fluentPut("output", List.of(
                        Map.of("type", "web_search_call", "status", "completed"),
                        Map.of("type", "message", "role", "assistant", "content", List.of(Map.of("type", "output_text", "text", text)))))
                        .fluentPut("usage", Map.of("input_tokens", 100, "output_tokens", 20));
                send(exchange, searchStatus, envelope.toJSONString());
            } else if (path.endsWith("/chat/completions")) {
                JSONObject body = body(exchange);
                chatRequests.add(body);
                JSONArray messages = body.getJSONArray("messages");
                String prompt = messages.getJSONObject(messages.size() - 1).getString("content");
                boolean sideA = SONNET.equals(body.getString("model"));
                String reply;
                if (prompt.contains("写 1–3 条搜索词")) reply = plan(sideA);
                else if (prompt.contains("用来找一手来源或更新的一期")) reply = plan(false);
                else if (prompt.contains("逐项检查")) {
                    JSONObject reviewed = JSON.parseObject(answer(QUOTE_B));
                    reviewed.getJSONArray("quotes").getJSONObject(0).put("page", "P2");
                    reply = reviewed.fluentPut("verdict", "CONFIRM")
                            .fluentPut("reason", "原文支持同一天的收盘数值").toJSONString();
                } else {
                    extractPrompts.add(prompt);
                    reply = answer(inventQuotes ? "2026-10-23 DXY closed at 101.811 points, an unprecedented record."
                            : sideA ? QUOTE_A : QUOTE_B);
                }
                send(exchange, 200, new JSONObject(true).fluentPut("choices", List.of(Map.of("message", Map.of("content", reply))))
                        .fluentPut("usage", Map.of("prompt_tokens", 100, "completion_tokens", 20)).toJSONString());
            } else if (path.startsWith("/pages/")) {
                pageRequests.add(path);
                byte[] bytes = path.endsWith("a.pdf") ? pdfA : path.endsWith("b.pdf") ? pdfB : null;
                if (bytes == null) send(exchange, 404, "{}");
                else {
                    exchange.getResponseHeaders().set("Content-Type", "application/pdf");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var out = exchange.getResponseBody()) { out.write(bytes); }
                }
            } else {
                if ("/webhook".equals(path)) webhookRequests.incrementAndGet();
                send(exchange, 404, "{}");
            }
        }

        void handleDeepSeek(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            deepRequests.add(exchange.getRequestMethod() + " " + path);
            JSONObject body = body(exchange);
            if ("/v1/tools/search".equals(path)) send(exchange, searchStatus, results(body.getString("query")).toJSONString());
            else if ("/v1/tools/fetch".equals(path)) {
                String url = body.getString("url");
                String text = pageA().equals(url) ? QUOTE_A : pageB().equals(url) ? QUOTE_B : null;
                send(exchange, text == null ? 404 : 200, new JSONObject(true).fluentPut("content", text).toJSONString());
            } else send(exchange, 402, "{\"error\":\"DeepSeek must not be called\"}");
        }

        JSONObject results(String query) {
            JSONArray hits = new JSONArray();
            if (includeRejectedPages) {
                hits.add(Map.of("url", base() + "/pages/future", "title", "未来报道", "date", "2026-10-26"));
                hits.add(Map.of("url", base() + "/pages/unreadable", "title", "无法读取的页面", "date", "2026-10-24"));
            }
            hits.add(Map.of("url", query.contains(QUERY_A) ? pageA() : pageB(), "title", "美元指数收盘公告", "date", "2026-10-24"));
            return new JSONObject(true).fluentPut("results", hits);
        }

        static JSONObject body(HttpExchange exchange) throws IOException {
            String text = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            return text.isBlank() ? new JSONObject() : JSON.parseObject(text);
        }

        static void send(HttpExchange exchange, int status, String text) throws IOException {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        }
    }
}
