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
 * Executes a "data" fetch plan: fetches every input (the meeting's own daily series, another quote, the Treasury
 * curves, CFTC reports or BLS series), applies
 * the time rules, evaluates the formula and writes the recipe in plain language. Any problem is a PlanException and
 * the question goes back to search; nothing is ever substituted (another date, another column).
 *
 * Time rules: gold bar D counts once final (07:00 Beijing on D+1, the system's rule for F-1/F-2); Treasury row D is
 * the New York Fed's quote at about 15:30 New York time (published by about 18:00), so it counts when D 15:30 New
 * York time is not after the cutoff; a CFTC report counts when its release time in the CFTC API (":created_at",
 * holiday shifts included) is not after the cutoff; BLS has no release times in its API, so a BLS value counts only
 * when no BLS release moment (08:30 or 10:00 New York time on a weekday) lies between the cutoff and the fetch, which
 * in practice means a live meeting (user's decision, 2026-12-04).
 */
public final class PlanExecutor {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final LocalTime TREASURY_QUOTE_TIME = LocalTime.of(15, 30);
    private static final int MAX_DAYS = 5000;
    private static final String TREASURY_LABEL = "美国财政部每日国债收益率曲线";
    private static final LocalTime[] BLS_RELEASE_TIMES = {LocalTime.of(8, 30), LocalTime.of(10, 0)};
    private static final java.time.format.DateTimeFormatter MINUTE = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Map<String, String> CFTC_LABELS = Map.of(
            "disaggregated", "分项持仓报告（仅期货）",
            "tff", "金融期货交易者报告（仅期货）",
            "legacy", "传统报告（仅期货）");

    private final OfficialSeriesSource official;
    private final SeriesSource series;
    private final QuoteSource quotes;
    private final ZonedDateTime cutoff;
    private final java.time.Clock clock;
    private DailySeries settledSeries;
    private final Map<String, DailySeries> settledQuotes = new HashMap<>();
    private final Map<String, com.alibaba.fastjson.JSONArray> cftcRows = new HashMap<>();
    private final Map<String, LinkedHashMap<String, Double>> blsSeries = new HashMap<>();
    private final Map<String, Map<LocalDate, Map<String, Double>>> treasury = new HashMap<>();

    public PlanExecutor(OfficialSeriesSource official, SeriesSource series, ZonedDateTime cutoff) {
        this(official, series, null, cutoff, java.time.Clock.systemUTC());
    }

    public PlanExecutor(OfficialSeriesSource official, SeriesSource series, ZonedDateTime cutoff, java.time.Clock clock) {
        this(official, series, null, cutoff, clock);
    }

    /**
     * The meeting's own series (gold or the meeting's stock), other quotes (null when none) and the clock that says
     * when the program fetches, which only the BLS rule needs.
     */
    public PlanExecutor(OfficialSeriesSource official, SeriesSource series, QuoteSource quotes, ZonedDateTime cutoff, java.time.Clock clock) {
        this.official = Objects.requireNonNull(official, "official");
        this.series = series;
        this.quotes = quotes;
        this.cutoff = Objects.requireNonNull(cutoff, "cutoff");
        this.clock = Objects.requireNonNull(clock, "clock");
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
        Map<String, String> blsPeriods = new HashMap<>();
        for (Map.Entry<String, JSONObject> input : plan.inputs().entrySet()) {
            Fetched f = fetch(input.getKey(), input.getValue(), blsPeriods);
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

    private Fetched fetch(String name, JSONObject spec, Map<String, String> blsPeriods) {
        String src = spec.getString("src");
        // "gold" is the old name of "series", kept so router replies written before 2026-12-05 still run
        if ("series".equals(src) || "gold".equals(src)) return bars(spec, settledSeries());
        if ("quote".equals(src)) return bars(spec, settledQuote(spec));
        if ("treasury_nominal".equals(src) || "treasury_real".equals(src)) return treasury(spec, "treasury_real".equals(src));
        if ("cftc".equals(src)) return cftc(spec);
        if ("bls".equals(src)) return bls(name, spec, blsPeriods);
        throw new PlanException("取数目录里没有数据源 " + src);
    }

    private Fetched cftc(JSONObject spec) {
        String dataset = spec.getString("dataset");
        Object rawContract = spec.get("contract");
        String contract = rawContract instanceof Number ? String.format("%06d", ((Number) rawContract).longValue())
                : rawContract == null ? null : String.valueOf(rawContract).trim();
        String field = spec.getString("field");
        String date = spec.getString("date");
        if (dataset == null || contract == null || contract.isEmpty() || field == null || date == null) {
            throw new PlanException("CFTC 取数缺少 dataset、contract、field 或 date");
        }
        String label = CFTC_LABELS.get(dataset);
        if (label == null) throw new PlanException("CFTC 没有数据集 " + dataset + "（只有 disaggregated、tff、legacy）");
        boolean latest = "latest".equals(date);
        LocalDate day = latest ? null : LocalDate.parse(date(spec, "date"));
        LocalDate cutDay = cutoff.withZoneSameInstant(NEW_YORK).toLocalDate();
        LocalDate from = latest ? cutDay.minusDays(70) : day;
        LocalDate to = latest ? cutDay : day;
        com.alibaba.fastjson.JSONArray rows = cftcRows(dataset, contract, from, to);
        JSONObject chosen = null;
        java.time.Instant chosenRelease = null;
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String reportDay = String.valueOf(row.get("report_date_as_yyyy_mm_dd"));
            if (reportDay.length() < 10) continue;
            reportDay = reportDay.substring(0, 10);
            java.time.Instant release = release(row);
            if (!latest) {
                if (!reportDay.equals(day.toString())) continue;
                if (release == null) throw new PlanException("CFTC " + day + " 这一期没有发布时间，无法判断是否在截止前公布");
                if (release.isAfter(cutoff.toInstant())) {
                    throw new PlanException("CFTC " + day + " 这一期报告发布于纽约时间 " + nyMinute(release) + "，晚于截止时点 "
                            + PlanPrompts.cutoffText(cutoff));
                }
                chosen = row;
                chosenRelease = release;
                break;
            }
            if (release != null && !release.isAfter(cutoff.toInstant())
                    && (chosen == null || reportDay.compareTo(String.valueOf(chosen.get("report_date_as_yyyy_mm_dd")).substring(0, 10)) > 0)) {
                chosen = row;
                chosenRelease = release;
            }
        }
        if (chosen == null) {
            throw new PlanException(latest ? "CFTC 合约 " + contract + " 在截止时点前 70 天内没有已发布的" + label
                    : "CFTC " + label + "没有合约 " + contract + " 在 " + day + " 的报告（不是持仓日或合约代码不对）");
        }
        Object raw = chosen.get(field);
        if (raw == null) throw new PlanException("CFTC " + label + "没有字段 " + field);
        double value;
        try {
            value = Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new PlanException("CFTC 字段 " + field + " 不是数值：" + raw);
        }
        String reportDay = String.valueOf(chosen.get("report_date_as_yyyy_mm_dd")).substring(0, 10);
        String market = chosen.getString("market_and_exchange_names");
        return new Fetched(value, "CFTC " + label + " " + (market == null ? "" : market) + "（合约 " + contract + "），" + field
                + "，持仓日 " + reportDay + (latest ? "（截止时点前已发布的最新一期）" : "") + "，纽约时间 " + nyMinute(chosenRelease) + " 发布",
                "CFTC 持仓报告（" + label + "）", reportDay);
    }

    private com.alibaba.fastjson.JSONArray cftcRows(String dataset, String contract, LocalDate from, LocalDate to) {
        String key = dataset + "|" + contract + "|" + from + "|" + to;
        com.alibaba.fastjson.JSONArray rows = cftcRows.get(key);
        if (rows != null) return rows;
        try {
            rows = com.alibaba.fastjson.JSON.parseArray(official.cftcJson(dataset, contract, from, to));
        } catch (RuntimeException e) {
            throw new PlanException("CFTC 取数失败：" + e.getMessage());
        }
        if (rows == null) rows = new com.alibaba.fastjson.JSONArray();
        cftcRows.put(key, rows);
        return rows;
    }

    private static java.time.Instant release(JSONObject row) {
        String raw = row.getString(":created_at");
        if (raw == null) return null;
        try {
            return java.time.Instant.parse(raw);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String nyMinute(java.time.Instant at) {
        return at.atZone(NEW_YORK).format(MINUTE);
    }

    private Fetched bls(String name, JSONObject spec, Map<String, String> blsPeriods) {
        checkBlsLive();
        String series = spec.getString("series");
        String period = spec.getString("period");
        if (series == null || series.isBlank() || period == null || period.isBlank()) throw new PlanException("BLS 取数缺少 series 或 period");
        LinkedHashMap<String, Double> data = blsData(series.trim());
        List<String> labels = new ArrayList<>(data.keySet());
        String label;
        if ("latest".equals(period)) {
            label = labels.get(0);
        } else if (period.matches("latest-\\d+")) {
            int k = Integer.parseInt(period.substring("latest-".length()));
            if (k >= labels.size()) throw new PlanException("BLS 序列 " + series + " 没有最新一期往前第 " + k + " 期");
            label = labels.get(k);
        } else if (period.startsWith("same_as:")) {
            label = blsPeriods.get(period.substring("same_as:".length()).trim());
            if (label == null) throw new PlanException("same_as 引用的 " + period.substring(8) + " 不是前面已取的 BLS 输入");
        } else if (period.matches("\\d{4}(-\\d{2}|-Q[1-4])?")) {
            label = period;
        } else {
            throw new PlanException("BLS 统计期写法不认识：" + period);
        }
        Double value = data.get(label);
        if (value == null) throw new PlanException("BLS 序列 " + series + " 没有 " + label + " 这一期");
        blsPeriods.put(name, label);
        return new Fetched(value, "BLS 序列 " + series + "，统计期 " + label + "（纽约时间 " + ZonedDateTime.now(clock).withZoneSameInstant(NEW_YORK).format(MINUTE)
                + " 实时取数，截止后尚无新发布）", "美国劳工统计局 BLS 接口", label);
    }

    /** No BLS release moment may lie between the cutoff and now, or the API's current value could postdate the cutoff. */
    private void checkBlsLive() {
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(NEW_YORK);
        ZonedDateTime cut = cutoff.withZoneSameInstant(NEW_YORK);
        if (!now.isAfter(cut)) return;
        for (LocalDate d = cut.toLocalDate(); !d.isAfter(now.toLocalDate()); d = d.plusDays(1)) {
            java.time.DayOfWeek w = d.getDayOfWeek();
            if (w == java.time.DayOfWeek.SATURDAY || w == java.time.DayOfWeek.SUNDAY) continue;
            for (LocalTime t : BLS_RELEASE_TIMES) {
                ZonedDateTime moment = d.atTime(t).atZone(NEW_YORK);
                if (moment.isAfter(cut) && !moment.isAfter(now)) {
                    throw new PlanException("BLS 只能在实时会议里取数：截止时点 " + cut.format(MINUTE) + " 之后已经过了 BLS 发布时刻 "
                            + moment.format(MINUTE) + "（纽约时间），接口里的值可能是截止后才公布的");
                }
            }
        }
    }

    private LinkedHashMap<String, Double> blsData(String series) {
        LinkedHashMap<String, Double> data = blsSeries.get(series);
        if (data != null) return data;
        try {
            data = BlsSeries.periods(official.blsJson(series));
        } catch (RuntimeException e) {
            throw new PlanException("BLS 取数失败（" + series + "）：" + e.getMessage());
        }
        if (data.isEmpty()) throw new PlanException("BLS 序列 " + series + " 没有数据");
        blsSeries.put(series, data);
        return data;
    }

    private static final Map<String, String> FIELD_NAMES = Map.of(
            "close", "收盘价", "open", "开盘价", "high", "最高价", "low", "最低价",
            "volume", "成交量", "amount", "成交额", "turnover", "换手率");

    /** An operation on one field of a daily series: the meeting's own series or another quote. */
    private Fetched bars(JSONObject spec, DailySeries s) {
        String op = spec.getString("op");
        String field = spec.getString("field") == null || spec.getString("field").isBlank() ? "close" : spec.getString("field").trim();
        String what = FIELD_NAMES.getOrDefault(field, field);
        String name = s.label();
        if ("close".equals(op)) {
            String date = date(spec, "date");
            return new Fetched(s.value(field, date), name + " " + date + " " + what, name, date);
        }
        if ("lag".equals(op)) {
            int n = days(spec, "n");
            String end = date(spec, "end");
            String at = s.lagDate(n, end);
            return new Fetched(s.lag(field, n, end), name + " " + end + " 之前第 " + n + " 个交易日（" + at + "）的" + what, name, at);
        }
        if ("mean".equals(op) || "max".equals(op) || "min".equals(op)) {
            int n = days(spec, "n");
            String end = date(spec, "end");
            boolean includeEnd = includeEnd(spec);
            String[] span = s.windowDates(n, end, includeEnd);
            double v = "mean".equals(op) ? s.mean(field, n, end, includeEnd)
                    : "max".equals(op) ? s.max(field, n, end, includeEnd) : s.min(field, n, end, includeEnd);
            String agg = "mean".equals(op) ? "平均值" : "max".equals(op) ? "最高值" : "最低值";
            String where = includeEnd ? "截至 " + end + "（含当日）最近 " + n + " 个交易日" : end + " 之前（不含当日）" + n + " 个交易日";
            return new Fetched(v, name + " " + where + "（" + span[0] + " 至 " + span[1] + "）" + what + "的" + agg, name, span[1]);
        }
        if ("vol".equals(op)) {
            int n = days(spec, "n");
            String end = date(spec, "end");
            double v = s.vol(field, n, end);
            return new Fetched(v, name + " 截至 " + end + " 最近 " + n + " 个日对数收益率（" + what + "）的样本标准差×√252（"
                    + s.dateBefore(n, end) + " 至 " + end + "，小数）", name, end);
        }
        if ("window_share".equals(op)) {
            int h = days(spec, "h");
            String from = date(spec, "from");
            String to = date(spec, "to");
            String cmp = spec.getString("cmp");
            Double x = spec.getDouble("x");
            if (x == null) throw new PlanException("窗口占比缺少阈值 x");
            double v = s.windowShare(field, h, from, to, cmp, x);
            String[] span = s.sampleSpan(h, from, to);
            return new Fetched(v, name + " 按 F-2 口径，" + span[0] + " 至 " + span[1] + " 内滚动 " + h + " 个交易日" + what + "变化 " + cmp + " "
                    + number(x * 100) + "% 的窗口占比（共 " + span[2] + " 个窗口，小数）", name, span[1]);
        }
        throw new PlanException("日线没有运算 " + op);
    }

    private DailySeries settledSeries() {
        if (settledSeries != null) return settledSeries;
        if (series == null) throw new PlanException("本场会议没有系统日线");
        DailySeries loaded;
        try {
            loaded = series.load();
        } catch (RuntimeException e) {
            throw new PlanException("系统日线取数失败：" + e.getMessage());
        }
        if (loaded == null) throw new PlanException("系统日线为空");
        settledSeries = loaded.settledAt(cutoff);
        return settledSeries;
    }

    private DailySeries settledQuote(JSONObject spec) {
        String market = spec.getString("market");
        String code = spec.getString("code");
        if (market == null || code == null) throw new PlanException("行情取数缺少 market 或 code");
        String key = market.trim().toLowerCase(java.util.Locale.ROOT) + ":" + code.trim();
        DailySeries cached = settledQuotes.get(key);
        if (cached != null) return cached;
        if (quotes == null) throw new PlanException("本次没有接其他行情数据源");
        DailySeries loaded;
        try {
            loaded = quotes.daily(market, code);
        } catch (RuntimeException e) {
            throw new PlanException("行情 " + market + ":" + code + " 取数失败：" + e.getMessage());
        }
        if (loaded == null) throw new PlanException("行情 " + market + ":" + code + " 为空");
        DailySeries settled = loaded.settledAt(cutoff);
        settledQuotes.put(key, settled);
        return settled;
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
