package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Real price parsing behind an in-process HTTP boundary; no socket can be opened. */
abstract class GoldSinaHttpFixture {
    static final String EASTMONEY = "EASTMONEY";
    static final String SINA = "SINA";
    static final String TENCENT = "TENCENT";
    static final String EMPTY_EASTMONEY = "{\"data\":{\"klines\":[]}}";
    static final String GUARD = "/*<script>location.href='//sina.com';</script>*/\n";
    static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");
    final List<String> requestedSources = new ArrayList<>();
    final List<Request> requests = new ArrayList<>();
    private final Map<String, Deque<Reply>> replies = new HashMap<>();
    EastmoneyMarketDataService data;

    @BeforeEach
    void fakeHttp() {
        requestedSources.clear();
        requests.clear();
        replies.clear();
        data = new EastmoneyMarketDataService(mock(StockQuoteService.class));
        OkHttpClient http = new OkHttpClient.Builder()
                .dns(host -> { throw new AssertionError("No DNS allowed: " + host); })
                .addInterceptor(chain -> respond(chain.request())).build();
        ReflectionTestUtils.setField(data, "http", http);
    }

    private Response respond(Request request) throws IOException {
        String source;
        switch (request.url().host()) {
            case "push2his.eastmoney.com":
                source = EASTMONEY;
                assertEquals("/api/qt/stock/kline/get", request.url().encodedPath());
                break;
            case "stock2.finance.sina.com.cn":
                source = SINA;
                assertEquals("https", request.url().scheme());
                assertEquals("/futures/api/jsonp.php/var%20x=/GlobalFuturesService.getGlobalFuturesDailyKLine",
                        request.url().encodedPath());
                assertEquals("XAU", request.url().queryParameter("symbol"));
                break;
            case "ifzq.gtimg.cn": // web.ifzq.gtimg.cn's fqkline path is refused by Tencent's WAF since 2026-12-10
                source = TENCENT;
                assertEquals("/appstock/app/fqkline/get", request.url().encodedPath());
                break;
            default: throw new AssertionError("Unexpected HTTP host: " + request.url().host());
        }
        assertEquals("GET", request.method());
        requestedSources.add(source);
        requests.add(request);
        Deque<Reply> queue = replies.get(source);
        assertNotNull(queue, "Unexpected source request: " + source);
        Reply reply = queue.size() > 1 ? queue.removeFirst() : queue.getFirst();
        if (reply.failure != null) throw new IOException(reply.failure);
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(reply.status).message("fixture")
                .body(ResponseBody.create(MediaType.parse("text/plain; charset=utf-8"), reply.body)).build();
    }

    void serve(String source, String... bodies) {
        Deque<Reply> queue = new ArrayDeque<>();
        for (String body : bodies) queue.add(new Reply(200, body, null));
        replies.put(source, queue);
    }

    void failHttp(String source, int status) {
        replies.put(source, new ArrayDeque<>(List.of(new Reply(status, "暂不可用", null))));
    }

    void disconnect(String source) {
        replies.put(source, new ArrayDeque<>(List.of(new Reply(0, "", "fixture connection closed"))));
    }

    GoldMeetingDomain gold(String time) {
        return new GoldMeetingDomain(data, at(time));
    }

    static Clock at(String time) {
        return Clock.fixed(ZonedDateTime.parse(time + "+08:00[Asia/Shanghai]").toInstant(), MARKET);
    }

    static JSONObject card() {
        return JSON.parseObject("{\"priceSeries\":\"XAU\",\"horizonTradingDays\":1}");
    }

    static JSONObject question(String source, String baseDate, int horizon) {
        JSONObject q = new JSONObject(true);
        q.put("baseDate", baseDate);
        q.put("horizonTradingDays", horizon);
        if (source != null) q.put("priceSource", source);
        return q;
    }

    static JSONObject row(String date, String close) {
        JSONObject row = new JSONObject(true);
        row.put("date", date);
        for (String field : List.of("open", "high", "low", "close")) row.put(field, close);
        row.put("volume", "0");
        row.put("position", "0");
        row.put("s", "0.000");
        return row;
    }

    static List<JSONObject> weekdays(int count, String lastDate) {
        List<JSONObject> rows = new ArrayList<>();
        for (LocalDate day = LocalDate.parse(lastDate); rows.size() < count; day = day.minusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                rows.add(row(day.toString(), "100.000"));
            }
        }
        Collections.reverse(rows);
        return rows;
    }

    static String sina(List<JSONObject> rows) {
        return GUARD + "var x=(" + JSON.toJSONString(rows) + ");";
    }

    static String eastmoney(List<JSONObject> rows) {
        JSONArray lines = new JSONArray();
        for (JSONObject row : rows) lines.add(row.getString("date") + "," + row.getString("open") + ","
                + row.getString("close") + "," + row.getString("high") + "," + row.getString("low") + ",0,0,0,0,0,0");
        JSONObject root = new JSONObject();
        root.put("data", Map.of("klines", lines));
        return root.toJSONString();
    }

    static String resource(String name) throws IOException {
        try (InputStream stream = GoldSinaHttpFixture.class.getResourceAsStream("/gold-sina/" + name)) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static JSONObject closeFact(MeetingDomain.DomainEvidence evidence) {
        return evidence.facts.stream().filter(f -> f.containsKey("value")).findFirst().orElseThrow();
    }

    static JSONObject reference(MeetingDomain.DomainEvidence evidence) {
        return evidence.facts.stream().filter(f -> f.getBooleanValue("referenceClass")).findFirst().orElseThrow();
    }

    static String gapReason(MeetingDomain.DomainEvidence evidence) {
        assertNull(evidence.outcomeQuestion);
        return evidence.facts.stream().filter(f -> "G".equals(f.getString("tier")))
                .findFirst().orElseThrow().getString("reason");
    }

    private static final class Reply {
        final int status;
        final String body;
        final String failure;
        Reply(int status, String body, String failure) {
            this.status = status;
            this.body = body;
            this.failure = failure;
        }
    }
}
