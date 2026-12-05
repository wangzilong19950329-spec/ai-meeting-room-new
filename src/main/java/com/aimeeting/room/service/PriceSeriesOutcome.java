package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The five-interval return question and its reading at expiry, for any domain whose result is the close of a
 * daily price series. They all cut and read the question the same way, so their scores stay comparable.
 */
final class PriceSeriesOutcome {

    /** Volatility for the outcome intervals comes from the most recent year of daily returns. */
    static final int VOLATILITY_WINDOW = 250;

    private PriceSeriesOutcome() {
    }

    /**
     * Five return intervals cut symmetrically at ±0.5σ and ±1.5σ, where σ is the recent daily volatility scaled
     * to the horizon. Bounds are whole percentage points and are stored for judging the outcome at expiry.
     */
    static JSONObject question(List<BigDecimal> closes, int horizon, String firstDate, String baseDate, String title) {
        List<Double> daily = new ArrayList<>();
        for (int i = closes.size() - VOLATILITY_WINDOW; i < closes.size(); i++) {
            daily.add(closes.get(i).doubleValue() / closes.get(i - 1).doubleValue() - 1);
        }
        double mean = daily.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double variance = daily.stream().mapToDouble(value -> (value - mean) * (value - mean)).sum() / (daily.size() - 1);
        double sigmaPct = Math.sqrt(variance) * Math.sqrt(horizon) * 100;
        int inner = Math.max(1, (int) Math.round(0.5 * sigmaPct));
        int outer = Math.max(inner + 1, (int) Math.round(1.5 * sigmaPct));
        JSONArray options = new JSONArray();
        options.add(option("A", "跌幅超过" + outer + "%", null, -outer));
        options.add(option("B", "下跌" + inner + "%–" + outer + "%", -outer, -inner));
        options.add(option("C", "在±" + inner + "%以内", -inner, inner));
        options.add(option("D", "上涨" + inner + "%–" + outer + "%", inner, outer));
        options.add(option("E", "涨幅超过" + outer + "%", outer, null));
        JSONObject question = new JSONObject(true);
        question.put("id", "OUTCOME");
        question.put("kind", "PROBABILITY");
        question.put("title", title);
        question.put("horizonTradingDays", horizon);
        // The starting point for judging the outcome at expiry: the latest close actually available.
        question.put("baseDate", baseDate);
        question.put("baseClose", closes.get(closes.size() - 1));
        question.put("sigmaPct", BigDecimal.valueOf(sigmaPct).setScale(2, RoundingMode.HALF_UP));
        question.put("options", options);
        int sampleCount = closes.size() - horizon;
        int[] counts = new int[options.size()];
        for (int i = 0; i < sampleCount; i++) {
            double change = returnPct(closes.get(i), closes.get(i + horizon));
            counts[RoundtableV2OutcomeJudge.bin(options, change)]++;
        }
        JSONObject historyBins = new JSONObject(true);
        for (int i = 0; i < counts.length; i++) {
            historyBins.put(options.getJSONObject(i).getString("id"), (double) counts[i] / sampleCount);
        }
        question.put("historyBins", historyBins);
        question.put("historySampleCount", sampleCount);
        question.put("historyStartDate", firstDate);
        question.put("historyEndDate", baseDate);
        return question;
    }

    /**
     * The stored historyBins as fact text, so members read the same shares the judge scores against, and how thin
     * the sample is: rolling windows overlap, so the number of windows that share no day is stated next to theirs.
     */
    static String historyBinsText(JSONObject question) {
        JSONArray options = question.getJSONArray("options");
        JSONObject bins = question.getJSONObject("historyBins");
        StringBuilder text = new StringBuilder("按结果题五档：");
        for (int i = 0; i < options.size(); i++) {
            JSONObject option = options.getJSONObject(i);
            String id = option.getString("id");
            if (i > 0) text.append("，");
            text.append(id).append("（").append(option.getString("label")).append("）").append(pct(bins.getDoubleValue(id)));
        }
        int windows = question.getIntValue("historySampleCount");
        int horizon = question.getIntValue("horizonTradingDays");
        // n closes give n - horizon rolling windows; windows sharing no day number (n - 1) / horizon.
        int independent = (windows + horizon - 1) / horizon;
        return text.append("；滚动窗口共").append(windows).append("个，按互不重叠计为").append(independent).append("段")
                .toString();
    }

    /** Historical and realized returns share the same precision before applying interval bounds. */
    static double returnPct(BigDecimal baseClose, BigDecimal endClose) {
        return endClose.divide(baseClose, 10, RoundingMode.HALF_UP).subtract(BigDecimal.ONE).doubleValue() * 100;
    }

    /** Reference class: the distribution of every rolling horizon-day return in the sample, as fact text. */
    static String rollingDistribution(List<BigDecimal> closes, int horizon) {
        List<Double> returns = new ArrayList<>();
        for (int i = 0; i + horizon < closes.size(); i++) {
            returns.add(closes.get(i + horizon).doubleValue() / closes.get(i).doubleValue() - 1);
        }
        Collections.sort(returns);
        long up = returns.stream().filter(value -> value > 0).count();
        return "P10 " + pct(percentile(returns, 0.10)) + "，P25 " + pct(percentile(returns, 0.25))
                + "，P50 " + pct(percentile(returns, 0.50)) + "，P75 " + pct(percentile(returns, 0.75))
                + "，P90 " + pct(percentile(returns, 0.90)) + "，上涨占比 " + pct((double) up / returns.size());
    }

    /** Base and end closes come from one series; expiry is the horizon-th bar after the base date. */
    static MeetingDomain.OutcomeObservation observe(List<Map<String, Object>> series, String baseDate, int horizon,
                                                    String source, String priceCaliber) {
        List<Map<String, Object>> bars = series == null ? List.of() : series;
        int base = indexOf(bars, baseDate);
        if (base < 0) return MeetingDomain.OutcomeObservation.unavailable("起点 " + baseDate + " 不在" + source + "日K序列中");
        int elapsed = bars.size() - 1 - base;
        if (elapsed < horizon) {
            return MeetingDomain.OutcomeObservation.notDue(elapsed, baseDate, decimal(bars.get(base).get("close")),
                    text(bars.get(bars.size() - 1).get("date")), decimal(bars.get(bars.size() - 1).get("close")), source);
        }
        Map<String, Object> end = bars.get(base + horizon);
        BigDecimal baseClose = decimal(bars.get(base).get("close"));
        BigDecimal endClose = decimal(end.get("close"));
        if (baseClose == null || baseClose.signum() <= 0 || endClose == null) {
            return MeetingDomain.OutcomeObservation.unavailable("起点或终点收盘价缺失");
        }
        return MeetingDomain.OutcomeObservation.due(elapsed, baseDate, baseClose, text(end.get("date")), endClose,
                source, priceCaliber);
    }

    /** The position of the bar with this date, or -1. */
    static int indexOf(List<Map<String, Object>> bars, String date) {
        int found = -1;
        for (int i = 0; i < bars.size(); i++) {
            if (date.equals(text(bars.get(i).get("date")))) found = i;
        }
        return found;
    }

    static BigDecimal decimal(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal) return (BigDecimal) value;
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static JSONObject option(String id, String label, Integer lower, Integer upper) {
        JSONObject option = new JSONObject(true);
        option.put("id", id);
        option.put("label", label);
        option.put("lowerPct", lower);
        option.put("upperPct", upper);
        return option;
    }

    private static double percentile(List<Double> sorted, double p) {
        int index = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    private static String pct(double ratio) {
        return BigDecimal.valueOf(ratio * 100).setScale(2, RoundingMode.HALF_UP).toPlainString() + "%";
    }
}
