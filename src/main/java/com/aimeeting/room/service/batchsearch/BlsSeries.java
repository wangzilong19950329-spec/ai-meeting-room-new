package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.time.YearMonth;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;

/**
 * Parses BLS API v2 timeseries JSON payloads into monthly observations.
 */
public final class BlsSeries {

    private BlsSeries() {
    }

    public static Map<YearMonth, Double> parse(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        JSONObject root = JSON.parseObject(json);
        if (root == null) {
            return Collections.emptyMap();
        }
        String status = root.getString("status");
        if (status != null && !"REQUEST_SUCCEEDED".equals(status)) {
            throw new IllegalStateException("BLS API error: " + status + " " + root.get("message"));
        }
        JSONObject results = root.getJSONObject("Results");
        if (results == null) {
            return Collections.emptyMap();
        }
        JSONArray seriesList = results.getJSONArray("series");
        if (seriesList == null || seriesList.isEmpty()) {
            return Collections.emptyMap();
        }
        JSONArray data = seriesList.getJSONObject(0).getJSONArray("data");
        if (data == null) {
            return Collections.emptyMap();
        }

        Map<YearMonth, Double> out = new LinkedHashMap<>();
        for (int i = 0; i < data.size(); i++) {
            JSONObject item = data.getJSONObject(i);
            String year = item.getString("year");
            String period = item.getString("period");
            String rawValue = item.getString("value");
            if (year == null || period == null || !period.startsWith("M") || rawValue == null) {
                continue;
            }
            int month;
            try {
                month = Integer.parseInt(period.substring(1));
            } catch (NumberFormatException e) {
                continue;
            }
            if (month < 1 || month > 12) {
                continue;
            }
            Double value = tryParseDouble(rawValue.trim());
            if (value != null) {
                out.put(YearMonth.of(Integer.parseInt(year.trim()), month), value);
            }
        }
        return out;
    }

    /**
     * Every observation of the first series, newest first, labelled YYYY-MM (monthly), YYYY-Qn (quarterly) or YYYY
     * (annual); annual averages of monthly series (M13) are left out. An error status from the API is thrown.
     */
    public static LinkedHashMap<String, Double> periods(String json) {
        JSONObject root = json == null || json.isBlank() ? null : JSON.parseObject(json);
        if (root == null) {
            throw new IllegalStateException("BLS API returned nothing");
        }
        String status = root.getString("status");
        if (status != null && !"REQUEST_SUCCEEDED".equals(status)) {
            throw new IllegalStateException("BLS API error: " + status + " " + root.get("message"));
        }
        JSONObject results = root.getJSONObject("Results");
        JSONArray seriesList = results == null ? null : results.getJSONArray("series");
        JSONArray data = seriesList == null || seriesList.isEmpty() ? null : seriesList.getJSONObject(0).getJSONArray("data");
        List<String[]> rows = new ArrayList<>();
        for (int i = 0; data != null && i < data.size(); i++) {
            JSONObject item = data.getJSONObject(i);
            String year = item.getString("year");
            String period = item.getString("period");
            String raw = item.getString("value");
            if (year == null || period == null || raw == null || tryParseDouble(raw.trim()) == null) {
                continue;
            }
            String label;
            if (period.matches("M(0[1-9]|1[0-2])")) {
                label = year.trim() + "-" + period.substring(1);
            } else if (period.matches("Q0[1-4]")) {
                label = year.trim() + "-Q" + period.substring(2);
            } else if ("A01".equals(period)) {
                label = year.trim();
            } else {
                continue;
            }
            rows.add(new String[]{label, raw.trim()});
        }
        rows.sort((a, b) -> b[0].compareTo(a[0]));
        LinkedHashMap<String, Double> out = new LinkedHashMap<>();
        for (String[] r : rows) {
            out.put(r[0], Double.parseDouble(r[1]));
        }
        return out;
    }

    private static Double tryParseDouble(String raw) {
        if (raw.isEmpty() || "-".equals(raw)) {
            return null;
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
