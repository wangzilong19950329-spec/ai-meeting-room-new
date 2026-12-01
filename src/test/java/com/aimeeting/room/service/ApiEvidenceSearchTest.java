package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiEvidenceSearchTest {
    private static final String QUESTION = "【当日】【市场】截至2026-10-23收盘，美元指数（DXY）收盘水平是多少？";
    private static final String ASOF = "2026-10-25";
    private static final String PAGE = "https://news.example/dxy";
    private static final String LATE = "https://news.example/late";
    private static final String PAGE_TEXT = "# 美元指数23日上涨\n\n新华社纽约10月23日电 美元指数23日上涨。衡量美元对六种主要货币的美元指数"
            + "当天上涨0\\.2%，在汇市尾市收于101\\.811。\n\n另据报道，美元指数23日尾盘报98\\.0。";
    private static final String QUOTE = "美元指数23日上涨。衡量美元对六种主要货币的美元指数当天上涨0.2%，在汇市尾市收于101.811。";
    /** A second page with the same figure, so two models can quote it from different sources. */
    private static final String WIRE = "https://wire.example/dxy";
    private static final String WIRE_TEXT = "# 纽约汇市\n\n纽约汇市10月23日尾盘，美元指数收于101.811。";
    private static final String WIRE_QUOTE = "纽约汇市10月23日尾盘，美元指数收于101.811。";

    private final FakeApi api = new FakeApi();

    @AfterEach
    void stop() {
        api.client.connectionPool().evictAll();
    }

    private static String plan() {
        return "{\"queries\":[\"美元指数 10月23日 收盘\"]}";
    }

    /** A model that plans, extracts, and when asked to review another model's claim, gives {@code review}. */
    private static Function<String, String> model(String extraction, String review) {
        return prompt -> {
            if (prompt.contains("写 1–3 条搜索词")) return plan();
            if (prompt.contains("用来找一手来源或更新的一期")) return "{\"queries\":[]}";
            if (prompt.contains("逐项检查")) return review;
            return extraction;
        };
    }

    private static String review(String verdict, String reason, String value, String quote) {
        return review(verdict, reason, value, quote, "P1");
    }

    private static String review(String verdict, String reason, String value, String quote, String page) {
        JSONObject reply = value == null ? new JSONObject(true) : JSON.parseObject(answer(value, quote, page));
        if (value == null) reply.put("answer", null);
        reply.put("verdict", verdict);
        reply.put("reason", reason);
        return reply.toJSONString();
    }

    private static String answer(String value, String quote) {
        return answer(value, quote, "P1");
    }

    private static String answer(String value, String quote, String page) {
        JSONObject extraction = new JSONObject(true);
        JSONObject answer = new JSONObject(true);
        answer.put("value", value);
        answer.put("unit", "点");
        answer.put("period", "2026-10-23");
        answer.put("statement", "10月23日美元指数收于" + value);
        extraction.put("answer", answer);
        JSONObject cited = new JSONObject(true);
        cited.put("page", page);
        cited.put("text", quote);
        extraction.put("quotes", List.of(cited));
        extraction.put("components", List.of());
        extraction.put("operation", "none");
        return extraction.toJSONString();
    }

    private ApiEvidenceSearch search() {
        ModelEntry deepseek = entry("b6465a2d", "deepseek-v4-pro", "ds-key");
        ModelEntry luna = entry("406a987f", "gpt-5.6-luna", "luna-key");
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        when(registry.getByModelId("deepseek-v4-pro")).thenReturn(deepseek);
        when(registry.getByModelId("gpt-5.6-luna")).thenReturn(luna);
        ApiEvidenceSearch search = new ApiEvidenceSearch(registry, api.base(), "deepseek-v4-pro",
                "deepseek-v4-pro", "deepseek-flash", "gpt-5.6-luna", "");
        ReflectionTestUtils.setField(search, "client", api.client);
        return search;
    }

    private ModelEntry entry(String id, String model, String key) {
        ModelEntry entry = new ModelEntry();
        entry.setId(id);
        entry.setModelId(model);
        entry.setApiUrl(api.base() + "/v1/chat/completions");
        entry.setApiKey(key);
        entry.setApiFormat("openai");
        entry.setEnabled(true);
        return entry;
    }

    /** Side B writes queries, answers from pages and reviews the other side, which takes judgment: sol, not luna. */
    @Test
    void theGptSideDefaultsToSol() {
        org.springframework.beans.factory.annotation.Value side = ApiEvidenceSearch.class.getConstructors()[0].getParameters()[5]
                .getAnnotation(org.springframework.beans.factory.annotation.Value.class);
        assertEquals("${AI_MEETING_API_SEARCH_SIDE_B:gpt-6.1-sol}", side.value());
    }

    @Test
    void twoModelsQuotingTheSameFigureFromTheirOwnPagesNeedReviewAndEveryRequestIsSummarised() {
        api.replies.put("deepseek-flash", model(answer("101.811", QUOTE), null));
        api.replies.put("gpt-5.6-luna", model(answer("101.811", WIRE_QUOTE, "P2"),
                review("CONFIRM", "原文支持同一天的收盘数值", "101.811", QUOTE)));

        JSONObject packet = search().search("meeting-a", QUESTION, ASOF, 60_000);

        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        JSONObject review = packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("B").getJSONObject("review");
        assertTrue(review != null, "different pages require an audited review");
        assertEquals("CONFIRM", review.getString("verdict"));
        assertTrue(api.prompts.get("gpt-5.6-luna").stream().anyMatch(prompt -> prompt.contains("逐项检查")),
                "agreement from two different pages still needs review");
        assertTrue(api.prompts.get("gpt-5.6-luna").stream().anyMatch(prompt -> prompt.contains("起止日期")),
                "the answer gives the span its figure covers");
        MeetingReviewedEvidenceService.ReviewedEvidence accepted =
                MeetingReviewedEvidenceService.acceptPacket(packet, "meeting-a", QUESTION);
        assertEquals("api-two-model-reviewed", accepted.results.get(0).provider);
        assertEquals(PAGE, accepted.results.get(0).url);
        assertTrue(api.queries.stream().allMatch(query -> query.endsWith(" before:" + ASOF)), api.queries.toString());
        assertTrue(api.fetched.contains(PAGE));
        assertFalse(api.fetched.contains(LATE), "a page published after the as-of date is never read");
        assertTrue(api.toolKeys.stream().allMatch("Bearer ds-key"::equals), api.toolKeys.toString());
        assertTrue(api.models.contains("deepseek-flash") && api.models.contains("gpt-5.6-luna"), api.models.toString());

        JSONObject audit = packet.getJSONObject("audit");
        assertEquals("deepseek-flash", audit.getJSONObject("sides").getJSONObject("A").getString("model"));
        JSONArray requests = audit.getJSONArray("requests");
        JSONObject searchRequest = first(requests, "search");
        assertTrue(searchRequest.getString("query").endsWith(" before:" + ASOF));
        assertEquals("美元指数23日上涨", searchRequest.getJSONArray("results").getJSONObject(0).getString("title"));
        assertTrue(first(requests, "fetch").getIntValue("chars") > 0);
        assertEquals(100, first(requests, "extract").getIntValue("promptTokens"));
    }

    @Test
    void oneCheckedQuoteStaysALeadButDifferingCheckedFiguresStillReachReview() {
        String madeUp = answer("101.811", "美元指数当天收于101.811点");
        api.replies.put("deepseek-flash", model(answer("101.811", QUOTE), null));
        api.replies.put("gpt-5.6-luna", model(madeUp, review("UNSURE", "看不出是不是收盘价", null, null)));

        JSONObject packet = search().search("meeting-a", QUESTION, ASOF, 60_000);

        assertEquals("UNVERIFIED", packet.getString("status"), packet.toJSONString());
        JSONArray leads = packet.getJSONArray("provisionalClaims");
        assertEquals(1, leads.size());
        String limitation = leads.getJSONObject(0).getString("limitation");
        assertTrue(limitation.contains("另一个模型") && limitation.contains("看不出是不是收盘价"), leads.toJSONString());
        assertEquals("api-single-model-provisional", MeetingReviewedEvidenceService.acceptPacket(packet,
                "meeting-a", QUESTION).results.get(0).provider);

        api.prompts.clear();
        api.replies.put("gpt-5.6-luna", model(answer("98.0", "美元指数23日尾盘报98.0"),
                review("CONFIRM", "复核原文支持101.811", "101.811", QUOTE)));
        JSONObject conflict = search().search("meeting-a", QUESTION, ASOF, 60_000);

        assertEquals("CROSS_CHECKED", conflict.getString("status"), conflict.toJSONString());
        assertEquals("101.811", conflict.getJSONArray("claims").getJSONObject(0).getString("value"));
        assertTrue(conflict.getJSONArray("provisionalClaims").isEmpty());
        String prompt = api.prompts.get("gpt-5.6-luna").stream().filter(p -> p.contains("逐项检查")).findFirst().orElseThrow();
        assertTrue(prompt.contains("98.0"), "review must see the other side's answer");
        assertEquals(Boolean.FALSE, conflict.getJSONObject("audit").getBoolean("numericAgreement"));
        assertEquals("api-two-model-reviewed", MeetingReviewedEvidenceService.acceptPacket(conflict,
                "meeting-a", QUESTION).results.get(0).provider);
    }

    @Test
    void anEmptyBalanceAFailedModelAndAMissingModelAreReportedNotTurnedIntoGaps() {
        api.replies.put("deepseek-flash", model(answer("101.811", QUOTE), null));
        api.replies.put("gpt-5.6-luna", model(answer("101.811", QUOTE), null));
        api.searchStatus = 402;
        assertEquals(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED, assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> search().search("meeting-a", QUESTION, ASOF, 60_000)).getMessage());

        api.searchStatus = 200;
        api.chatStatus.put("gpt-5.6-luna", 500);
        assertEquals("API_OUTCOME_UNKNOWN", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> search().search("meeting-a", QUESTION, ASOF, 60_000)).getMessage());

        ModelRegistryStore empty = mock(ModelRegistryStore.class);
        assertEquals("API_SEARCH_MODEL_MISSING", assertThrows(MeetingReviewedEvidenceService.EvidenceRejected.class,
                () -> new ApiEvidenceSearch(empty, api.base(), "deepseek-v4-pro", "deepseek-v4-pro", "",
                        "gpt-5.6-luna", "").search("meeting-a", QUESTION, ASOF, 60_000)).getMessage());
    }

    @Test
    void aCompanyFigureBothModelsAgreeOnIsHeldAsALeadUntilTheTrialEnds() {
        api.replies.put("deepseek-flash", model(answer("101.811", QUOTE), null));
        api.replies.put("gpt-5.6-luna", model(answer("101.811", WIRE_QUOTE, "P2"),
                review("CONFIRM", "原文支持同一天的收盘数值", "101.811", QUOTE)));
        String company = "【当日】【公司】截至2026-10-23收盘，美元指数（DXY）收盘水平是多少？";

        JSONObject held = search().search("meeting-a", company, ASOF, 60_000);

        assertEquals("UNVERIFIED", held.getString("status"), held.toJSONString());
        JSONObject lead = held.getJSONArray("provisionalClaims").getJSONObject(0);
        assertEquals("TWO_MODEL_HELD", lead.getString("reviewMethod"));
        assertTrue(lead.getString("limitation").contains("验证期"), lead.toJSONString());
        assertEquals("api-two-model-held", MeetingReviewedEvidenceService.acceptPacket(held, "meeting-a", company)
                .results.get(0).provider);
        String untagged = "截至2026-10-23收盘，美元指数（DXY）收盘水平是多少？";
        assertEquals("UNVERIFIED", search().search("meeting-a", untagged, ASOF, 60_000).getString("status"),
                "a question that names no category is held like a company one");

        ApiEvidenceSearch trialOver = search();
        org.springframework.test.util.ReflectionTestUtils.setField(trialOver, "holdCompany", false);
        assertEquals("CROSS_CHECKED", trialOver.search("meeting-a", company, ASOF, 60_000).getString("status"));
    }

    @Test
    void twoModelsQuotingOnePageAreOneSourceAndMakeAFactOnlyThroughAReviewThatSearchesAgain() {
        api.replies.put("deepseek-flash", model(answer("101.811", QUOTE), null));
        api.replies.put("gpt-5.6-luna", model(answer("101.811", QUOTE),
                review("CONFIRM", "收盘价，日期一致，没有更新的数据", "101.811", WIRE_QUOTE, "P2")));

        JSONObject confirmed = search().search("meeting-a", QUESTION, ASOF, 60_000);

        assertEquals("CROSS_CHECKED", confirmed.getString("status"), confirmed.toJSONString());
        assertEquals("SHARED_PAGE_REVIEWED", confirmed.getJSONArray("claims").getJSONObject(0).getString("agreement"));
        String reviewPrompt = api.prompts.get("gpt-5.6-luna").stream().filter(p -> p.contains("逐项检查")).findFirst().orElseThrow();
        assertTrue(reviewPrompt.contains(WIRE), "the review searched beyond the shared page: " + reviewPrompt);
        assertEquals("api-two-model-reviewed", MeetingReviewedEvidenceService.acceptPacket(confirmed,
                "meeting-a", QUESTION).results.get(0).provider);

        api.replies.put("gpt-5.6-luna", model(answer("101.811", QUOTE), review("UNSURE", "看不出有没有更新的一期", null, null)));
        JSONObject unsure = search().search("meeting-a", QUESTION, ASOF, 60_000);
        assertEquals("UNVERIFIED", unsure.getString("status"), unsure.toJSONString());
        JSONArray lead = unsure.getJSONArray("provisionalClaims");
        assertEquals(1, lead.size(), lead.toJSONString());
        assertTrue(lead.getJSONObject(0).getString("limitation").contains("同一页面")
                && lead.getJSONObject(0).getString("limitation").contains("看不出有没有更新的一期"), lead.toJSONString());

        api.replies.put("gpt-5.6-luna", model(answer("101.811", QUOTE), review("CONTRADICT", "有更新的一期", "98.0", "美元指数23日尾盘报98.0")));
        JSONArray two = search().search("meeting-a", QUESTION, ASOF, 60_000).getJSONArray("provisionalClaims");
        assertEquals(2, two.size(), two.toJSONString());
        assertTrue(two.getJSONObject(0).getString("limitation").contains("复核"), two.toJSONString());
    }

    @Test
    void theOtherModelReviewsALoneCheckedFigureAndOnlyItsOwnCheckedQuoteMakesItAFact() {
        String madeUp = answer("101.811", "美元指数当天收于101.811点");
        api.replies.put("deepseek-flash", model(answer("101.811", QUOTE), null));
        api.replies.put("gpt-5.6-luna", model(madeUp, review("CONFIRM", "收盘价，日期一致", "101.811", QUOTE)));

        JSONObject confirmed = search().search("meeting-a", QUESTION, ASOF, 60_000);

        assertEquals("CROSS_CHECKED", confirmed.getString("status"), confirmed.toJSONString());
        JSONObject fact = confirmed.getJSONArray("claims").getJSONObject(0);
        assertEquals("DIRECTED_REVIEW", fact.getString("agreement"));
        assertEquals("api-two-model-reviewed", MeetingReviewedEvidenceService.acceptPacket(confirmed,
                "meeting-a", QUESTION).results.get(0).provider);
        String reviewPrompt = api.prompts.get("gpt-5.6-luna").stream().filter(p -> p.contains("逐项检查")).findFirst().orElseThrow();
        assertTrue(reviewPrompt.contains("收盘") && reviewPrompt.contains("101.811") && reviewPrompt.contains(PAGE), reviewPrompt);
        assertTrue(first(confirmed.getJSONObject("audit").getJSONArray("requests"), "review").getString("model")
                .equals("gpt-5.6-luna"));

        api.replies.put("gpt-5.6-luna", model(madeUp, review("CONFIRM", "一致", "101.811", "美元指数当天收于101.811点")));
        assertEquals("UNVERIFIED", search().search("meeting-a", QUESTION, ASOF, 60_000).getString("status"),
                "a confirmation whose own quote fails the program check confirms nothing");

        api.replies.put("gpt-5.6-luna", model(madeUp, review("CONTRADICT", "这是盘中报价，不是收盘价", "98.0", "美元指数23日尾盘报98.0")));
        JSONObject contradicted = search().search("meeting-a", QUESTION, ASOF, 60_000);
        JSONArray two = contradicted.getJSONArray("provisionalClaims");
        assertEquals(2, two.size(), contradicted.toJSONString());
        assertTrue(two.getJSONObject(0).getString("limitation").contains("复核"), two.toJSONString());

        api.replies.put("gpt-5.6-luna", model(madeUp, review("CONTRADICT", "这是盘中报价，不是收盘价", null, null)));
        JSONArray objected = search().search("meeting-a", QUESTION, ASOF, 60_000).getJSONArray("provisionalClaims");
        assertEquals(1, objected.size());
        assertTrue(objected.getJSONObject(0).getString("limitation").contains("盘中报价"), objected.toJSONString());
    }

    @Test
    void storedAnswersReplayThroughTheCheckAndTheReviewWithoutSearchingAgain() {
        api.replies.put("gpt-5.6-luna", model(null, review("CONFIRM", "收盘价，日期一致", "101.811", QUOTE)));
        List<SourceQuoteCheck.Page> pages = List.of(new SourceQuoteCheck.Page("P1", PAGE, "2026-10-24", PAGE_TEXT));

        JSONObject packet = search().replay("meeting-a", QUESTION, ASOF,
                JSON.parseObject(answer("101.811", QUOTE)), pages,
                JSON.parseObject(answer("101.811", "美元指数当天收于101.811点")), pages, 60_000);

        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        assertEquals("DIRECTED_REVIEW", packet.getJSONArray("claims").getJSONObject(0).getString("agreement"));
        assertTrue(api.queries.isEmpty() && api.fetched.isEmpty(), "a replay reads the stored pages only");
        assertEquals("FAILED", packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("B").getString("status"));
    }

    private static JSONObject first(JSONArray requests, String kind) {
        for (int i = 0; i < requests.size(); i++) {
            if (kind.equals(requests.getJSONObject(i).getString("kind"))) return requests.getJSONObject(i);
        }
        throw new AssertionError("no " + kind + " request in " + requests.toJSONString());
    }

    /** In-process responses for search, fetch and both models keep the tests offline. */
    private static final class FakeApi {
        private final OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> handle(chain.request())).build();
        private final Map<String, Function<String, String>> replies = new HashMap<>();
        private final Map<String, Integer> chatStatus = new HashMap<>();
        private int searchStatus = 200;
        private final List<String> queries = new ArrayList<>();
        private final List<String> fetched = new ArrayList<>();
        private final List<String> toolKeys = new ArrayList<>();
        private final List<String> models = new ArrayList<>();
        private final Map<String, List<String>> prompts = new HashMap<>();

        private Response handle(Request request) throws IOException {
            if (!"127.0.0.1".equals(request.url().host())) throw new AssertionError("Unexpected fixture host");
            String path = request.url().encodedPath();
            if ("/v1/tools/search".equals(path)) {
                JSONObject body = EvidenceHttpFixture.body(request);
                synchronized (this) {
                    queries.add(body.getString("query"));
                    toolKeys.add(request.header("Authorization"));
                }
                if (searchStatus != 200) {
                    return EvidenceHttpFixture.reply(request, searchStatus, "application/json", "{\"error\":{\"message\":\"Insufficient Balance\"}}");
                }
                return EvidenceHttpFixture.reply(request, 200, "application/json", "{\"results\":["
                        + "{\"title\":\"美元指数23日上涨\",\"url\":\"" + PAGE + "\",\"date\":\"2026-10-23T16:00:00+00:00\","
                        + "\"rerank_score\":2.5,\"authority\":3},"
                        + "{\"title\":\"后来的报道\",\"url\":\"" + LATE + "\",\"date\":\"2026-10-26T16:00:00+00:00\","
                        + "\"rerank_score\":2.9,\"authority\":3},"
                        + "{\"title\":\"纽约汇市\",\"url\":\"" + WIRE + "\",\"date\":\"2026-10-23T16:00:00+00:00\","
                        + "\"rerank_score\":2.0,\"authority\":3}]}");
            } else if ("/v1/tools/fetch".equals(path)) {
                JSONObject body = EvidenceHttpFixture.body(request);
                synchronized (this) {
                    fetched.add(body.getString("url"));
                    toolKeys.add(request.header("Authorization"));
                }
                if (!PAGE.equals(body.getString("url")) && !WIRE.equals(body.getString("url"))) {
                    return EvidenceHttpFixture.reply(request, 404, "application/json", "{}");
                }
                JSONObject page = new JSONObject(true);
                page.put("title", "美元指数23日上涨");
                page.put("content", PAGE.equals(body.getString("url")) ? PAGE_TEXT : WIRE_TEXT);
                return EvidenceHttpFixture.reply(request, 200, "application/json", page.toJSONString());
            } else if ("/v1/chat/completions".equals(path)) {
                JSONObject body = EvidenceHttpFixture.body(request);
                String model = body.getString("model");
                synchronized (this) {
                    models.add(model);
                }
                int status = chatStatus.getOrDefault(model, 200);
                if (status != 200) {
                    return EvidenceHttpFixture.reply(request, status, "application/json", "{}");
                }
                String prompt = body.getJSONArray("messages").getJSONObject(0).getString("content");
                synchronized (this) {
                    prompts.computeIfAbsent(model, key -> new ArrayList<>()).add(prompt);
                }
                JSONObject reply = JSON.parseObject("{\"choices\":[{\"message\":{}}],"
                        + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20}}");
                reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                        .put("content", replies.get(model).apply(prompt));
                return EvidenceHttpFixture.reply(request, 200, "application/json", reply.toJSONString());
            }
            throw new AssertionError("Unexpected fixture path: " + path);
        }

        private String base() { return "http://127.0.0.1:18081"; }
    }
}
