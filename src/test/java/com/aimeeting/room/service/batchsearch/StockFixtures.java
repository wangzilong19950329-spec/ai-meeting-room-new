package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Alibaba (09988.HK) and the Hang Seng Tech index, daily bars saved from Tencent on 2026-12-05, and meetings 103/105. */
final class StockFixtures {

    static final ZoneId HONG_KONG = ZoneId.of("Asia/Hong_Kong");
    /** Both meetings researched after the 2026-11-30 Hong Kong close had settled (16:30). */
    static final ZonedDateTime CUTOFF = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 17, 0), HONG_KONG);

    private StockFixtures() {
    }

    static DailySeries alibaba() {
        return TencentQuoteSource.parse(BatchSearchFixtures.read("quote/tencent-hk09988.json"), "hk", "09988", "阿里巴巴（港股 09988）", false);
    }

    static SeriesSource alibabaSource() {
        return StockFixtures::alibaba;
    }

    /** Other quotes, price fields only, from the saved Tencent files. */
    static QuoteSource quotes() {
        return (market, code) -> {
            String key = market + code;
            if (BatchSearchFixtures.class.getResource("/batch-search/quote/tencent-" + key + ".json") == null) {
                throw new IllegalStateException("no quote " + key);
            }
            return TencentQuoteSource.parse(BatchSearchFixtures.read("quote/tencent-" + key + ".json"), market, code, code, true);
        };
    }

    static List<BatchQuestion> questions(String meeting) {
        JSONArray array = JSON.parseArray(BatchSearchFixtures.read("plan/questions-" + meeting + ".json"));
        List<BatchQuestion> out = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JSONObject o = array.getJSONObject(i);
            out.add(new BatchQuestion(o.getString("id"), o.getString("question")));
        }
        return out;
    }

    /** Values computed separately in Python (route-plan-test/expected_stock.py) from the same saved files. */
    static Map<String, Double> expected() {
        JSONObject o = JSON.parseObject(BatchSearchFixtures.read("plan/expected-stock.json"));
        Map<String, Double> out = new HashMap<>();
        for (String k : o.keySet()) out.put(k, o.getDouble(k));
        return out;
    }
}
