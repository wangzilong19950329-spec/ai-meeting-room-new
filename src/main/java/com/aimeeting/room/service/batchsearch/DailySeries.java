package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Daily bars in date order with any number of fields (close, open, high, low, volume …), and the operations a fetch
 * plan may ask for on any field. A date that is not a bar of the series is an error, never replaced by a neighbour.
 * When a bar becomes final is the series' own rule ({@link BarFinality}).
 */
public class DailySeries {

    private final List<String> dates;
    private final Map<String, double[]> fields = new LinkedHashMap<>();
    private final String label;
    private final Map<String, String> notes;
    private final BarFinality finality;
    private final Map<String, Integer> index = new HashMap<>();

    public DailySeries(List<String> dates, Map<String, List<Double>> fields, String label, Map<String, String> notes,
                       BarFinality finality) {
        this.dates = List.copyOf(dates);
        for (Map.Entry<String, List<Double>> f : fields.entrySet()) {
            if (f.getValue().size() != dates.size()) throw new IllegalArgumentException("field " + f.getKey() + " differs in length");
            double[] values = new double[dates.size()];
            for (int i = 0; i < values.length; i++) values[i] = f.getValue().get(i) == null ? Double.NaN : f.getValue().get(i);
            this.fields.put(f.getKey(), values);
        }
        for (int i = 0; i < dates.size(); i++) index.put(dates.get(i), i);
        this.label = label;
        this.notes = notes == null ? Collections.emptyMap() : Map.copyOf(notes);
        this.finality = finality;
    }

    /**
     * A series from the daily bar maps the meeting domains fetch (date plus numeric fields such as open, close,
     * volume). Every numeric field becomes a series field; text fields such as the adjustment tag are left out, and so
     * are notes for fields the bars do not have.
     */
    public static DailySeries fromBars(List<Map<String, Object>> bars, String label, Map<String, String> notes,
                                       BarFinality finality) {
        List<Map<String, Object>> rows = new ArrayList<>();
        java.util.LinkedHashSet<String> numeric = new java.util.LinkedHashSet<>();
        for (Map<String, Object> bar : bars) {
            Object date = bar.get("date");
            if (date == null || String.valueOf(date).isBlank()) continue;
            rows.add(bar);
            for (Map.Entry<String, Object> e : bar.entrySet()) {
                if (!"date".equals(e.getKey()) && e.getValue() instanceof Number) numeric.add(e.getKey());
            }
        }
        List<String> dates = new ArrayList<>(rows.size());
        Map<String, List<Double>> fields = new LinkedHashMap<>();
        for (String name : numeric) fields.put(name, new ArrayList<>(rows.size()));
        for (Map<String, Object> bar : rows) {
            dates.add(String.valueOf(bar.get("date")));
            for (String name : numeric) {
                Object v = bar.get(name);
                fields.get(name).add(v instanceof Number ? ((Number) v).doubleValue() : null);
            }
        }
        Map<String, String> kept = new LinkedHashMap<>();
        if (notes != null) {
            for (Map.Entry<String, String> n : notes.entrySet()) {
                if (fields.containsKey(n.getKey())) kept.put(n.getKey(), n.getValue());
            }
        }
        return new DailySeries(dates, fields, label, kept, finality);
    }

    public String label() {
        return label;
    }

    public String lastDate() {
        return dates.isEmpty() ? null : dates.get(dates.size() - 1);
    }

    public Set<String> fieldNames() {
        return Collections.unmodifiableSet(fields.keySet());
    }

    /** One line for the router: what the series is, since when, and which fields it has. */
    public String describe() {
        List<String> parts = new ArrayList<>();
        for (String f : fields.keySet()) {
            String note = notes.get(f);
            parts.add(note == null ? f : f + "（" + note + "）");
        }
        return label + "，" + (dates.isEmpty() ? "（无数据）" : dates.get(0)) + " 起每个交易日一根；字段：" + String.join("、", parts);
    }

    /** Only bars already final at the cutoff, under the series' own rule. */
    public DailySeries settledAt(ZonedDateTime cutoff) {
        List<String> keptDates = new ArrayList<>();
        Map<String, List<Double>> kept = new LinkedHashMap<>();
        for (String f : fields.keySet()) kept.put(f, new ArrayList<>());
        for (int i = 0; i < dates.size(); i++) {
            if (finality != null && finality.finalAt(LocalDate.parse(dates.get(i))).isAfter(cutoff)) continue;
            keptDates.add(dates.get(i));
            for (Map.Entry<String, double[]> f : fields.entrySet()) kept.get(f.getKey()).add(f.getValue()[i]);
        }
        return new DailySeries(keptDates, kept, label, notes, finality);
    }

    public double value(String field, String date) {
        return checked(field(field)[indexOf(date)], field, date);
    }

    public double close(String date) {
        return value("close", date);
    }

    public double lag(String field, int n, String end) {
        int i = lagIndex(n, end);
        return checked(field(field)[i], field, dates.get(i));
    }

    public double lag(int n, String end) {
        return lag("close", n, end);
    }

    public double mean(String field, int n, String end, boolean includeEnd) {
        double[] v = field(field);
        int[] w = window(n, end, includeEnd);
        double sum = 0;
        for (int i = w[0]; i <= w[1]; i++) sum += checked(v[i], field, dates.get(i));
        return sum / n;
    }

    public double mean(int n, String end, boolean includeEnd) {
        return mean("close", n, end, includeEnd);
    }

    public double max(String field, int n, String end, boolean includeEnd) {
        double[] v = field(field);
        int[] w = window(n, end, includeEnd);
        double best = Double.NEGATIVE_INFINITY;
        for (int i = w[0]; i <= w[1]; i++) best = Math.max(best, checked(v[i], field, dates.get(i)));
        return best;
    }

    public double max(int n, String end, boolean includeEnd) {
        return max("close", n, end, includeEnd);
    }

    public double min(String field, int n, String end, boolean includeEnd) {
        double[] v = field(field);
        int[] w = window(n, end, includeEnd);
        double best = Double.POSITIVE_INFINITY;
        for (int i = w[0]; i <= w[1]; i++) best = Math.min(best, checked(v[i], field, dates.get(i)));
        return best;
    }

    public double min(int n, String end, boolean includeEnd) {
        return min("close", n, end, includeEnd);
    }

    /** Sample standard deviation of the last n daily log changes of the field up to the end day, times √252. */
    public double vol(String field, int n, String end) {
        if (n < 2) throw new PlanException("波动率至少需要 2 个日收益率");
        double[] v = field(field);
        int last = indexOf(end);
        if (last - n < 0) throw new PlanException(end + " 之前不足 " + (n + 1) + " 个数据点，算不出 " + n + " 日波动率");
        double[] r = new double[n];
        double mean = 0;
        for (int k = 0; k < n; k++) {
            double a = checked(v[last - n + k], field, dates.get(last - n + k));
            double b = checked(v[last - n + k + 1], field, dates.get(last - n + k + 1));
            if (a <= 0 || b <= 0) throw new PlanException("字段 " + field + " 有非正值，算不了对数收益率");
            r[k] = Math.log(b / a);
            mean += r[k];
        }
        mean /= n;
        double ss = 0;
        for (double x : r) ss += (x - mean) * (x - mean);
        return Math.sqrt(ss / (n - 1)) * Math.sqrt(252);
    }

    public double vol(int n, String end) {
        return vol("close", n, end);
    }

    /** Share of rolling h-day changes F(t+h)/F(t)-1 with both ends inside [from, to] that satisfy "change cmp x". */
    public double windowShare(String field, int h, String from, String to, String cmp, double x) {
        checkDate(from);
        checkDate(to);
        if (!"<".equals(cmp) && !"<=".equals(cmp) && !">".equals(cmp) && !">=".equals(cmp)) {
            throw new PlanException("窗口占比的比较符只能是 < <= > >=，不是“" + cmp + "”");
        }
        if (h < 1) throw new PlanException("窗口长度必须为正整数");
        if (lastDate() == null || to.compareTo(lastDate()) > 0) {
            throw new PlanException("样本终点 " + to + " 晚于序列最后一个已收定交易日 " + lastDate());
        }
        double[] v = field(field);
        int first = -1, last = -1;
        for (int i = 0; i < dates.size(); i++) {
            String d = dates.get(i);
            if (d.compareTo(from) >= 0 && d.compareTo(to) <= 0) {
                if (first < 0) first = i;
                last = i;
            }
        }
        int windows = first < 0 ? 0 : last - first - h + 1;
        if (windows <= 0) throw new PlanException(from + " 至 " + to + " 内没有完整的 " + h + " 日窗口");
        int hits = 0;
        for (int i = first; i + h <= last; i++) {
            double ret = checked(v[i + h], field, dates.get(i + h)) / checked(v[i], field, dates.get(i)) - 1;
            boolean hit = "<".equals(cmp) ? ret < x : "<=".equals(cmp) ? ret <= x : ">".equals(cmp) ? ret > x : ret >= x;
            if (hit) hits++;
        }
        return (double) hits / windows;
    }

    public double windowShare(int h, String from, String to, String cmp, double x) {
        return windowShare("close", h, from, to, cmp, x);
    }

    /** First and last dates of the sample and its number of windows, for the recipe text. */
    String[] sampleSpan(int h, String from, String to) {
        String first = null, last = null;
        int count = 0;
        for (String d : dates) {
            if (d.compareTo(from) >= 0 && d.compareTo(to) <= 0) {
                if (first == null) first = d;
                last = d;
                count++;
            }
        }
        return new String[]{first, last, String.valueOf(Math.max(0, count - h))};
    }

    /** First and last dates of an n-day window, for the recipe text. */
    String[] windowDates(int n, String end, boolean includeEnd) {
        int[] w = window(n, end, includeEnd);
        return new String[]{dates.get(w[0]), dates.get(w[1])};
    }

    String lagDate(int n, String end) {
        return dates.get(lagIndex(n, end));
    }

    String dateBefore(int n, String end) {
        return dates.get(indexOf(end) - n);
    }

    private double[] field(String name) {
        double[] v = fields.get(name);
        if (v == null) throw new PlanException(label + "没有字段 " + name + "（只有 " + String.join("、", fields.keySet()) + "）");
        return v;
    }

    private static double checked(double v, String field, String date) {
        if (Double.isNaN(v)) throw new PlanException(date + " 的 " + field + " 缺数");
        return v;
    }

    private int lagIndex(int n, String end) {
        if (n < 1) throw new PlanException("回看天数必须为正整数");
        int i = indexOf(end) - n;
        if (i < 0) throw new PlanException(end + " 之前不足 " + n + " 个交易日");
        return i;
    }

    private int[] window(int n, String end, boolean includeEnd) {
        if (n < 1) throw new PlanException("窗口长度必须为正整数");
        int i = indexOf(end);
        int from = includeEnd ? i - n + 1 : i - n;
        int to = includeEnd ? i : i - 1;
        if (from < 0) throw new PlanException(end + (includeEnd ? " 及之前" : " 之前") + "不足 " + n + " 个交易日");
        return new int[]{from, to};
    }

    private int indexOf(String date) {
        checkDate(date);
        Integer i = index.get(date);
        if (i != null) return i;
        if (lastDate() == null || date.compareTo(lastDate()) > 0) {
            throw new PlanException(date + " 晚于" + label + "在截止时点前最后一个已收定交易日 " + lastDate());
        }
        throw new PlanException(label + "里没有 " + date + " 这一天（不是交易日）");
    }

    private static void checkDate(String date) {
        try {
            LocalDate.parse(date);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new PlanException("日期格式不对：" + date);
        }
    }
}
