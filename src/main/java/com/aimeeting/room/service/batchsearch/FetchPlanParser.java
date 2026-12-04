package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Reads the router's JSON array of fetch plans out of its reply; an unreadable reply yields no plans. */
public final class FetchPlanParser {

    private static final int MAX_STARTS = 50;

    private FetchPlanParser() {
    }

    public static Map<String, FetchPlan> parse(String reply) {
        JSONArray array = firstArray(reply);
        if (array == null) return Collections.emptyMap();
        Map<String, FetchPlan> plans = new LinkedHashMap<>();
        for (Object item : array) {
            if (!(item instanceof JSONObject)) continue;
            JSONObject o = (JSONObject) item;
            String id = cleanId(o.get("id"));
            if (id.isEmpty()) continue;
            Map<String, JSONObject> inputs = new LinkedHashMap<>();
            Object rawInputs = o.get("inputs");
            if (rawInputs instanceof JSONObject) {
                for (Map.Entry<String, Object> e : ((JSONObject) rawInputs).entrySet()) {
                    if (e.getValue() instanceof JSONObject) inputs.put(e.getKey(), (JSONObject) e.getValue());
                }
            }
            plans.put(id, new FetchPlan(id, text(o.get("route")).toLowerCase(), inputs, text(o.get("formula")),
                    text(o.get("unit")), text(o.get("reason"))));
        }
        return plans;
    }

    /** The reply may wrap the array in prose or a code fence, and the prose may itself contain brackets. */
    private static JSONArray firstArray(String reply) {
        if (reply == null) return null;
        int end = reply.lastIndexOf(']');
        int start = reply.indexOf('[');
        for (int tries = 0; start >= 0 && start < end && tries < MAX_STARTS; tries++) {
            try {
                Object parsed = JSON.parse(reply.substring(start, end + 1), Feature.OrderedField);
                if (parsed instanceof JSONArray) return (JSONArray) parsed;
            } catch (RuntimeException notJson) {
                // try the next bracket
            }
            start = reply.indexOf('[', start + 1);
        }
        return null;
    }

    private static String cleanId(Object raw) {
        String id = text(raw);
        while (id.startsWith("[") || id.startsWith("【")) id = id.substring(1).trim();
        while (id.endsWith("]") || id.endsWith("】")) id = id.substring(0, id.length() - 1).trim();
        return id;
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }
}
