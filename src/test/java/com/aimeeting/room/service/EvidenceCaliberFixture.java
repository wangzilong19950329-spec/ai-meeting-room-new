package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Reuses answer/components/quotes; caliber describes the fact and each quoted number separately. */
final class EvidenceCaliberFixture implements AutoCloseable {
    static final String AS_OF = "2026-12-01";
    static final String PERIOD = "2026-07-01至2026-09-30";
    static final String WINDOW = "2026-08-31至2026-11-30";
    static final String GROUP = "阿里巴巴集团";
    static final JSONObject DATA = readFixture("/fixtures/evidence-caliber-audit-103.json");
    static final JSONObject CLOUD_RECORDS = readFixture("/fixtures/evidence-review-cloud-104.json");
    final List<JSONObject> calls = new CopyOnWriteArrayList<>();
    final ApiEvidenceSearch search;
    final MeetingReviewedEvidenceService reviewed;
    private final HttpServer server;
    private JSONObject a;
    private JSONObject b;
    private JSONObject review;
    private String rawReview;
    private int reviewStatus = 200;

    EvidenceCaliberFixture() throws IOException {
        this("gpt");
    }

    EvidenceCaliberFixture(String engine) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        for (String side : List.of("a", "b", "search")) {
            ModelEntry entry = new ModelEntry();
            entry.setModelId("a".equals(side) ? "claude-sonnet-fixture" : "gpt-" + side + "-fixture");
            entry.setEnabled(true);
            entry.setApiFormat("openai");
            entry.setApiUrl(base() + "/" + side + "/v1/chat/completions");
            entry.setApiKey("local-fixture-key");
            when(registry.getByModelId(side)).thenReturn(entry);
        }
        search = new ApiEvidenceSearch(registry, "gpt".equals(engine) ? "http://127.0.0.1:1" : base(),
                "search", "a", "", "b", "");
        ReflectionTestUtils.setField(search, "engine", engine);
        ReflectionTestUtils.setField(search, "searchModel", "search");
        ReflectionTestUtils.setField(search, "fetcher", new SourceDocumentFetcher());
        // Test verification independently of the unrelated company rollout hold.
        ReflectionTestUtils.setField(search, "holdCompany", false);
        reviewed = new MeetingReviewedEvidenceService(true, "http://127.0.0.1:1/unused", "");
        ReflectionTestUtils.setField(reviewed, "provider", "api");
        ReflectionTestUtils.setField(reviewed, "apiSearch", search);
        review = obj("verdict", "UNSURE", "reason", "原文不足以确认", "answer", null);
    }

    static JSONObject obj(Object... pairs) {
        JSONObject json = new JSONObject(true);
        for (int i = 0; i < pairs.length; i += 2) json.put((String) pairs[i], pairs[i + 1]);
        return json;
    }

    static JSONObject caliber(String metric, String unit, String currency, String scope, String period) {
        return obj("metric", metric, "unit", unit, "currency", currency, "scope", scope, "period", period);
    }

    static JSONObject question(String text, JSONObject caliber) {
        return obj("question", text, "caliber", caliber);
    }

    // The existing search boundary takes text; the complete contract travels with it.
    static String request(JSONObject question) {
        return question.getString("question") + "\n【口径】" + question.getJSONObject("caliber").toJSONString();
    }

    static JSONObject buybackQuestion() {
        return question("【最新】【公司】截至2026-11-30，9月季度股份回购金额和股数是多少？",
                caliber("股份回购", "亿美元", "USD", GROUP, PERIOD));
    }

    static JSONObject yieldQuestion(boolean china) {
        JSONObject caliber = caliber("十年期国债收益率", "基点", "不适用", china ? "中国国债" : "美国国债", WINDOW);
        caliber.put("sameSeries", true);
        caliber.put(china ? "instrument" : "series", china ? "26附息国债10" : "Treasury CMT");
        return question("【区间】【市场】2026-08-31至2026-11-30，" + (china ? "中国" : "美国") + "十年期国债收益率变化多少基点？", caliber);
    }

    static JSONObject number(String label, String value, JSONObject caliber, String quote) {
        return obj("label", label, "value", value, "date", caliber.getString("period"),
                "page", "P1", "quote", quote, "caliber", caliber);
    }

    static JSONObject extraction(String value, String unit, String statement, JSONObject caliber,
                                 String operation, JSONObject... numbers) {
        JSONArray quotes = new JSONArray();
        for (JSONObject number : numbers) quotes.add(obj("page", "P1", "text", number.getString("quote")));
        return obj("answer", obj("value", value, "unit", unit, "period", caliber.getString("period"),
                        "statement", statement, "caliber", caliber),
                "quotes", quotes, "components", new JSONArray(List.of(numbers)), "operation", operation);
    }

    static JSONObject yieldAnswer(boolean china, boolean mixed) {
        JSONObject contract = yieldQuestion(china).getJSONObject("caliber");
        JSONObject start = JSON.parseObject(contract.toJSONString());
        start.put("period", "2026-08-31");
        start.put("unit", "%");
        JSONObject end = JSON.parseObject(contract.toJSONString());
        end.put("period", "2026-11-30");
        end.put("unit", "%");
        if (mixed) end.put(china ? "instrument" : "series", china ? "26附息国债16" : "OTC场外报价");
        String last = china ? "1.5925" : mixed ? "4.98" : "4.93";
        String value = china ? "-9.75" : mixed ? "23" : "18";
        JSONObject result = extraction(value, "基点", (china ? "中国" : "美国") + "十年期国债收益率变化" + value + "基点",
                contract, "difference_bp",
                number("期初收益率", china ? "1.69" : "4.75", start, quote(china ? "cnStart" : "usStart")),
                number("期末收益率", last, end, quote(china ? "cnEnd" : mixed ? "usOtcEnd" : "usCmtEnd")));
        return result;
    }

    static JSONObject amount(String value, String unit, String metric, String scope, String period, String quote) {
        JSONObject caliber = caliber(metric, unit, "USD", scope, period);
        return extraction(value, unit, scope + metric + value + unit, caliber, "none",
                number(metric, value, caliber, quote));
    }

    static JSONObject buyback(boolean mixed) {
        JSONObject contract = buybackQuestion().getJSONObject("caliber");
        JSONObject shares = number("回购股数", "1795", caliber("股份回购", "万股", "不适用", GROUP, PERIOD), quote("buyback"));
        JSONObject dollars = number("回购金额", "2.21", contract, quote("buyback"));
        JSONObject cash = number("回购金额折合人民币", "18.36",
                caliber("现金流量表回购支出", "亿元人民币", "CNY", GROUP, PERIOD), quote("cashFlow"));
        return extraction("2.21", "亿美元", "回购1,795万股，2.21亿美元" + (mixed ? "，约合人民币18.36亿元" : ""),
                contract, "none", mixed ? new JSONObject[]{shares, dollars, cash} : new JSONObject[]{shares, dollars});
    }

    static String quote(String key) { return DATA.getJSONObject("quotes").getString(key); }

    void answers(JSONObject first, JSONObject second) { a = first; b = second; }
    void review(JSONObject answer) { review = answer; }
    void reviewText(String text) { rawReview = text; }
    void reviewStatus(int status) { reviewStatus = status; }

    void confirm(JSONObject answer) {
        JSONObject confirmed = JSON.parseObject(answer.toJSONString());
        confirmed.put("verdict", "CONFIRM");
        confirmed.put("reason", "逐项检查原文，数值和含义均回答问题");
        review(confirmed);
    }

    long reviews() { return calls.stream().filter(call -> "review".equals(call.getString("phase"))).count(); }

    String pageUrl(String side) { return base() + "/pages/" + side; }

    JSONObject packet(JSONObject question) {
        return reviewed.search("meeting-caliber", request(question), AS_OF, 10_000).packet;
    }

    String prompt(String side, String phase) {
        return calls.stream().filter(call -> side.equals(call.getString("side")) && phase.equals(call.getString("phase")))
                .map(call -> call.getString("prompt")).findFirst().orElseThrow(() -> new AssertionError("No " + side + " " + phase + " prompt"));
    }

    private String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.startsWith("/pages/")) {
            // Source text is fixed independently of model replies, including the counterfactual controls.
            StringBuilder text = new StringBuilder();
            for (Object quote : DATA.getJSONObject("quotes").values()) text.append(quote).append('\n');
            send(exchange, "text/html", "<html><body><pre>" + text + "</pre><p>"
                    + "本地审计复现材料，仅用于测试引文、数字及其口径。".repeat(20) + "</p></body></html>");
            return;
        }
        JSONObject body = JSON.parseObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (path.equals("/v1/tools/search")) {
            send(exchange, "application/json", "{\"results\":[]}");
        } else if (path.endsWith("/responses")) {
            String side = body.toJSONString().contains("caliber-side-a") ? "a" : "b";
            String result = obj("results", List.of(obj("url", base() + "/pages/" + side,
                    "title", "审计复现原文", "date", "2026-11-30"))).toJSONString();
            send(exchange, "application/json", obj("output", List.of(obj("type", "message", "role", "assistant",
                    "content", List.of(obj("type", "output_text", "text", result))))).toJSONString());
        } else if (path.endsWith("/chat/completions")) {
            String side = path.startsWith("/a/") ? "a" : "b";
            String prompt = body.getJSONArray("messages").getJSONObject(0).getString("content");
            String phase = prompt.contains("写 1–3 条搜索词") ? "plan"
                    : prompt.contains("用来找一手来源或更新的一期") ? "review_plan"
                    : prompt.contains("逐项检查") ? "review" : "extract";
            calls.add(obj("side", side, "phase", phase, "prompt", prompt));
            if ("review".equals(phase) && reviewStatus != 200) {
                exchange.sendResponseHeaders(reviewStatus, -1);
                exchange.close();
                return;
            }
            JSONObject reply = "plan".equals(phase) ? obj("queries", List.of("caliber-side-" + side))
                    : "review_plan".equals(phase) ? obj("queries", List.of())
                    : "review".equals(phase) ? review : "a".equals(side) ? a : b;
            String content = "review".equals(phase) && rawReview != null ? rawReview : reply.toJSONString();
            send(exchange, "application/json", obj("choices", List.of(obj("message", obj("content", content)))).toJSONString());
        } else {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        }
    }

    private static void send(HttpExchange exchange, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    private static JSONObject readFixture(String path) {
        try (InputStream input = EvidenceCaliberFixture.class.getResourceAsStream(path)) {
            if (input == null) throw new AssertionError("Missing audit fixture");
            return JSON.parseObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException failure) { throw new AssertionError(failure); }
    }

    @Override public void close() { server.stop(0); }
}
