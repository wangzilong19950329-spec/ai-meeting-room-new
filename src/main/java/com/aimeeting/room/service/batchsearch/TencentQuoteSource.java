package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Daily bars from Tencent's quote API, whose symbols are the market prefix plus the exchange code for stocks and
 * indices alike (hk09988, hkHSTECH, sh600519, sz399001), so no code table is kept. Markets are limited to those the
 * system has close rules for (user's rule, 2026-12-05).
 */
public class TencentQuoteSource implements QuoteSource {

    static final String USER_AGENT = com.aimeeting.room.service.HttpIdentity.USER_AGENT;
    private static final Set<String> MARKETS = Set.of("sh", "sz", "bj", "hk");
    private static final String[] PRICE_FIELDS = {"open", "close", "high", "low"};
    private static final int BARS = 1500;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .build();

    static String code(String market, String code) {
        String m = market == null ? "" : market.trim().toLowerCase(Locale.ROOT);
        if (!MARKETS.contains(m)) throw new IllegalArgumentException("行情市场只支持 sh、sz、bj、hk，不支持 " + market);
        String c = code == null ? "" : code.trim();
        if (!c.matches("[A-Za-z0-9.]{1,12}")) throw new IllegalArgumentException("行情代码写法不对：" + code);
        return m + c;
    }

    /**
     * The series in Tencent's reply; forward-adjusted bars when the reply has them, otherwise the unadjusted ones,
     * and the label says which. Other quotes keep the price fields only.
     */
    public static DailySeries parse(String json, String market, String code, String name, boolean priceOnly) {
        String key = code(market, code);
        JSONObject root = JSON.parseObject(json);
        JSONObject data = root == null || root.getJSONObject("data") == null ? null : root.getJSONObject("data").getJSONObject(key);
        if (data == null) throw new IllegalStateException("腾讯行情没有 " + key);
        JSONArray rows = data.getJSONArray("qfqday");
        boolean adjusted = rows != null && !rows.isEmpty();
        if (!adjusted) rows = data.getJSONArray("day");
        if (rows == null || rows.isEmpty()) throw new IllegalStateException("腾讯行情 " + key + " 没有日线");
        List<String> dates = new ArrayList<>();
        Map<String, List<Double>> fields = new LinkedHashMap<>();
        for (String f : PRICE_FIELDS) fields.put(f, new ArrayList<>());
        if (!priceOnly) fields.put("volume", new ArrayList<>());
        for (Object o : rows) {
            if (!(o instanceof JSONArray)) continue;
            JSONArray r = (JSONArray) o;
            if (r.size() < 6) continue;
            dates.add(r.getString(0));
            fields.get("open").add(number(r.get(1)));
            fields.get("close").add(number(r.get(2)));
            fields.get("high").add(number(r.get(3)));
            fields.get("low").add(number(r.get(4)));
            if (!priceOnly) fields.get("volume").add(number(r.get(5)));
        }
        Map<String, String> notes = priceOnly ? Map.of()
                : Map.of("volume", "成交量，单位" + ("hk".equals(market.trim().toLowerCase(Locale.ROOT)) ? "股" : "手"));
        String label = name + "日线（腾讯证券，" + (adjusted ? "前复权" : "不复权") + "）";
        return new DailySeries(dates, fields, label, notes, BarFinality.market(market));
    }

    @Override
    public DailySeries daily(String market, String code) {
        String key = code(market, code);
        // web.ifzq.gtimg.cn's fqkline path is refused by Tencent's WAF since 2026-12-10; ifzq.gtimg.cn serves the same bars.
        HttpUrl url = HttpUrl.parse("https://ifzq.gtimg.cn/appstock/app/fqkline/get").newBuilder()
                .addQueryParameter("param", key + ",day,,," + BARS + ",qfq")
                .build();
        Request request = new Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build();
        try (Response response = client.newCall(request).execute()) {
            ResponseBody body = response.body();
            String text = body == null ? "" : body.string();
            if (!response.isSuccessful()) throw new IllegalStateException("HTTP " + response.code() + " from Tencent quotes");
            return parse(text, market, code, code.trim(), true);
        } catch (IOException e) {
            throw new UncheckedIOException("Tencent quote request failed", e);
        }
    }

    private static Double number(Object raw) {
        if (raw == null) return null;
        try {
            return Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
