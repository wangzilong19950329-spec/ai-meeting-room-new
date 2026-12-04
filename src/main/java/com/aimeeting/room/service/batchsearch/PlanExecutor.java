package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Executes a "data" fetch plan: fetches every input from the meeting's gold series or the Treasury curves, applies
 * the time rules, evaluates the formula and writes the recipe in plain language. Any problem is a PlanException and
 * the question goes back to search; nothing is ever substituted (another date, another column).
 *
 * Time rules: gold bar D counts once final (07:00 Beijing on D+1, the system's rule for F-1/F-2); Treasury row D is
 * the New York Fed's quote at about 15:30 New York time (published by about 18:00), so it counts when D 15:30 New
 * York time is not after the cutoff.
 */
public final class PlanExecutor {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final LocalTime TREASURY_QUOTE_TIME = LocalTime.of(15, 30);
    private static final int MAX_DAYS = 5000;
    private static final String TREASURY_LABEL = "美国财政部每日国债收益率曲线";

    private final OfficialSeriesSource official;
    private final GoldSeriesSource gold;
    private final ZonedDateTime cutoff;
    private GoldSeries settledGold;
    private final Map<String, Map<LocalDate, Map<String, Double>>> treasury = new HashMap<>();

    public PlanExecutor(OfficialSeriesSource official, GoldSeriesSource gold, ZonedDateTime cutoff) {
        this.official = Objects.requireNonNull(official, "official");
        this.gold = gold;
        this.cutoff = Objects.requireNonNull(cutoff, "cutoff");
    }

    public PlanResult execute(FetchPlan plan) {
        if (plan == null) throw new PlanException("没有这道题的取数单");
        if (!"data".equals(plan.route())) throw new PlanException("取数单的路线是 " + plan.route() + "，不是 data");
        if (plan.inputs().isEmpty()) throw new PlanException("取数单没有输入");
        PlanFormula formula = PlanFormula.parse(plan.formula(), plan.inputs().keySet());
        Map<String, Double> values = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        Set<String> sources = new LinkedHashSet<>();
        String lastDate = null;
        for (Map.Entry<String, JSONObject> input : plan.inputs().entrySet()) {
            Fetched f = fetch(input.getValue());
            values.put(input.getKey(), f.value);
            lines.add(input.getKey() + " = " + f.text + "：" + number(f.value));
            sources.add(f.source);
            if (lastDate == null || f.date.compareTo(lastDate) > 0) lastDate = f.date;
        }
        double value = formula.evaluate(values);
        lines.add("结果 = " + plan.formula() + " = " + number(value) + (plan.unit().isEmpty() ? "" : "，单位：" + plan.unit()));
        return new PlanResult(value, String.join("\n", lines), String.join("；", sources), lastDate);
    }

    static String number(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static final class Fetched {
        final double value;
        final String text;
        final String source;
        final String date;

        Fetched(double value, String text, String source, String date) {
            this.value = value;
            this.text = text;
            this.source = source;
            this.date = date;
        }
    }

    private Fetched fetch(JSONObject spec) {
        String src = spec.getString("src");
        if ("gold".equals(src)) return gold(spec);
        if ("treasury_nominal".equals(src) || "treasury_real".equals(src)) return treasury(spec, "treasury_real".equals(src));
        if ("cftc_gold".equals(src) || "bls".equals(src)) {
            throw new PlanException("程序暂时还不能执行 " + src + " 取数（目前只接了系统金价序列和财政部收益率曲线）");
        }
        throw new PlanException("取数目录里没有数据源 " + src);
    }

    private Fetched gold(JSONObject spec) {
        GoldSeries s = settledGold();
        String op = spec.getString("op");
        if ("close".equals(op)) {
            String date = date(spec, "date");
            return new Fetched(s.close(date), "系统金价 " + date + " 收盘价", s.label(), date);
        }
        if ("lag".equals(op)) {
            int n = days(spec, "n");
            String end = date(spec, "end");
            String at = s.lagDate(n, end);
            return new Fetched(s.lag(n, end), "系统金价 " + end + " 之前第 " + n + " 个交易日（" + at + "）的收盘价", s.label(), at);
        }
        if ("mean".equals(op) || "max".equals(op) || "min".equals(op)) {
            int n = days(spec, "n");
            String end = date(spec, "end");
            boolean includeEnd = includeEnd(spec);
            String[] span = s.windowDates(n, end, includeEnd);
            double v = "mean".equals(op) ? s.mean(n, end, includeEnd) : "max".equals(op) ? s.max(n, end, includeEnd) : s.min(n, end, includeEnd);
            String what = "mean".equals(op) ? "平均值" : "max".equals(op) ? "最高值" : "最低值";
            String where = includeEnd ? "截至 " + end + "（含当日）最近 " + n + " 个交易日" : end + " 之前（不含当日）" + n + " 个交易日";
            return new Fetched(v, "系统金价" + (includeEnd ? "" : " ") + where + "（" + span[0] + " 至 " + span[1] + "）收盘价的" + what, s.label(), span[1]);
        }
        if ("vol".equals(op)) {
            int n = days(spec, "n");
            String end = date(spec, "end");
            double v = s.vol(n, end);
            return new Fetched(v, "系统金价截至 " + end + " 最近 " + n + " 个日对数收益率的样本标准差×√252（" + s.dateBefore(n, end)
                    + " 至 " + end + "，小数）", s.label(), end);
        }
        if ("window_share".equals(op)) {
            int h = days(spec, "h");
            String from = date(spec, "from");
            String to = date(spec, "to");
            String cmp = spec.getString("cmp");
            Double x = spec.getDouble("x");
            if (x == null) throw new PlanException("窗口占比缺少阈值 x");
            double v = s.windowShare(h, from, to, cmp, x);
            String[] span = s.sampleSpan(h, from, to);
            return new Fetched(v, "按 F-2 口径，" + span[0] + " 至 " + span[1] + " 内滚动 " + h + " 个交易日收益率 " + cmp + " "
                    + number(x * 100) + "% 的窗口占比（共 " + span[2] + " 个窗口，小数）", s.label(), span[1]);
        }
        throw new PlanException("系统金价序列没有运算 " + op);
    }

    private GoldSeries settledGold() {
        if (settledGold != null) return settledGold;
        if (gold == null) throw new PlanException("本次会议没有系统金价序列");
        GoldSeries loaded;
        try {
            loaded = gold.load();
        } catch (RuntimeException e) {
            throw new PlanException("系统金价序列取数失败：" + e.getMessage());
        }
        if (loaded == null) throw new PlanException("系统金价序列为空");
        settledGold = loaded.settledAt(cutoff);
        return settledGold;
    }

    private Fetched treasury(JSONObject spec, boolean real) {
        String curve = real ? "财政部实际（通胀保值）国债收益率曲线" : "财政部名义国债收益率曲线";
        String wanted = spec.getString("col");
        String raw = spec.getString("date");
        if (wanted == null || raw == null) throw new PlanException(curve + "取数缺少 col 或 date");
        if ("latest".equals(raw)) {
            int year = cutoff.withZoneSameInstant(NEW_YORK).getYear();
            for (int y = year; y >= year - 1; y--) {
                LocalDate best = null;
                Map<LocalDate, Map<String, Double>> rows = treasuryYear(real, y);
                String col = column(rows, wanted, curve);
                for (Map.Entry<LocalDate, Map<String, Double>> row : rows.entrySet()) {
                    if (usable(row.getKey()) && row.getValue().get(col) != null && (best == null || row.getKey().isAfter(best))) {
                        best = row.getKey();
                    }
                }
                if (best != null) {
                    return new Fetched(rows.get(best).get(col), curve + " " + wanted + "，截止时点前最新一天 " + best + "，单位 %",
                            TREASURY_LABEL, best.toString());
                }
            }
            throw new PlanException(curve + "在截止时点前没有可用数据");
        }
        LocalDate day = LocalDate.parse(date(spec, "date"));
        if (!usable(day)) {
            throw new PlanException(curve + " " + day + " 的值（纽约时间 15:30 报价）晚于截止时点 " + PlanPrompts.cutoffText(cutoff));
        }
        Map<LocalDate, Map<String, Double>> rows = treasuryYear(real, day.getYear());
        String col = column(rows, wanted, curve);
        Map<String, Double> row = rows.get(day);
        if (row == null || row.get(col) == null) {
            throw new PlanException(curve + "没有 " + day + " 这一天的 " + wanted + " 数据（不是交易日或尚未发布）");
        }
        return new Fetched(row.get(col), curve + " " + wanted + "，" + day + "，单位 %", TREASURY_LABEL, day.toString());
    }

    private boolean usable(LocalDate day) {
        return !day.atTime(TREASURY_QUOTE_TIME).atZone(NEW_YORK).isAfter(cutoff);
    }

    private Map<LocalDate, Map<String, Double>> treasuryYear(boolean real, int year) {
        String key = (real ? "real-" : "nominal-") + year;
        Map<LocalDate, Map<String, Double>> rows = treasury.get(key);
        if (rows != null) return rows;
        try {
            rows = TreasuryCsv.parse(official.treasuryCsv(real, year));
        } catch (RuntimeException e) {
            throw new PlanException("财政部收益率曲线取数失败（" + year + "）：" + e.getMessage());
        }
        treasury.put(key, rows);
        return rows;
    }

    /** Matches "10 Yr", "10 YR", "10YR" or "10 Year" to the CSV's own header. */
    private static String column(Map<LocalDate, Map<String, Double>> rows, String wanted, String curve) {
        String target = normalize(wanted);
        for (Map<String, Double> row : rows.values()) {
            for (String header : row.keySet()) {
                if (normalize(header).equals(target)) return header;
            }
        }
        throw new PlanException(curve + "没有 " + wanted + " 这一列");
    }

    private static String normalize(String col) {
        return col.toUpperCase().replace(" ", "").replace("YEAR", "YR").replace("MONTH", "MO");
    }

    private static String date(JSONObject spec, String key) {
        String value = spec.getString(key);
        try {
            LocalDate.parse(value);
            return value;
        } catch (DateTimeParseException | NullPointerException e) {
            throw new PlanException("取数单的 " + key + " 不是 YYYY-MM-DD 日期：" + value);
        }
    }

    private static int days(JSONObject spec, String key) {
        Object raw = spec.get(key);
        if (!(raw instanceof Number)) throw new PlanException("取数单缺少整数参数 " + key);
        double d = ((Number) raw).doubleValue();
        if (d != Math.rint(d) || d < 1 || d > MAX_DAYS) throw new PlanException("参数 " + key + " 必须是 1 到 " + MAX_DAYS + " 的整数：" + raw);
        return (int) d;
    }

    private static boolean includeEnd(JSONObject spec) {
        Object raw = spec.get("include_end");
        if (raw == null) return true;
        if (raw instanceof Boolean) return (Boolean) raw;
        throw new PlanException("include_end 只能是 true 或 false：" + raw);
    }
}
