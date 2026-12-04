package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The router and reviewer prompts. The router prompt (v4) was validated on 2026-12-05: all 458 routes right on meetings
 * 101, 103, 105, 106 and 108, one wrong plan; both texts live in resources/batch-search so they can change without code.
 */
final class PlanPrompts {

    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    private PlanPrompts() {
    }

    static String cutoffText(ZonedDateTime cutoff) {
        return "纽约时间 " + cutoff.withZoneSameInstant(NEW_YORK).format(MINUTE)
                + "（北京时间 " + cutoff.withZoneSameInstant(BEIJING).format(MINUTE) + "）";
    }

    static final String NO_SERIES = "（本场会议没有系统日线，不要使用 series）";
    static final String SERIES_FAILED = "（本场会议的系统日线这次取数失败，不要使用 series）";

    static String router(List<BatchQuestion> questions, ZonedDateTime cutoff) {
        return router(questions, cutoff, NO_SERIES);
    }

    /** The router prompt with this meeting's own series described in the catalog. */
    static String router(List<BatchQuestion> questions, ZonedDateTime cutoff, String seriesText) {
        StringBuilder items = new StringBuilder();
        for (BatchQuestion q : questions) {
            if (items.length() > 0) items.append("\n\n");
            items.append('[').append(q.id()).append("] ").append(q.text());
        }
        return resource("plan-router-prompt.md")
                .replace("{CUTOFF}", "信息截止时点为" + cutoffText(cutoff) + "。")
                .replace("{SERIES}", seriesText)
                .replace("{QUESTIONS}", items.toString());
    }

    static String review(List<BatchQuestion> questions, Map<String, PlanResult> executed, ZonedDateTime cutoff) {
        StringBuilder items = new StringBuilder();
        for (BatchQuestion q : questions) {
            PlanResult r = executed.get(q.id());
            if (r == null) continue;
            if (items.length() > 0) items.append("\n\n");
            items.append('[').append(q.id()).append("] ").append(q.text()).append("\n程序执行：\n").append(r.recipe());
        }
        return resource("plan-review-prompt.md").replace("{CUTOFF}", cutoffText(cutoff)).replace("{ITEMS}", items.toString());
    }

    /** The reviewer's verdict per id; anything unreadable counts as no verdict, which never adopts a plan. */
    static Map<String, Verdict> verdicts(String reply) {
        if (reply == null) return Collections.emptyMap();
        int start = reply.indexOf('['), end = reply.lastIndexOf(']');
        if (start < 0 || end <= start) return Collections.emptyMap();
        JSONArray array;
        try {
            array = JSONArray.parseArray(reply.substring(start, end + 1));
        } catch (RuntimeException unreadable) {
            return Collections.emptyMap();
        }
        Map<String, Verdict> out = new HashMap<>();
        for (Object item : array) {
            if (!(item instanceof JSONObject)) continue;
            JSONObject o = (JSONObject) item;
            String id = String.valueOf(o.get("id")).replace("[", "").replace("]", "").trim();
            String verdict = String.valueOf(o.get("verdict")).trim();
            String reason = o.getString("reason") == null ? "" : o.getString("reason").trim();
            out.put(id, new Verdict("同意".equals(verdict), reason));
        }
        return out;
    }

    static final class Verdict {
        final boolean agree;
        final String reason;

        Verdict(boolean agree, String reason) {
            this.agree = agree;
            this.reason = reason;
        }
    }

    private static String resource(String name) {
        try (InputStream in = PlanPrompts.class.getResourceAsStream("/batch-search/" + name)) {
            if (in == null) throw new IllegalStateException("missing prompt resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
