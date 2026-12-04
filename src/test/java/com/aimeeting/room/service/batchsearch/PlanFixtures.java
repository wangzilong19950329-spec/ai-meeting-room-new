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

/** Fixtures from the 2026-12-04 routing experiment: Sonnet's real router reply, the gold series and reference values. */
final class PlanFixtures {

    static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    static final ZonedDateTime CUTOFF_106 = ZonedDateTime.of(LocalDateTime.of(2026, 12, 1, 18, 0), NEW_YORK);
    static final ZonedDateTime CUTOFF_108 = ZonedDateTime.of(LocalDateTime.of(2026, 12, 2, 18, 0), NEW_YORK);

    private PlanFixtures() {
    }

    static String routerReply() {
        return BatchSearchFixtures.read("plan/router-reply.txt");
    }

    static GoldSeries goldSeries() {
        List<String> dates = new ArrayList<>();
        List<Double> closes = new ArrayList<>();
        String[] lines = BatchSearchFixtures.read("plan/xau-sina-daily.csv").split("\\R");
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            String[] cols = lines[i].split(",");
            dates.add(cols[0]);
            closes.add(Double.parseDouble(cols[1]));
        }
        return new GoldSeries(dates, closes, "新浪财经现货黄金日K（测试夹具）");
    }

    static GoldSeriesSource goldSource() {
        return PlanFixtures::goldSeries;
    }

    static List<BatchQuestion> questions106() {
        JSONArray array = JSON.parseArray(BatchSearchFixtures.read("plan/questions-106.json"));
        List<BatchQuestion> result = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JSONObject o = array.getJSONObject(i);
            result.add(new BatchQuestion(o.getString("id"), o.getString("question")));
        }
        return result;
    }

    static List<BatchQuestion> questions108() {
        List<BatchQuestion> result = new ArrayList<>();
        for (BatchSearchFixtures.QuestionFixture q : BatchSearchFixtures.loadQuestions108()) {
            result.add(new BatchQuestion(q.id(), q.text()));
        }
        return result;
    }

    /** Values computed separately in Python (experiments/route-plan-test/expected.py) from the same fixture files. */
    static Map<String, Double> expected() {
        JSONObject o = JSON.parseObject(BatchSearchFixtures.read("plan/expected.json"));
        Map<String, Double> result = new HashMap<>();
        for (String k : o.keySet()) result.put(k, o.getDouble(k));
        return result;
    }

    static FetchPlan plan(String id) {
        FetchPlan plan = FetchPlanParser.parse(routerReply()).get(id);
        if (plan == null) throw new IllegalArgumentException("no plan " + id);
        return plan;
    }

    static FetchPlan plan(String json, String id) {
        return FetchPlanParser.parse("[" + json + "]").get(id);
    }
}
