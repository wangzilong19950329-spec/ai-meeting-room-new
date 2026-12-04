package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The 2026-12-04 page-judgement experiment: 48 real answers (meeting 108's Gemini answers and verified numbers from
 * meetings 101/103/105/106) and the same 48 with one digit changed, the saved source pages, Sonnet's saved verdicts,
 * and the truth labels written before the run.
 */
final class JudgeFixtures {

    static final ZonedDateTime CUTOFF = ZonedDateTime.of(LocalDateTime.of(2026, 12, 2, 18, 0), ZoneId.of("America/New_York"));
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s；;，,）)]+");
    private static final Pattern ITEM = Pattern.compile("(?m)^\\[([A-Za-z0-9_-]+)\\]");

    private JudgeFixtures() {
    }

    static List<JSONObject> items() {
        JSONArray array = JSON.parseArray(BatchSearchFixtures.read("judge/dataset.json"));
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) out.add(array.getJSONObject(i));
        return out;
    }

    static List<BatchQuestion> questions() {
        List<BatchQuestion> out = new ArrayList<>();
        for (JSONObject o : items()) out.add(new BatchQuestion(o.getString("key"), o.getString("question")));
        return out;
    }

    /** A search reply in the batch format, one block per item, as Gemini would have written it. */
    static String searchReply() {
        StringBuilder sb = new StringBuilder();
        int n = 1;
        for (JSONObject o : items()) {
            sb.append("【问题 ").append(n++).append("｜编号 ").append(o.getString("key")).append("】\n")
                    .append("数值：").append(o.getString("value")).append('\n')
                    .append("单位：").append(o.getString("unit")).append('\n')
                    .append("数据对应的时期：").append(o.getString("period")).append('\n')
                    .append("来源网址：").append(o.getString("source")).append('\n')
                    .append("来源发布日期：\n")
                    .append("原文引用：").append(o.getString("quote")).append("\n\n");
        }
        return sb.toString();
    }

    /** Every URL named in an item's source field serves that item's saved page. */
    static PageSource pages() {
        Map<String, String> byUrl = new HashMap<>();
        for (JSONObject o : items()) {
            String text = BatchSearchFixtures.read(o.getString("page"));
            Matcher m = URL.matcher(o.getString("source"));
            while (m.find()) byUrl.putIfAbsent(m.group(), text);
        }
        return byUrl::get;
    }

    static Map<String, Boolean> truth() {
        JSONObject t = JSON.parseObject(BatchSearchFixtures.read("judge/truth.json")).getJSONObject("truth");
        Map<String, Boolean> out = new HashMap<>();
        for (String k : t.keySet()) out.put(k, t.getBoolean(k));
        return out;
    }

    static JSONObject verdicts() {
        return JSON.parseObject(BatchSearchFixtures.read("judge/verdicts.json"));
    }

    static Set<String> ids(String prompt) {
        Set<String> ids = new LinkedHashSet<>();
        Matcher m = ITEM.matcher(prompt);
        while (m.find()) ids.add(m.group(1));
        return ids;
    }

    /**
     * A judge model replaying Sonnet's saved page verdicts; on the official-source prompt it answers true except for
     * the given ids. Every prompt it receives is recorded.
     */
    static BatchFinder judge(Set<String> notOfficial, List<String> pagePrompts, List<String> sourcePrompts) {
        JSONObject saved = verdicts();
        return prompt -> {
            JSONArray out = new JSONArray();
            if (prompt.contains("页面片段")) {
                pagePrompts.add(prompt);
                for (String id : ids(prompt)) {
                    JSONObject v = saved.getJSONObject(id);
                    if (v == null) continue;
                    JSONObject r = new JSONObject(true);
                    r.put("id", id);
                    r.put("verdict", v.getString("verdict"));
                    r.put("evidence", v.getString("evidence"));
                    r.put("reason", v.getString("reason"));
                    out.add(r);
                }
            } else {
                sourcePrompts.add(prompt);
                for (String id : ids(prompt)) {
                    JSONObject r = new JSONObject(true);
                    r.put("id", id);
                    r.put("official", !notOfficial.contains(id));
                    r.put("publisher", "测试");
                    r.put("reason", "测试");
                    out.add(r);
                }
            }
            return "好的：\n" + out.toJSONString();
        };
    }
}
