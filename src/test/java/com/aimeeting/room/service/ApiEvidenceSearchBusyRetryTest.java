package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dao.AiMeetingCallLogMapper;
import com.aimeeting.room.entity.AiMeetingCallLog;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * G2 contract: ApiEvidenceSearch consumes the injected Clock and LongConsumer sleeper (milliseconds).
 * The beans are intentionally unused by the old implementation, so failures exercise real HTTP behaviour.
 */
class ApiEvidenceSearchBusyRetryTest {
    private static final String QUESTION = "【当日】【市场】截至2026-10-23收盘，美元指数（DXY）收盘水平是多少？";
    private static final String ASOF = "2026-10-25";
    private static final String REQUEST_ID = "meeting-g2";
    private static final String SIDE_A = "claude-sonnet-5-5";
    private static final String SIDE_B = "gpt-6.1-sol";
    private static final String QUERY_A = "美元指数 10月23日 收盘 原始公告";
    private static final String QUERY_B = "DXY October 23 closing level";
    private static final String QUOTE_A = "2026-10-23 DXY closed at 101.811 points.";
    private static final String QUOTE_B = "DXY closing level on 2026-10-23 was 101.811 points.";
    private static final long MEETING_ID = 71002L;
    private static final long BUDGET_MS = 600_000;

    private final FakeTime time = new FakeTime();
    private final List<AiMeetingCallLog> rows = new CopyOnWriteArrayList<>();
    private final List<String> fetched = new CopyOnWriteArrayList<>();
    private final CountDownLatch sideBFinished = new CountDownLatch(1);
    private final AtomicInteger sideBLoggedCalls = new AtomicInteger();
    private final LocalApis api = new LocalApis();
    private AnnotationConfigApplicationContext context;

    @AfterEach
    void stop() throws InterruptedException {
        sideBFinished.countDown();
        if (context != null) context.close();
        api.server.stop(0);
        api.deepSeek.stop(0);
        api.handlers.shutdownNow();
        assertTrue(api.handlers.awaitTermination(2, TimeUnit.SECONDS));
    }

    @Test
    void search503FourTimesThenSucceedsWithGrowingWaits() {
        api.fail("search", "503", 4);
        assertRecovery(search("gpt"), List.of(15_000L, 30_000L, 60_000L, 120_000L));
    }

    @Test
    void model503ThenSucceedsAndUsesItsAnswer() {
        api.fail("model", "503", 1);
        assertRecovery(search("gpt"), List.of(15_000L));
    }

    @ParameterizedTest(name = "{0} HTTP {1} waits beyond two failures")
    @CsvSource({"search, 500", "search, 429", "model, 500", "model, 429"})
    void http500And429RetryLike503(String endpoint, String status) {
        api.fail(endpoint, status, 4);
        assertRecovery(search("gpt"), List.of(15_000L, 30_000L, 60_000L, 120_000L));
    }

    @Test
    void busyWaitsStayAtTwoMinutesAfterReachingTheCap() {
        api.fail("search", "503", 6);
        assertRecovery(search("gpt"), List.of(15_000L, 30_000L, 60_000L, 120_000L, 120_000L, 120_000L));
    }

    @ParameterizedTest(name = "{0} stays busy until the question deadline")
    @ValueSource(strings = {"search", "model"})
    void busyUntilDeadlineEndsUnknownWithoutCallingAgain(String endpoint) {
        api.fail(endpoint, "503", Integer.MAX_VALUE);
        ApiEvidenceSearch search = search("gpt");

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertTimeoutPreemptively(Duration.ofSeconds(4),
                () -> assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class, () -> run(search, 25_000)));

        assertAll(
                () -> assertEquals("API_OUTCOME_UNKNOWN", rejected.getMessage()),
                () -> assertEquals(List.of(15_000L, 10_000L), time.waits,
                        "the last wait is clipped to the remaining deadline"),
                () -> assertEquals(25_000L, time.elapsed(), "busy responses must not end the question early"),
                () -> assertEquals(List.of(0L, 15_000L), api.targetTimes,
                        "no third attempt at or after the deadline"),
                () -> assertTrue(api.requestTimes.stream().allMatch(at -> at < 25_000L), api.requestTimes.toString()),
                () -> assertWaitLog(List.of(15_000L, 10_000L)));
    }

    @ParameterizedTest(name = "{0} {1} keeps the two-attempt rule")
    @CsvSource({"search, 400", "search, unreadable", "model, 400", "model, unreadable", "model, invalid_answer"})
    void ordinaryFailuresEndAfterTwoAttemptsWithoutBusyWaits(String endpoint, String failure) {
        api.fail(endpoint, failure, Integer.MAX_VALUE);
        ApiEvidenceSearch search = search("gpt");

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertTimeoutPreemptively(Duration.ofSeconds(4),
                () -> assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class, () -> run(search, BUDGET_MS)));

        assertAll(
                () -> assertEquals("API_OUTCOME_UNKNOWN", rejected.getMessage()),
                () -> assertEquals(2, api.targetTimes.size(), "two failed attempts for the same request"),
                () -> assertTrue(time.waits.stream().allMatch(wait -> wait <= 1_000L), time.waits.toString()),
                () -> assertTrue(time.elapsed() <= 1_000L, "ordinary failures must not consume a busy backoff"),
                () -> assertTrue(waitRows().isEmpty(), "ordinary failures must not be logged as proxy cooldown"));
    }

    @ParameterizedTest(name = "DeepSeek {0} HTTP 402 stops immediately")
    @ValueSource(strings = {"search", "model"})
    void deepSeek402StillStopsAtOnce(String endpoint) {
        api.fail(endpoint, "402", Integer.MAX_VALUE);
        ApiEvidenceSearch search = search("deepseek");

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertTimeoutPreemptively(Duration.ofSeconds(4),
                () -> assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class, () -> run(search, BUDGET_MS)));

        assertAll(
                () -> assertEquals(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED, rejected.getMessage()),
                () -> assertEquals(1, api.targetTimes.size(), "never retry an exhausted balance"),
                () -> assertTrue(time.waits.isEmpty()),
                () -> assertEquals(0L, time.elapsed()),
                () -> assertTrue(waitRows().isEmpty()));
    }

    private void assertRecovery(ApiEvidenceSearch search, List<Long> waits) {
        JSONObject packet = assertTimeoutPreemptively(Duration.ofSeconds(4),
                () -> assertDoesNotThrow(() -> run(search, BUDGET_MS), "busy replies must recover within the question budget"));
        assertAll(
                () -> assertFact(packet),
                () -> assertEquals(waits.size() + 1, api.targetTimes.size(), "all retries reach the local endpoint"),
                () -> assertEquals(waits, time.waits, "inject and honour the growing wait sequence"),
                () -> assertWaitLog(waits));
        long expectedTime = 0;
        for (int i = 0; i < api.targetTimes.size(); i++) {
            assertEquals(expectedTime, api.targetTimes.get(i), "wait before the next HTTP attempt");
            if (i < waits.size()) expectedTime += waits.get(i);
        }
        assertEquals(0, context.getBean(MeetingCallLogService.class).usage(MEETING_ID).getTotal().getMeteredCalls());
        assertTrue(api.deepRequests.isEmpty(), "GPT retries cannot fall back to DeepSeek");
    }

    private JSONObject run(ApiEvidenceSearch search, long budget) {
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(MEETING_ID, 2, 12L, "evidence_search")) {
            return search.search(REQUEST_ID, QUESTION, ASOF, budget);
        }
    }

    private void assertFact(JSONObject packet) {
        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        assertEquals(1, packet.getJSONArray("claims").size());
        JSONObject claim = packet.getJSONArray("claims").getJSONObject(0);
        assertEquals("101.811", claim.getString("value"));
        JSONObject review = packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("B").getJSONObject("review");
        assertNotNull(review, "recovered searches still require review before becoming facts");
        assertEquals("CONFIRM", review.getString("verdict"));
        assertEquals("VERIFIED", review.getString("status"));
        assertEquals(List.of(api.page(true)), claim.getJSONArray("sourceUrls"));
        assertEquals(List.of(api.page(false)), claim.getJSONArray("reviewLinks"));
        assertEquals(QUOTE_A, claim.getJSONArray("quotes").getJSONObject(0).getString("text"));
        assertEquals(QUOTE_B, claim.getJSONArray("quotes").getJSONObject(1).getString("text"));
        assertTrue(fetched.containsAll(List.of(api.page(true), api.page(false))), "use program-fetched pages");
        assertTrue(packet.getJSONArray("provisionalClaims").isEmpty());
        assertEquals(1, MeetingReviewedEvidenceService.acceptPacket(packet, REQUEST_ID, QUESTION).results.size());
    }

    private List<AiMeetingCallLog> waitRows() {
        return rows.stream().filter(row -> {
            String status = String.valueOf(row.getStatus()).toLowerCase(Locale.ROOT);
            return status.contains(api.failure) && (status.contains("wait") || status.contains("busy") || status.contains("retry"));
        }).collect(Collectors.toList());
    }

    private void assertWaitLog(List<Long> waits) {
        List<AiMeetingCallLog> logged = waitRows();
        assertEquals(waits, logged.stream().map(AiMeetingCallLog::getDurationMs).collect(Collectors.toList()),
                "persist each wait with its duration and busy HTTP status, including deadline waits");
        for (AiMeetingCallLog row : logged) {
            assertEquals(MEETING_ID, row.getMeetingId());
            assertEquals(2, row.getRoundNumber());
            assertEquals(12L, row.getMemberId());
            assertEquals("evidence_search", row.getStage());
            assertEquals("search".equals(api.target) ? "gpt-web-search" : SIDE_A, row.getModel());
            assertNotNull(row.getChannel());
            assertNull(row.getPromptTokens(), "waiting is not a paid model call");
            assertNull(row.getCompletionTokens());
        }
    }

    private ApiEvidenceSearch search(String engine) {
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        entry(registry, SIDE_A, api.base() + "/sides/v1/chat/completions");
        entry(registry, SIDE_B, api.base() + "/gpt/v1/chat/completions");
        entry(registry, "deepseek-v4-pro", api.deepBase() + "/v1/chat/completions");
        SourceDocumentFetcher fetcher = mock(SourceDocumentFetcher.class);
        when(fetcher.fetchText(anyString())).thenAnswer(invocation -> {
            String url = invocation.getArgument(0);
            fetched.add(url);
            return api.page(true).equals(url) ? QUOTE_A : api.page(false).equals(url) ? QUOTE_B : null;
        });
        AiMeetingCallLogMapper mapper = mock(AiMeetingCallLogMapper.class);
        when(mapper.insert(any(AiMeetingCallLog.class))).thenAnswer(invocation -> {
            AiMeetingCallLog row = invocation.getArgument(0);
            rows.add(row);
            if (SIDE_B.equals(row.getModel()) && "ok".equals(row.getStatus()) && sideBLoggedCalls.incrementAndGet() == 2) {
                sideBFinished.countDown();
            }
            return 1;
        });
        when(mapper.selectByMeetingId(MEETING_ID)).thenAnswer(invocation -> new ArrayList<>(rows));
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().remove("systemProperties");
        context.getEnvironment().getPropertySources().remove("systemEnvironment");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("g2-test", Map.of(
                "AI_MEETING_API_SEARCH_ENGINE", engine,
                "AI_MEETING_API_SEARCH_BASE", api.deepBase(),
                "AI_MEETING_API_SEARCH_SIDE_A", SIDE_A,
                "AI_MEETING_API_SEARCH_SIDE_B", SIDE_B)));
        context.getBeanFactory().registerSingleton("registry", registry);
        context.getBeanFactory().registerSingleton("sourceDocumentFetcher", fetcher);
        context.getBeanFactory().registerSingleton("callLogMapper", mapper);
        context.getBeanFactory().registerSingleton("apiEvidenceClock", time);
        context.getBeanFactory().registerSingleton("apiEvidenceSleeper", (LongConsumer) time::sleep);
        context.register(ApiEvidenceSearch.class, MeetingCallLogService.class);
        context.refresh();
        return context.getBean(ApiEvidenceSearch.class);
    }

    private static void entry(ModelRegistryStore registry, String model, String url) {
        ModelEntry entry = new ModelEntry();
        entry.setId(model);
        entry.setModelId(model);
        entry.setEnabled(true);
        entry.setApiUrl(url);
        entry.setApiFormat("openai");
        entry.setApiKey("local-test-key");
        when(registry.getByModelId(model)).thenReturn(entry);
    }

    private static final class FakeTime extends Clock {
        final long start = System.currentTimeMillis();
        final AtomicLong now = new AtomicLong(start);
        final List<Long> waits = new CopyOnWriteArrayList<>();

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            return new Clock() {
                @Override public ZoneId getZone() { return zone; }
                @Override public Clock withZone(ZoneId other) { return FakeTime.this.withZone(other); }
                @Override public Instant instant() { return FakeTime.this.instant(); }
                @Override public long millis() { return FakeTime.this.millis(); }
            };
        }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis()); }
        @Override public long millis() { return now.get(); }
        long elapsed() { return millis() - start; }

        void sleep(long millis) {
            assertTrue(millis > 0, "waits must be positive");
            assertTrue(waits.size() < 20, "bound a broken retry loop without real sleeping");
            waits.add(millis);
            now.addAndGet(millis);
        }
    }

    private final class LocalApis {
        final HttpServer server;
        final HttpServer deepSeek;
        final ExecutorService handlers = Executors.newCachedThreadPool();
        final List<Long> targetTimes = new CopyOnWriteArrayList<>();
        final List<Long> requestTimes = new CopyOnWriteArrayList<>();
        final List<String> deepRequests = new CopyOnWriteArrayList<>();
        String target;
        String failure;
        int failures;

        LocalApis() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                deepSeek = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException error) {
                throw new IllegalStateException(error);
            }
            server.setExecutor(handlers);
            deepSeek.setExecutor(handlers);
            server.createContext("/", exchange -> handle(exchange, false));
            deepSeek.createContext("/", exchange -> handle(exchange, true));
            server.start();
            deepSeek.start();
        }

        void fail(String endpoint, String reply, int count) {
            target = endpoint;
            failure = reply;
            failures = count;
        }

        String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        String deepBase() { return "http://127.0.0.1:" + deepSeek.getAddress().getPort(); }
        String page(boolean a) { return base() + (a ? "/pages/a" : "/pages/b"); }

        void handle(HttpExchange exchange, boolean deep) throws IOException {
            requestTimes.add(time.elapsed());
            String path = exchange.getRequestURI().getPath();
            if (deep) deepRequests.add(path);
            JSONObject body = JSON.parseObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            boolean chat = path.endsWith("/chat/completions");
            boolean web = path.endsWith("/responses");
            boolean search = web || path.endsWith("/tools/search");
            String prompt = chat ? body.getJSONArray("messages").getJSONObject(0).getString("content") : "";
            boolean a = chat ? SIDE_A.equals(body.getString("model")) : body.toJSONString().contains(QUERY_A);
            boolean extract = chat && prompt.contains("只依据下面抓到的原文回答问题");
            if (a && (("search".equals(target) && search) || ("model".equals(target) && extract))) {
                // Finish the healthy side before advancing the shared clock; thread order cannot spend its budget.
                try {
                    if (!sideBFinished.await(2, TimeUnit.SECONDS)) {
                        send(exchange, 500, "healthy side did not finish");
                        return;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                    return;
                }
                targetTimes.add(time.elapsed());
                if (targetTimes.size() <= failures) {
                    if ("unreadable".equals(failure)) send(exchange, 200, "not JSON");
                    else if ("invalid_answer".equals(failure)) send(exchange, 200, chatReply("无法解析的模型答案"));
                    else send(exchange, Integer.parseInt(failure), "402".equals(failure)
                            ? "{\"error\":{\"message\":\"Insufficient Balance\"}}"
                            : "{\"error\":{\"message\":\"local fixture failure\"}}");
                    return;
                }
            }
            if (search) {
                String result = new JSONObject(true).fluentPut("results", List.of(Map.of(
                        "url", page(a), "title", "美元指数收盘公告", "date", "2026-10-24T00:00:00+08:00"))).toJSONString();
                send(exchange, 200, web ? new JSONObject(true).fluentPut("output", List.of(Map.of(
                        "type", "message", "role", "assistant", "content", List.of(Map.of(
                                "type", "output_text", "text", result))))).toJSONString() : result);
            } else if (path.endsWith("/tools/fetch")) {
                String url = body.getString("url");
                fetched.add(url);
                send(exchange, 200, new JSONObject(true).fluentPut("content", page(true).equals(url) ? QUOTE_A : QUOTE_B).toJSONString());
            } else if (chat) {
                String reply;
                if (prompt.contains("写 1–3 条搜索词")) {
                    reply = new JSONObject(true).fluentPut("queries", List.of(a ? QUERY_A : QUERY_B)).toJSONString();
                } else if (extract) {
                    reply = new JSONObject(true).fluentPut("answer", Map.of("value", "101.811", "unit", "点",
                                    "period", "2026-10-23", "statement", "10月23日美元指数收于101.811"))
                            .fluentPut("quotes", List.of(Map.of("page", "P1", "text", a ? QUOTE_A : QUOTE_B)))
                            .fluentPut("components", Collections.emptyList()).fluentPut("operation", "none").toJSONString();
                } else if (prompt.contains("用来找一手来源或更新的一期")) {
                    reply = new JSONObject(true).fluentPut("queries", List.of(QUERY_B)).toJSONString();
                } else reply = new JSONObject(true).fluentPut("verdict", "CONFIRM").fluentPut("reason", "原文支持收盘数值")
                        .fluentPut("answer", Map.of("value", "101.811", "unit", "点", "period", "2026-10-23",
                                "statement", "10月23日美元指数收于101.811"))
                        .fluentPut("quotes", List.of(Map.of("page", "P2", "text", QUOTE_B)))
                        .fluentPut("components", Collections.emptyList()).fluentPut("operation", "none").toJSONString();
                send(exchange, 200, chatReply(reply));
            } else send(exchange, 404, "{}");
        }
    }

    private static String chatReply(String content) {
        return new JSONObject(true).fluentPut("choices", List.of(Map.of("message", Map.of("content", content)))).toJSONString();
    }

    private static void send(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
