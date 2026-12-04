package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** One question's fetch plan as the router wrote it: either "data" with inputs and a formula, or "search". */
public final class FetchPlan {

    private final String id;
    private final String route;
    private final Map<String, JSONObject> inputs;
    private final String formula;
    private final String unit;
    private final String reason;

    FetchPlan(String id, String route, Map<String, JSONObject> inputs, String formula, String unit, String reason) {
        this.id = id;
        this.route = route;
        this.inputs = Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
        this.formula = formula;
        this.unit = unit;
        this.reason = reason;
    }

    public String id() {
        return id;
    }

    public String route() {
        return route;
    }

    public Map<String, JSONObject> inputs() {
        return inputs;
    }

    public String formula() {
        return formula;
    }

    public String unit() {
        return unit;
    }

    public String reason() {
        return reason;
    }

    @Override
    public String toString() {
        return "FetchPlan{id='" + id + "', route='" + route + "', inputs=" + inputs + ", formula='" + formula + "'}";
    }
}
