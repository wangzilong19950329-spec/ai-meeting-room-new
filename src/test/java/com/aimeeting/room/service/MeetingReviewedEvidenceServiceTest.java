package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.sun.net.httpserver.HttpServer;
import okhttp3.OkHttpClient;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MeetingReviewedEvidenceServiceTest {
    private static JSONObject packet(String status, String requestId) {
        return JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"requestId\":\"" + requestId + "\",\"question\":\"联合国宪章签署年份\","
                + "\"status\":\"" + status + "\",\"audit\":{\"reviewCalls\":1,\"trail\":["
                + "{\"phase\":\"search\",\"status\":\"FOUND\",\"searchCount\":1,"
                + "\"ids\":[\"year\"],\"links\":[\"https://un.org/a\"]},"
                + "{\"phase\":\"review\",\"id\":\"year\",\"verdict\":\"PASS\","
                + "\"reviewerVerdict\":\"PASS\",\"searchCount\":1,"
                + "\"links\":[\"https://un.org/b\"]}]},"
                + "\"claims\":[{\"id\":\"year\",\"statement\":\"签署于1945年\","
                + "\"sourceUrls\":[\"https://un.org/a\"],\"reviewLinks\":[\"https://un.org/b\"],"
                + "\"reviewMethod\":\"TWO_ISOLATED_DEEPSEEK_SEARCHES\"}]}");
    }

    @Test
    void acceptsOnlyMatchingCrossCheckedPacketWithTwoSearchProofLinks() {
        MeetingReviewedEvidenceService.ReviewedEvidence accepted =
                MeetingReviewedEvidenceService.acceptPacket(packet("CROSS_CHECKED", "meeting-a"), "meeting-a");
        assertEquals(1, accepted.results.size());
        assertEquals("n8n-deepseek-reviewed", accepted.results.get(0).provider);
        assertEquals("https://un.org/a", accepted.results.get(0).url);
        assertEquals("N8N_PACKET_IDENTITY_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(packet("CROSS_CHECKED", "wrong"), "meeting-a")).getMessage());
        assertEquals("N8N_PACKET_IDENTITY_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(packet("CROSS_CHECKED", "meeting-a"),
                        "meeting-a", "another question")).getMessage());
        assertEquals("0.50", MeetingReviewedEvidenceService.acceptPacket(
                packet("PARTIAL", "meeting-a"), "meeting-a").confidenceScore.toPlainString());
        JSONObject missingAudit = packet("CROSS_CHECKED", "meeting-a");
        missingAudit.getJSONObject("audit").remove("trail");
        assertEquals("N8N_CLAIM_PROOF_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(missingAudit, "meeting-a")).getMessage());
        JSONObject terminalError = packet("CROSS_CHECKED", "meeting-a");
        terminalError.getJSONObject("audit").getJSONArray("trail").add(JSON.parseObject(
                "{\"phase\":\"review\",\"status\":\"ERROR\"}"));
        assertEquals("N8N_PACKET_AUDIT_ERROR", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(terminalError, "meeting-a")).getMessage());
        JSONObject missingReviewLink = packet("CROSS_CHECKED", "meeting-a");
        missingReviewLink.getJSONArray("claims").getJSONObject(0).remove("reviewLinks");
        assertEquals("N8N_CLAIM_PROOF_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(missingReviewLink, "meeting-a")).getMessage());
        JSONObject laterContradicted = packet("CROSS_CHECKED", "meeting-a");
        laterContradicted.getJSONObject("audit").getJSONArray("trail").add(JSON.parseObject(
                "{\"phase\":\"review\",\"id\":\"year\",\"verdict\":\"REJECT\"}"));
        assertEquals("N8N_CLAIM_PROOF_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(laterContradicted, "meeting-a")).getMessage());
    }

    @Test
    void incompleteReviewAdmitsOnlyAuditedUnknownAsProvisional() {
        JSONObject limited = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"requestId\":\"meeting-a\",\"question\":\"全球 token 用量\",\"status\":\"UNVERIFIED\","
                + "\"claims\":[],\"provisionalClaims\":[{\"id\":\"usage\","
                + "\"statement\":\"候选估计为100亿\",\"sourceUrls\":[\"https://example.com/a\"],"
                + "\"reviewVerdict\":\"UNKNOWN\",\"confidenceBand\":\"LOW\","
                + "\"confidenceScore\":0.25,\"confidenceBasis\":\"UNCALIBRATED_POLICY_SCORE\","
                + "\"limitation\":\"缺少独立来源\"}],\"audit\":{\"reviewCalls\":1,\"trail\":["
                + "{\"phase\":\"search\",\"status\":\"FOUND\",\"searchCount\":1,"
                + "\"ids\":[\"usage\"],\"links\":[\"https://example.com/a\"]},"
                + "{\"phase\":\"review\",\"id\":\"usage\",\"verdict\":\"UNKNOWN\","
                + "\"reviewerVerdict\":\"UNKNOWN\",\"searchCount\":1}]} }");
        MeetingReviewedEvidenceService.ReviewedEvidence accepted =
                MeetingReviewedEvidenceService.acceptPacket(limited, "meeting-a", "全球 token 用量");
        assertEquals("0.25", accepted.confidenceScore.toPlainString());
        assertEquals(1, accepted.results.size());
        assertEquals("n8n-deepseek-provisional", accepted.results.get(0).provider);

        JSONObject contradicted = JSON.parseObject(limited.toJSONString());
        contradicted.getJSONObject("audit").getJSONArray("trail").add(JSON.parseObject(
                "{\"phase\":\"review\",\"id\":\"usage\",\"verdict\":\"REJECT\"}"));
        assertEquals("N8N_PROVISIONAL_PROOF_INVALID", assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(contradicted, "meeting-a")).getMessage());

        JSONObject failedReview = JSON.parseObject(limited.toJSONString());
        failedReview.getJSONObject("audit").getJSONArray("trail").add(JSON.parseObject(
                "{\"phase\":\"review\",\"status\":\"ERROR\"}"));
        assertEquals("N8N_PACKET_AUDIT_ERROR", assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(failedReview, "meeting-a")).getMessage());

        JSONObject reversedAudit = JSON.parseObject(limited.toJSONString());
        JSONArray trail = reversedAudit.getJSONObject("audit").getJSONArray("trail");
        Object first = trail.remove(0);
        trail.add(first);
        assertEquals("N8N_PROVISIONAL_PROOF_INVALID", assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(reversedAudit, "meeting-a")).getMessage());
    }

    @Test
    void citationCaptureFailureProvidesNoFactsButUnknownOutcomeStillFailsClosed() {
        JSONObject citationGap = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"requestId\":\"meeting-a\",\"question\":\"联合国宪章签署年份\","
                + "\"status\":\"ERROR\",\"claims\":[],\"provisionalClaims\":[],"
                + "\"audit\":{\"searchCalls\":1,\"reviewCalls\":0,\"trail\":["
                + "{\"phase\":\"search\",\"status\":\"ERROR\","
                + "\"reason\":\"CLAIM_CITATION_NOT_CAPTURED\"}]}}");
        MeetingReviewedEvidenceService.ReviewedEvidence unavailable =
                MeetingReviewedEvidenceService.acceptPacket(citationGap, "meeting-a", "联合国宪章签署年份");
        assertEquals(0, unavailable.results.size());
        assertEquals("0", unavailable.confidenceScore.toPlainString());

        JSONObject unknown = JSON.parseObject(citationGap.toJSONString());
        unknown.getJSONObject("audit").getJSONArray("trail").getJSONObject(0)
                .put("reason", "BRIDGE_PROVIDER_OUTCOME_UNKNOWN");
        assertEquals("N8N_OUTCOME_UNKNOWN", assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(unknown, "meeting-a")).getMessage());

        JSONObject fakeFact = JSON.parseObject(citationGap.toJSONString());
        fakeFact.getJSONArray("claims").add(JSON.parseObject("{\"id\":\"unsupported\"}"));
        assertEquals("N8N_PACKET_PROOF_MISSING", assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(fakeFact, "meeting-a")).getMessage());
    }

    private static JSONObject apiPacket(String status) {
        return JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"requestId\":\"meeting-a\",\"question\":\"美国9月CPI同比\",\"asOf\":\"2026-10-25\","
                + "\"status\":\"" + status + "\",\"provisionalClaims\":[],"
                + "\"audit\":{\"method\":\"API_TWO_MODEL_SOURCE_QUOTES\",\"searchCalls\":4,\"fetchCalls\":6},"
                + "\"claims\":[{\"id\":\"C1\",\"statement\":\"2026年9月CPI同比上涨3.7%\",\"value\":\"3.7\","
                + "\"unit\":\"%\",\"period\":\"2026-09\",\"reviewMethod\":\"TWO_MODEL_SOURCE_QUOTES\","
                + "\"sourceUrls\":[\"https://bls.gov/cpi\"],\"reviewLinks\":[\"https://stcn.com/cpi\"],"
                + "\"quotes\":[{\"side\":\"A\",\"url\":\"https://bls.gov/cpi\",\"text\":\"rose 3.7 percent\"},"
                + "{\"side\":\"B\",\"url\":\"https://stcn.com/cpi\",\"text\":\"9月CPI同比上涨3.7%\"}]}]}");
    }

    private static JSONObject apiLead() {
        return JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"requestId\":\"meeting-a\",\"question\":\"VIX收盘\",\"asOf\":\"2026-10-25\","
                + "\"status\":\"UNVERIFIED\",\"claims\":[],"
                + "\"audit\":{\"method\":\"API_TWO_MODEL_SOURCE_QUOTES\",\"searchCalls\":4,\"fetchCalls\":6},"
                + "\"provisionalClaims\":[{\"id\":\"L1\",\"statement\":\"10-23 VIX收于19.45\",\"value\":\"19.45\","
                + "\"reviewMethod\":\"SINGLE_MODEL_SOURCE_QUOTES\",\"sourceUrls\":[\"https://pap.pl/vix\"],"
                + "\"quotes\":[{\"side\":\"A\",\"url\":\"https://pap.pl/vix\",\"text\":\"do 19,45 pkt\"}],"
                + "\"reviewVerdict\":\"UNKNOWN\",\"confidenceBand\":\"LOW\",\"confidenceScore\":0.25,"
                + "\"confidenceBasis\":\"UNCALIBRATED_POLICY_SCORE\",\"limitation\":\"只有一个模型从原文核实\"}]}");
    }

    private static String rejection(JSONObject packet) {
        return assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> MeetingReviewedEvidenceService.acceptPacket(packet, "meeting-a")).getMessage();
    }

    @Test
    void anApiFactNeedsQuotesFromBothModelsAndOneModelsQuoteIsOnlyALead() {
        MeetingReviewedEvidenceService.ReviewedEvidence fact =
                MeetingReviewedEvidenceService.acceptPacket(apiPacket("CROSS_CHECKED"), "meeting-a", "美国9月CPI同比");
        assertEquals(1, fact.results.size());
        assertEquals("api-two-model-reviewed", fact.results.get(0).provider);
        assertEquals("https://bls.gov/cpi", fact.results.get(0).url);
        assertEquals("1", fact.confidenceScore.toPlainString());
        org.junit.jupiter.api.Assertions.assertFalse(fact.results.get(0).snippet.contains("未读取链接原文"),
                fact.results.get(0).snippet);

        JSONObject oneSided = apiPacket("CROSS_CHECKED");
        oneSided.getJSONArray("claims").getJSONObject(0).getJSONArray("quotes").remove(1);
        assertEquals("API_CLAIM_PROOF_INVALID", rejection(oneSided));
        JSONObject strayQuote = apiPacket("CROSS_CHECKED");
        strayQuote.getJSONArray("claims").getJSONObject(0).getJSONArray("quotes").getJSONObject(1)
                .put("url", "https://elsewhere.com/x");
        assertEquals("API_CLAIM_PROOF_INVALID", rejection(strayQuote));
        JSONObject n8nMethod = apiPacket("CROSS_CHECKED");
        n8nMethod.getJSONArray("claims").getJSONObject(0).put("reviewMethod", "TWO_ISOLATED_DEEPSEEK_SEARCHES");
        assertEquals("API_CLAIM_PROOF_INVALID", rejection(n8nMethod));
        // PARTIAL claims would become facts, so an API packet may never be PARTIAL.
        assertEquals("API_PACKET_STATUS_INVALID", rejection(apiPacket("PARTIAL")));

        MeetingReviewedEvidenceService.ReviewedEvidence lead =
                MeetingReviewedEvidenceService.acceptPacket(apiLead(), "meeting-a", "VIX收盘");
        assertEquals(1, lead.results.size());
        assertEquals("api-single-model-provisional", lead.results.get(0).provider);
        assertEquals("0.25", lead.confidenceScore.toPlainString());
        org.junit.jupiter.api.Assertions.assertTrue(lead.results.get(0).snippet.startsWith("【待核验"),
                lead.results.get(0).snippet);
        JSONObject confident = apiLead();
        confident.getJSONArray("provisionalClaims").getJSONObject(0).put("confidenceScore", 0.8);
        assertEquals("API_PROVISIONAL_PROOF_INVALID", rejection(confident));
        JSONObject unquoted = apiLead();
        unquoted.getJSONArray("provisionalClaims").getJSONObject(0).remove("quotes");
        assertEquals("API_PROVISIONAL_PROOF_INVALID", rejection(unquoted));
        JSONObject leadAsFact = apiLead();
        leadAsFact.put("claims", leadAsFact.getJSONArray("provisionalClaims"));
        leadAsFact.put("provisionalClaims", new JSONArray());
        assertEquals("API_PACKET_PROOF_MISSING", rejection(leadAsFact));

        JSONObject nothingFound = apiLead();
        nothingFound.put("provisionalClaims", new JSONArray());
        assertEquals(0, MeetingReviewedEvidenceService.acceptPacket(nothingFound, "meeting-a").results.size());
        nothingFound.getJSONObject("audit").put("searchCalls", 0);
        assertEquals("API_PACKET_PROOF_MISSING", rejection(nothingFound));
    }

    @Test
    void aCompanyFigureBothModelsCheckedIsHeldAsALeadDuringItsTrial() {
        JSONObject held = apiPacket("UNVERIFIED");
        JSONObject claim = held.getJSONArray("claims").getJSONObject(0);
        held.put("claims", new JSONArray());
        claim.put("reviewMethod", "TWO_MODEL_HELD");
        claim.put("reviewVerdict", "UNKNOWN");
        claim.put("confidenceBand", "LOW");
        claim.put("confidenceScore", 0.5);
        claim.put("confidenceBasis", "UNCALIBRATED_POLICY_SCORE");
        claim.put("limitation", "公司和行业类数据在验证期，先作线索");
        held.put("provisionalClaims", new JSONArray(List.of(claim)));

        MeetingReviewedEvidenceService.ReviewedEvidence lead = MeetingReviewedEvidenceService.acceptPacket(held, "meeting-a");
        assertEquals("api-two-model-held", lead.results.get(0).provider);
        assertEquals("0.5", lead.confidenceScore.toPlainString());

        claim.getJSONArray("quotes").remove(1);
        assertEquals("API_PROVISIONAL_PROOF_INVALID", rejection(held), "a held figure was quoted by both models");
    }

    @Test
    void theApiProviderSearchesWithoutAnN8nTokenAndAcceptsOnlyItsOwnRequest() {
        ApiEvidenceSearch api = org.mockito.Mockito.mock(ApiEvidenceSearch.class);
        org.mockito.Mockito.when(api.search(org.mockito.ArgumentMatchers.eq("meeting-a"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("2026-10-25"),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(apiPacket("CROSS_CHECKED"));
        MeetingReviewedEvidenceService service = new MeetingReviewedEvidenceService(true, "http://127.0.0.1:1/unused", "");
        org.springframework.test.util.ReflectionTestUtils.setField(service, "provider", "api");
        org.springframework.test.util.ReflectionTestUtils.setField(service, "apiSearch", api);

        assertEquals("api-two-model-reviewed",
                service.search("meeting-a", "美国9月CPI同比", "2026-10-25").results.get(0).provider);
        assertEquals("N8N_PACKET_IDENTITY_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> service.search("meeting-a", "另一个问题", "2026-10-25")).getMessage());
    }

    @Test
    void webhookCarriesTokenAndAcceptsOnlyItsOwnReviewedRequest() throws Exception {
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> question = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Meeting-Evidence-Token"));
            JSONObject request = JSON.parseObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            question.set(request.getString("question"));
            JSONObject response = packet("CROSS_CHECKED", request.getString("requestId"));
            byte[] bytes = response.toJSONString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try {
            MeetingReviewedEvidenceService service = new MeetingReviewedEvidenceService(true,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", "local-test-token");
            assertEquals(1, service.search("联合国宪章签署年份").results.size());
            assertEquals("local-test-token", token.get());
            assertEquals("联合国宪章签署年份", question.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theApiAcceptsAndForwardsATwentyMinuteQuestionBudget() {
        ApiEvidenceSearch api = mock(ApiEvidenceSearch.class);
        when(api.search(anyString(), anyString(), anyString(), anyLong())).thenReturn(apiPacket("CROSS_CHECKED"));
        MeetingReviewedEvidenceService service = apiService(api);

        var accepted = assertDoesNotThrow(() -> service.search("meeting-a", "美国9月CPI同比", "2026-10-25", 1_200_000L));

        assertEquals("CROSS_CHECKED", accepted.packet.getString("status"));
        verify(api).search("meeting-a", "美国9月CPI同比", "2026-10-25", 1_200_000L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"api", "n8n"})
    void aBudgetOverTwentyMinutesIsRefusedBeforeDispatch(String provider) throws Exception {
        AtomicInteger posts = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            posts.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            ApiEvidenceSearch api = mock(ApiEvidenceSearch.class);
            MeetingReviewedEvidenceService service = new MeetingReviewedEvidenceService(true,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", "local-test-token");
            ReflectionTestUtils.setField(service, "provider", provider);
            ReflectionTestUtils.setField(service, "apiSearch", api);

            assertEquals("REVIEWED_SEARCH_TIMEOUT_INVALID", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                    () -> service.search("meeting-a", "美国9月CPI同比", "2026-10-25", 1_200_001L)).getMessage());

            assertEquals(0, posts.get());
            verifyNoInteractions(api);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void bothDefaultSearchOverloadsGiveTheApiTwentyMinutes() {
        ApiEvidenceSearch api = mock(ApiEvidenceSearch.class);
        when(api.search(anyString(), anyString(), anyString(), anyLong())).thenAnswer(call -> {
            JSONObject response = apiPacket("CROSS_CHECKED");
            response.put("requestId", call.getArgument(0));
            response.put("asOf", call.getArgument(2));
            return response;
        });
        MeetingReviewedEvidenceService service = apiService(api);

        assertEquals("CROSS_CHECKED", service.search("meeting-a", "美国9月CPI同比", "2026-10-25").packet.getString("status"));
        assertEquals("CROSS_CHECKED", service.search("美国9月CPI同比").packet.getString("status"));

        ArgumentCaptor<Long> timeout = ArgumentCaptor.forClass(Long.class);
        verify(api, times(2)).search(anyString(), eq("美国9月CPI同比"), anyString(), timeout.capture());
        assertEquals(List.of(1_200_000L, 1_200_000L), timeout.getAllValues());
    }

    @Test
    void theBaseWebhookClientAllowsTwentyMinutesForTheWholeQuestion() {
        MeetingReviewedEvidenceService service = new MeetingReviewedEvidenceService(true,
                "http://127.0.0.1:1/unused", "local-test-token");
        OkHttpClient client = (OkHttpClient) ReflectionTestUtils.getField(service, "client");

        assertAll(
                () -> assertEquals(1_200_000, client.readTimeoutMillis()),
                () -> assertEquals(1_200_000, client.callTimeoutMillis()),
                () -> assertEquals(10_000, client.connectTimeoutMillis()));
    }

    @Test
    void theWebhookAcceptsTwentyMinutesAndUsesItForReadAndCallTimeouts() throws Exception {
        AtomicReference<JSONObject> submitted = new AtomicReference<>();
        AtomicInteger readTimeout = new AtomicInteger();
        AtomicLong callTimeout = new AtomicLong();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", exchange -> {
            JSONObject request = JSON.parseObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            submitted.set(request);
            byte[] bytes = packet("CROSS_CHECKED", request.getString("requestId")).toJSONString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try {
            MeetingReviewedEvidenceService service = new MeetingReviewedEvidenceService(true,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook", "local-test-token");
            OkHttpClient client = (OkHttpClient) ReflectionTestUtils.getField(service, "client");
            ReflectionTestUtils.setField(service, "client", client.newBuilder().addInterceptor(chain -> {
                readTimeout.set(chain.readTimeoutMillis());
                callTimeout.set(TimeUnit.NANOSECONDS.toMillis(chain.call().timeout().timeoutNanos()));
                return chain.proceed(chain.request());
            }).build());

            var accepted = assertDoesNotThrow(() -> service.search("meeting-c4", "联合国宪章签署年份", "2026-12-01", 1_200_000L));

            assertAll(
                    () -> assertEquals("CROSS_CHECKED", accepted.packet.getString("status")),
                    () -> assertEquals("meeting-c4", submitted.get().getString("requestId")),
                    () -> assertEquals("联合国宪章签署年份", submitted.get().getString("question")),
                    () -> assertEquals("2026-12-01", submitted.get().getString("asOf")),
                    () -> assertEquals(1_200_000, readTimeout.get()),
                    () -> assertEquals(1_200_000L, callTimeout.get()));
        } finally {
            server.stop(0);
        }
    }

    private static MeetingReviewedEvidenceService apiService(ApiEvidenceSearch api) {
        MeetingReviewedEvidenceService service = new MeetingReviewedEvidenceService(true, "http://127.0.0.1:1/unused", "");
        ReflectionTestUtils.setField(service, "provider", "api");
        ReflectionTestUtils.setField(service, "apiSearch", api);
        return service;
    }
}
