package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Local registry and HTTP boundaries for the side-configuration contract. */
final class ApiEvidenceSearchConfigurationFixture implements AutoCloseable {
    static final String QUESTION = "【当日】【市场】截至2026-10-23收盘，美元指数（DXY）收盘水平是多少？";
    static final String AS_OF = "2026-10-25";
    static final String ASTRA = "gpt-6-astra";
    static final String SOL = "gpt-6.1-sol";
    static final String SONNET = "claude-sonnet-5-5";
    static final String QUOTE_A = "2026-10-23 DXY closed at 101.811 points.";
    static final String QUOTE_B = "DXY closing level on 2026-10-23 was 101.811 points.";
    private static final String QUERY_A = "DXY closing bulletin A";
    private static final String QUERY_B = "DXY closing bulletin B";

    final Map<String, ModelEntry> entries = new ConcurrentHashMap<>();
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> pages = new CopyOnWriteArrayList<>();
    final List<String> chatModels = new CopyOnWriteArrayList<>();
    final AtomicInteger searches = new AtomicInteger();
    final AtomicInteger webhooks = new AtomicInteger();
    private final HttpServer server;

    ApiEvidenceSearchConfigurationFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        put("side-a-id", SONNET, "a");
        put("side-b-id", SOL, "b");
        put("search-id", "gpt-search-fixture", "search");
    }

    String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    String page(boolean a) { return base() + (a ? "/pages/a" : "/pages/b"); }

    void put(String id, String model, String endpoint) {
        ModelEntry entry = new ModelEntry();
        entry.setId(id);
        entry.setModelId(model);
        entry.setEnabled(true);
        entry.setApiFormat("openai");
        entry.setApiUrl(base() + "/" + endpoint + "/v1/chat/completions");
        entry.setApiKey("local-fixture-key");
        entries.put(id, entry);
    }

    ModelEntry resolve(String selector) {
        ModelEntry byId = entries.get(selector);
        return byId != null ? byId : entries.values().stream()
                .filter(entry -> entry.getModelId().equals(selector)).findFirst().orElse(null);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.add(path);
        if (path.startsWith("/pages/")) {
            pages.add(path);
            String quote = path.endsWith("/a") ? QUOTE_A : QUOTE_B;
            send(exchange, "text/html", "<html><body><p>" + quote + "</p><p>"
                    + "This market bulletin records the final closing level for that trading session. ".repeat(5)
                    + "</p></body></html>");
            return;
        }
        JSONObject body = JSON.parseObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (path.endsWith("/responses")) {
            searches.incrementAndGet();
            boolean a = body.toJSONString().contains(QUERY_A);
            String result = new JSONObject().fluentPut("results", List.of(Map.of(
                    "url", page(a), "title", "美元指数收盘公告", "date", "2026-10-24"))).toJSONString();
            send(exchange, "application/json", new JSONObject().fluentPut("output", List.of(Map.of(
                    "type", "message", "role", "assistant", "content", List.of(Map.of(
                            "type", "output_text", "text", result))))).toJSONString());
        } else if (path.endsWith("/chat/completions")) {
            chatModels.add(body.getString("model"));
            String prompt = body.getJSONArray("messages").getJSONObject(0).getString("content");
            boolean a = path.startsWith("/a/");
            String reply;
            if (prompt.contains("写 1–3 条搜索词")) {
                reply = new JSONObject().fluentPut("queries", List.of(a ? QUERY_A : QUERY_B)).toJSONString();
            } else if (prompt.contains("用来找一手来源或更新的一期")) {
                reply = new JSONObject().fluentPut("queries", List.of(QUERY_B)).toJSONString();
            } else if (prompt.contains("逐项检查")) {
                reply = new JSONObject().fluentPut("verdict", "CONFIRM").fluentPut("reason", "原文支持同一天的收盘数值")
                        .fluentPut("answer", Map.of("value", "101.811", "unit", "点", "period", "2026-10-23",
                                "statement", "10月23日美元指数收于101.811"))
                        .fluentPut("quotes", List.of(Map.of("page", "P2", "text", QUOTE_B)))
                        .fluentPut("components", List.of()).fluentPut("operation", "none").toJSONString();
            } else {
                reply = new JSONObject().fluentPut("answer", Map.of("value", "101.811", "unit", "点",
                                "period", "2026-10-23", "statement", "10月23日美元指数收于101.811"))
                        .fluentPut("quotes", List.of(Map.of("page", "P1", "text", a ? QUOTE_A : QUOTE_B)))
                        .fluentPut("components", List.of()).fluentPut("operation", "none").toJSONString();
            }
            send(exchange, "application/json", new JSONObject().fluentPut("choices",
                    List.of(Map.of("message", Map.of("content", reply)))).toJSONString());
        } else if (path.equals("/webhook")) {
            webhooks.incrementAndGet();
            send(exchange, "application/json", webhookPacket(body).toJSONString());
        } else {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        }
    }

    private JSONObject webhookPacket(JSONObject request) {
        JSONObject packet = new JSONObject().fluentPut("schemaVersion", "general.evidence-search.v1")
                .fluentPut("status", "CROSS_CHECKED").fluentPut("requestId", request.getString("requestId"))
                .fluentPut("question", request.getString("question")).fluentPut("asOf", request.getString("asOf"));
        packet.put("claims", List.of(Map.of("id", "fact", "statement", "10月23日美元指数收于101.811",
                "sourceUrls", List.of(page(true)), "reviewLinks", List.of(page(false)),
                "reviewMethod", "TWO_ISOLATED_DEEPSEEK_SEARCHES")));
        packet.put("audit", Map.of("reviewCalls", 1, "trail", List.of(
                Map.of("phase", "search", "status", "FOUND", "searchCount", 1,
                        "ids", List.of("fact"), "links", List.of(page(true))),
                Map.of("phase", "review", "id", "fact", "verdict", "PASS", "reviewerVerdict", "PASS",
                        "searchCount", 1, "links", List.of(page(false))))));
        return packet;
    }

    private static void send(HttpExchange exchange, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }

    @Override public void close() { server.stop(0); }
}
