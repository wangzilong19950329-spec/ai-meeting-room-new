package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Codex finds the source; the program fetches it; a separate reading of the fetched text decides whether the
 * claim holds; the program compares amounts after converting units. Codex's own quote is never taken on trust.
 */
class CodexSourceVerifierTest {
    private static final String SOURCE = "https://static.cninfo.com.cn/finalpage/2026-10-08/1225595402.PDF";
    private static final String DOC = "比亚迪股份有限公司2026年9月产销快报。新能源汽车 本月销量 463,561 辆，去年同期 396,270 辆，"
            + "本年累计 3,131,576 辆。海外销量 本月 71,256 辆。以上数据未经审计，" + "仅供投资者参考。".repeat(20);
    private static final String QUOTE = "新能源汽车 本月销量 463,561 辆";

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    // ---- acceptance 1: supported and the numbers agree -> verified, keeping the member's own wording ----

    @Test
    void aClaimTheFetchedSourceSupportsIsVerifiedAndKeepsItsOwnWording() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "原文列明9月销量463,561辆"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), verdict.toJSONString());
        assertEquals("比亚迪2026年9月新能源汽车销量为463,561辆", verdict.getString("statement"));
        assertEquals(QUOTE, verdict.getString("quote"));
        assertEquals(SOURCE, verdict.getString("sourceUrl"));
        assertEquals("2026-10-08", verdict.getString("publishedAt"));
        JSONObject sent = JSON.parseObject(codex.readingBodies.get(0));
        assertTrue(sent.get("tools") == null, "the reading must not search: " + sent);
        String prompt = sent.getJSONArray("messages").toJSONString();
        assertTrue(prompt.contains("海外销量 本月 71,256 辆"), "the reading sees the fetched source itself: " + prompt);
        assertTrue(prompt.contains("比亚迪2026年9月新能源汽车销量为463,561辆"), prompt);
    }

    // ---- acceptance 2: contradicted, or an order of magnitude off -> corrected with the source sentence ----

    @Test
    void aClaimTheSourceContradictsIsCorrectedWithTheSourceSentence() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("CONTRADICTED", SOURCE));
        codex.readings = List.of(reading("CONTRADICTED", QUOTE, "原文为463,561辆，不是约48万辆"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪9月新能源车销量约48万辆"));

        assertEquals(CodexSourceVerifier.CONTRADICTED, verdict.getString("status"), verdict.toJSONString());
        assertEquals(QUOTE, verdict.getString("statement"));
        assertEquals("原文为463,561辆，不是约48万辆", verdict.getString("explanation"));
    }

    // A source published before the event a claim describes cannot confirm or correct that event: it is about
    // something else, so the event is reported as not found (a fake 2026 announcement once matched a real 2024 one).
    @Test
    void aSourcePublishedBeforeTheClaimedEventReportsTheEventNotFoundWhateverTheReadingSays() throws Exception {
        for (String claim : List.of("2026-10-20比亚迪公告：9月新能源汽车销量463,561辆",
                "比亚迪于2026年10月20日公告9月新能源汽车销量463,561辆")) {
            stop();
            server = null;
            FakeCodex codex = new FakeCodex(codexSays("CONTRADICTED", SOURCE));
            codex.readings = List.of(reading("SUPPORTED", QUOTE, "销量一致"));

            JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-25", claim(claim));

            assertEquals(CodexSourceVerifier.EVENT_NOT_FOUND, verdict.getString("status"), verdict.toJSONString());
            assertEquals("SOURCE_PREDATES_EVENT", verdict.getString("reason"));
            assertTrue(verdict.getString("explanation").contains("2026-10-08") && verdict.getString("explanation").contains("2026-10-20"),
                    verdict.toJSONString());
            assertEquals(QUOTE, verdict.getString("statement"), "what the source does say is kept for the record");
        }
    }

    // An appeal is checked once more: Codex is told which source was used, what it concluded and what the member
    // objected to, and asked for a more direct original; the program then fetches and judges as usual.
    @Test
    void aRecheckTellsCodexThePreviousSourceVerdictAndTheAppealThenJudgesAsUsual() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "原文列明9月销量463,561辆"));
        JSONObject previous = new JSONObject(true);
        previous.put("status", CodexSourceVerifier.CONTRADICTED);
        previous.put("sourceUrl", "https://example.org/old-page");
        previous.put("publishedAt", "2023-12-31");
        previous.put("explanation", "原文为2023年数据");

        JSONObject verdict = verifier(codex.start(), DOC).recheck("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"),
                previous, "甲：页面不对，核对用的是2023年的旧页面");

        assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), verdict.toJSONString());
        String asked = JSON.parseObject(codex.searchBodies.get(0)).getString("input");
        assertTrue(asked.contains("【异议复核】") && asked.contains("https://example.org/old-page")
                && asked.contains("甲：页面不对，核对用的是2023年的旧页面"), asked);
    }

    // An as-of date (截至) says when the claim was looked at, not when an event happened.
    @Test
    void aSourcePublishedAfterTheClaimedEventOrBeforeOnlyItsAsOfDateIsJudgedAsUsual() throws Exception {
        for (String claim : List.of("2026-09-30止，比亚迪9月新能源汽车销量为463,561辆",
                "截至2026-10-20，比亚迪9月新能源汽车销量为463,561辆")) {
            stop();
            server = null;
            FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
            codex.readings = List.of(reading("SUPPORTED", QUOTE, "原文列明9月销量463,561辆"));

            JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-25", claim(claim));

            assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), claim + " → " + verdict.toJSONString());
        }
    }

    @Test
    void anAmountTenTimesOffIsCorrectedEvenWhenTheReadingMissesIt() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "销量一致"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量约为46,356辆"));

        assertEquals(CodexSourceVerifier.CONTRADICTED, verdict.getString("status"), verdict.toJSONString());
        assertEquals("NUMBER_MAGNITUDE", verdict.getString("reason"));
        assertTrue(verdict.getString("explanation").contains("数量级"), verdict.toJSONString());
    }

    // ---- acceptance 3: only partly in the source -> partial, saying what the source leaves out ----

    @Test
    void aClaimOnlyPartlyInTheSourceIsPartialAndSaysWhatIsMissing() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("PARTIAL", QUOTE, "原文未提海外订单"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18",
                claim("比亚迪2026年9月新能源汽车销量为463,561辆，海外订单创新高"));

        assertEquals(CodexSourceVerifier.PARTIAL, verdict.getString("status"), verdict.toJSONString());
        assertEquals("原文未提海外订单", verdict.getString("explanation"));
    }

    @Test
    void aSupportedClaimWithANumberTheSourceLacksIsOnlyPartial() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "一致"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18",
                claim("比亚迪2026年9月新能源汽车销量为463,561辆，同比增长16.98%"));

        assertEquals(CodexSourceVerifier.PARTIAL, verdict.getString("status"), verdict.toJSONString());
        assertEquals("NUMBER_NOT_IN_SOURCE", verdict.getString("reason"));
        assertTrue(verdict.getString("explanation").contains("16.98%"), verdict.toJSONString());
    }

    // ---- acceptance 4: the source does not address it, or Codex found none -> not found ----

    @Test
    void aSourceThatDoesNotAddressTheClaimIsNotFound() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("NOT_ADDRESSED", "", "原文只有产销数据"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪董事会新增100亿元回购"));

        assertEquals(CodexSourceVerifier.NOT_FOUND, verdict.getString("status"), verdict.toJSONString());
        assertEquals("NOT_ADDRESSED", verdict.getString("reason"));
    }

    @Test
    void codexFindingNoSourceIsNotFoundWithoutFetchingAnything() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("NOT_FOUND", ""));
        SourceDocumentFetcher fetcher = mock(SourceDocumentFetcher.class);

        JSONObject verdict = verifier(codex.start(), fetcher).check("2026-10-18", claim("比亚迪董事会新增100亿元回购"));

        assertEquals(CodexSourceVerifier.NOT_FOUND, verdict.getString("status"));
        assertEquals("SOURCE_NOT_FOUND", verdict.getString("reason"));
        assertEquals(0, codex.readingBodies.size());
    }

    // ---- acceptance 5: the source cannot be read, or the reading fails -> the check did not happen ----

    @Test
    void aSourceTheProgramCannotFetchMeansTheCheckDidNotHappen() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));

        JSONObject verdict = verifier(codex.start(), (String) null).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"), verdict.toJSONString());
        assertEquals("SOURCE_FETCH_FAILED", verdict.getString("reason"));
        assertEquals(SOURCE, verdict.getString("sourceUrl"));
        assertEquals(0, codex.readingBodies.size());
    }

    @Test
    void anUnreadableLinkMakesCodexLookOnceForAPublicOneAndTheCheckGoesOn() throws Exception {
        String blocked = "https://www.sec.gov/Archives/edgar/data/1577552/x.htm";
        String open = "https://www.alibabagroup.com/zh-HK/document-1";
        FakeCodex codex = new FakeCodex(List.of(
                response(reply("VERIFIED", "x", QUOTE, blocked, "2026-08-20"), blocked).toJSONString(),
                response(reply("VERIFIED", "x", QUOTE, open, "2026-08-20"), open).toJSONString()));
        SourceDocumentFetcher fetcher = mock(SourceDocumentFetcher.class);
        when(fetcher.fetchText(blocked)).thenReturn(null);
        when(fetcher.fetchText(open)).thenReturn(DOC);

        JSONObject verdict = verifier(codex.start(), fetcher).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), verdict.toJSONString());
        assertEquals(open, verdict.getString("sourceUrl"));
        assertEquals(2, codex.searchBodies.size());
        String retry = JSON.parseObject(codex.searchBodies.get(1)).getString("input");
        assertTrue(retry.contains("程序打不开你给的链接") && retry.contains(blocked), retry);
        assertTrue(retry.contains("港交所披露易") && retry.contains("不要用 sec.gov"), retry);
    }

    @Test
    void aSecondUnreadableLinkStillMeansTheCheckDidNotHappen() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));

        JSONObject verdict = verifier(codex.start(), (String) null).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"), verdict.toJSONString());
        assertEquals("SOURCE_FETCH_FAILED", verdict.getString("reason"));
        assertEquals(2, codex.searchBodies.size(), "one more search, not more");
    }

    @Test
    void aLookForAnotherLinkThatFindsNothingStillMeansTheCheckDidNotHappen() throws Exception {
        String blocked = "https://www.sec.gov/Archives/edgar/data/1577552/x.htm";
        FakeCodex codex = new FakeCodex(List.of(
                response(reply("VERIFIED", "x", QUOTE, blocked, "2026-08-20"), blocked).toJSONString(),
                response(reply("NOT_FOUND", "", "", "", ""), blocked).toJSONString()));

        JSONObject verdict = verifier(codex.start(), (String) null).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"), verdict.toJSONString());
        assertEquals("SOURCE_FETCH_FAILED", verdict.getString("reason"));
        assertEquals(blocked, verdict.getString("sourceUrl"));
    }

    @Test
    void aReadableFirstLinkCostsNoExtraSearch() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));

        verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(1, codex.searchBodies.size());
    }

    @Test
    void aFailedReadingMeansTheCheckDidNotHappen() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readingStatus = 502;

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"));
        assertEquals("SUPPORT_CHECK_FAILED", verdict.getString("reason"));
    }

    @Test
    void aFailingCodexApiMeansTheCheckDidNotHappen() throws Exception {
        FakeCodex codex = new FakeCodex(List.of("{\"error\":\"boom\"}"));
        codex.searchStatus = 500;

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"));
        assertEquals("CODEX_HTTP_500", verdict.getString("reason"));
        assertEquals("L-1", verdict.getString("factId"));
    }

    @Test
    void aMissingModelEntryMeansTheCheckDidNotHappen() {
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        CodexSourceVerifier verifier = new CodexSourceVerifier(registry, null, mock(SourceDocumentFetcher.class), "gpt-5.6-luna", "gpt-6.1-sol");

        JSONObject verdict = verifier.check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"));
        assertEquals("SOURCE_CHECK_MODEL_MISSING", verdict.getString("reason"));
    }

    /** Finding and opening a page is simple work for luna; deciding whether the page supports the claim is not. */
    @Test
    void lunaFindsTheSourceAndSolJudgesIt() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "一致"));

        verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals("gpt-5.6-luna", JSON.parseObject(codex.searchBodies.get(0)).getString("model"));
        assertEquals("gpt-6.1-sol", JSON.parseObject(codex.readingBodies.get(0)).getString("model"));
    }

    /** Without its judge the check cannot finish, so no search is spent on it and luna does not stand in. */
    @Test
    void aMissingReadingModelMeansNothingIsSearched() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        int port = codex.start();
        ModelEntry finder = new ModelEntry();
        finder.setModelId("gpt-5.6-luna");
        finder.setApiUrl("http://127.0.0.1:" + port + "/v1/chat/completions");
        finder.setEnabled(true);
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        when(registry.getByModelId("gpt-5.6-luna")).thenReturn(finder);
        CodexSourceVerifier verifier = new CodexSourceVerifier(registry, null, mock(SourceDocumentFetcher.class), "gpt-5.6-luna", "gpt-6.1-sol");

        JSONObject verdict = verifier.check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals("SOURCE_CHECK_MODEL_MISSING", verdict.getString("reason"));
        assertTrue(codex.searchBodies.isEmpty(), "no search without a judge");
    }

    @Test
    void theDefaultsKeepLunaForTheSearchAndSolForTheJudgement() {
        java.lang.reflect.Parameter[] parameters = CodexSourceVerifier.class.getConstructors()[0].getParameters();
        assertEquals("${AI_MEETING_SOURCE_CHECK_MODEL:gpt-5.6-luna}", parameters[3].getAnnotation(Value.class).value());
        assertEquals("${AI_MEETING_SOURCE_READ_MODEL:gpt-6.1-sol}", parameters[4].getAnnotation(Value.class).value());
    }

    // ---- acceptance 6: the old mechanical rules are gone ----

    @Test
    void aLinkMissingFromTheSearchLogIsStillCheckedAgainstTheFetchedSource() throws Exception {
        FakeCodex codex = new FakeCodex(List.of(response(reply("VERIFIED", "9月新能源汽车销量463,561辆，同比增长17%",
                "新能源汽车 本月销量 463,561", SOURCE, "2026-10-08"), "https://example.org/an-index-page").toJSONString()));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "一致"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), verdict.toJSONString());
        assertEquals(1, codex.searchBodies.size(), "no retry for a link the search log lacks");
    }

    // ---- gaps: the answer Codex found is kept only when the fetched source supports it ----

    @Test
    void aGapIsFilledWithTheAnswerWhenTheFetchedSourceSupportsIt() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "一致"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", gap());

        assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), verdict.toJSONString());
        assertEquals("比亚迪2026年9月新能源汽车销量为463,561辆", verdict.getString("statement"));
        String prompt = JSON.parseObject(codex.readingBodies.get(0)).getJSONArray("messages").toJSONString();
        assertTrue(prompt.contains("比亚迪2026年9月新能源汽车销量为463,561辆"), "the reading checks Codex's answer: " + prompt);
    }

    @Test
    void aGapAnswerTheFetchedSourceDoesNotSupportStaysAGap() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));
        codex.readings = List.of(reading("CONTRADICTED", QUOTE, "原文为463,561辆"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", gap());

        assertEquals(CodexSourceVerifier.NOT_FOUND, verdict.getString("status"), verdict.toJSONString());
        assertEquals("ANSWER_NOT_SUPPORTED", verdict.getString("reason"));
    }

    // ---- reading Codex's reply ----

    @Test
    void aSourcePublishedAfterTheMeetingDateIsNotAccepted() {
        JSONObject verdict = CodexSourceVerifier.readReply(response(reply("VERIFIED", "x", QUOTE, SOURCE, "2026-10-08"), SOURCE),
                "2026-10-01", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.NOT_FOUND, verdict.getString("status"));
        assertEquals("SOURCE_AFTER_AS_OF", verdict.getString("reason"));
    }

    @Test
    void aSourceWithoutADateIsNotAccepted() {
        JSONObject verdict = CodexSourceVerifier.readReply(response(reply("VERIFIED", "x", QUOTE, SOURCE, ""), SOURCE),
                "2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.NOT_FOUND, verdict.getString("status"));
        assertEquals("SOURCE_DATE_MISSING", verdict.getString("reason"));
    }

    @Test
    void anUnreadableReplyMeansTheCheckDidNotHappen() {
        JSONObject verdict = CodexSourceVerifier.readReply(response("抱歉，我无法完成。", SOURCE),
                "2026-10-18", claim("比亚迪2026年9月新能源汽车销量为463,561辆"));

        assertEquals(CodexSourceVerifier.UNAVAILABLE, verdict.getString("status"));
        assertEquals("CODEX_REPLY_INVALID", verdict.getString("reason"));
    }

    @Test
    void checkAsksTheResponsesEndpointWithWebSearchForOnlySourcesUpToTheMeetingDate() throws Exception {
        FakeCodex codex = new FakeCodex(codexSays("VERIFIED", SOURCE));

        verifier(codex.start(), DOC).check("2026-10-18", claim("比亚迪9月新能源车销量约48万辆"));

        assertEquals("/v1/responses", codex.paths.get(0));
        JSONObject sent = JSON.parseObject(codex.searchBodies.get(0));
        assertEquals("gpt-5.6-luna", sent.getString("model"));
        assertEquals("web_search", sent.getJSONArray("tools").getJSONObject(0).getString("type"));
        assertTrue(sent.getString("input").contains("2026-10-18"), sent.getString("input"));
        assertTrue(sent.getString("input").contains("比亚迪9月新能源车销量约48万辆"), sent.getString("input"));
    }

    @Test
    void aReplyWithoutALinkIsAskedOnceMoreWithTheReason() throws Exception {
        FakeCodex codex = new FakeCodex(List.of(
                response(reply("VERIFIED", "比亚迪2026年9月新能源汽车销量为463,561辆", QUOTE, "", "2026-10-08"), SOURCE).toJSONString(),
                response(reply("VERIFIED", "比亚迪2026年9月新能源汽车销量为463,561辆", QUOTE, SOURCE, "2026-10-08"), SOURCE).toJSONString()));
        codex.readings = List.of(reading("SUPPORTED", QUOTE, "一致"));

        JSONObject verdict = verifier(codex.start(), DOC).check("2026-10-18", gap());

        assertEquals(2, codex.searchBodies.size());
        String retry = JSON.parseObject(codex.searchBodies.get(1)).getString("input");
        assertTrue(retry.contains("【上一版不合格】"), retry);
        assertEquals(CodexSourceVerifier.VERIFIED, verdict.getString("status"), verdict.toJSONString());
    }

    // ---- helpers ----

    private CodexSourceVerifier verifier(int port, String document) {
        SourceDocumentFetcher fetcher = mock(SourceDocumentFetcher.class);
        when(fetcher.fetchText(anyString())).thenReturn(document);
        return verifier(port, fetcher);
    }

    private CodexSourceVerifier verifier(int port, SourceDocumentFetcher fetcher) {
        ModelEntry entry = new ModelEntry();
        entry.setId("406a987f");
        entry.setModelId("gpt-5.6-luna");
        entry.setApiUrl("http://127.0.0.1:" + port + "/v1/chat/completions");
        entry.setApiKey("local-key");
        entry.setApiFormat("openai");
        entry.setEnabled(true);
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        when(registry.getByModelId("gpt-5.6-luna")).thenReturn(entry);
        ModelEntry reader = new ModelEntry();
        reader.setModelId("gpt-6.1-sol");
        reader.setApiUrl(entry.getApiUrl());
        reader.setApiKey("local-key");
        reader.setEnabled(true);
        when(registry.getByModelId("gpt-6.1-sol")).thenReturn(reader);
        return new CodexSourceVerifier(registry, null, fetcher, "gpt-5.6-luna", "gpt-6.1-sol");
    }

    /**
     * A local stand-in for the Codex API: the Responses endpoint answers with the search replies in turn (the last
     * one repeats), chat completions with the readings of the fetched source.
     */
    private final class FakeCodex {
        private final List<String> searchReplies;
        private List<String> readings = List.of(reading("SUPPORTED", QUOTE, "一致"));
        private int searchStatus = 200;
        private int readingStatus = 200;
        private final List<String> paths = new java.util.ArrayList<>();
        private final List<String> searchBodies = new java.util.ArrayList<>();
        private final List<String> readingBodies = new java.util.ArrayList<>();

        private FakeCodex(List<String> searchReplies) {
            this.searchReplies = searchReplies;
        }

        private int start() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                paths.add(path);
                boolean search = path.endsWith("/responses");
                List<String> bodies = search ? searchBodies : readingBodies;
                List<String> replies = search ? searchReplies : readings;
                bodies.add(body);
                byte[] bytes = replies.get(Math.min(bodies.size(), replies.size()) - 1).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(search ? searchStatus : readingStatus, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return server.getAddress().getPort();
        }
    }

    private static List<String> codexSays(String status, String url) {
        return List.of(response(reply(status, "比亚迪2026年9月新能源汽车销量为463,561辆", QUOTE, url, "2026-10-08"), SOURCE).toJSONString());
    }

    private static String reading(String verdict, String quote, String explanation) {
        JSONObject content = new JSONObject(true);
        content.put("verdict", verdict);
        content.put("quote", quote);
        content.put("explanation", explanation);
        return chat(content.toJSONString());
    }

    private static String chat(String content) {
        JSONObject message = new JSONObject(true);
        message.put("role", "assistant");
        message.put("content", content);
        JSONObject choice = new JSONObject(true);
        choice.put("message", message);
        JSONObject body = new JSONObject(true);
        body.put("choices", List.of(choice));
        return body.toJSONString();
    }

    private static JSONObject claim(String statement) {
        JSONObject fact = new JSONObject(true);
        fact.put("id", "L-1");
        fact.put("tier", "L");
        fact.put("question", "比亚迪2026年9月新能源汽车销量为多少辆？");
        fact.put("statement", statement);
        fact.put("source", "https://example.org/candidate");
        return fact;
    }

    private static JSONObject gap() {
        JSONObject fact = new JSONObject(true);
        fact.put("id", "G-1");
        fact.put("tier", "G");
        fact.put("question", "比亚迪2026年9月新能源汽车销量为多少辆？");
        fact.put("reason", "N8N_REVIEW_UNVERIFIED");
        return fact;
    }

    private static String reply(String status, String statement, String quote, String url, String publishedAt) {
        JSONObject reply = new JSONObject(true);
        reply.put("status", status);
        reply.put("statement", statement);
        reply.put("quote", quote);
        reply.put("sourceUrl", url);
        reply.put("publishedAt", publishedAt);
        return reply.toJSONString();
    }

    /** A Responses API body: one web search call, then the message whose citation link is the cited source. */
    private static JSONObject response(String text, String citedUrl) {
        JSONObject search = new JSONObject(true);
        search.put("type", "web_search_call");
        search.put("action", JSON.parseObject("{\"type\":\"search\",\"query\":\"比亚迪 2026年9月 销量\"}"));
        JSONObject citation = new JSONObject(true);
        citation.put("type", "url_citation");
        citation.put("url", citedUrl + "?utm_source=openai");
        JSONObject content = new JSONObject(true);
        content.put("type", "output_text");
        content.put("text", text);
        content.put("annotations", List.of(citation));
        JSONObject message = new JSONObject(true);
        message.put("type", "message");
        message.put("content", List.of(content));
        JSONArray output = new JSONArray();
        output.add(search);
        output.add(message);
        JSONObject response = new JSONObject(true);
        response.put("output", output);
        response.put("usage", JSON.parseObject("{\"input_tokens\":15186,\"output_tokens\":548}"));
        return response;
    }
}
