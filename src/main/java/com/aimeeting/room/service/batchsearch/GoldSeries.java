package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The meeting's gold daily closes in date order, with the few operations a fetch plan may ask for. A date that is
 * not a bar of the series is an error, never replaced by a neighbouring day.
 */
public final class GoldSeries {

    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");
    /** Same rule as GoldMeetingDomain: the session a moment belongs to is the date seven hours before it in Beijing. */
    private static final int SESSION_ROLLOVER_HOURS = 7;

    private final List<String> dates;
    private final double[] closes;
    private final String label;
    private final Map<String, Integer> index = new HashMap<>();

    public GoldSeries(List<String> dates, List<Double> closes, String label) {
        if (dates.size() != closes.size()) throw new IllegalArgumentException("dates and closes differ in length");
        this.dates = List.copyOf(dates);
        this.closes = new double[closes.size()];
        for (int i = 0; i < closes.size(); i++) {
            this.closes[i] = closes.get(i);
            index.put(dates.get(i), i);
        }
        this.label = label;
    }

    public String label() {
        return label;
    }

    public String lastDate() {
        return dates.isEmpty() ? null : dates.get(dates.size() - 1);
    }

    /** Only bars already final at the cutoff: a bar dated D counts from 07:00 Beijing time on D+1. */
    public GoldSeries settledAt(ZonedDateTime cutoff) {
        String session = cutoff.withZoneSameInstant(MARKET_ZONE).minusHours(SESSION_ROLLOVER_HOURS).toLocalDate().toString();
        List<String> keptDates = new ArrayList<>();
        List<Double> keptCloses = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            if (dates.get(i).compareTo(session) < 0) {
                keptDates.add(dates.get(i));
                keptCloses.add(closes[i]);
            }
        }
        return new GoldSeries(keptDates, keptCloses, label);
    }

    public double close(String date) {
        return closes[indexOf(date)];
    }

    public double lag(int n, String end) {
        return closes[lagIndex(n, end)];
    }

    public double mean(int n, String end, boolean includeEnd) {
        int[] w = window(n, end, includeEnd);
        double sum = 0;
        for (int i = w[0]; i <= w[1]; i++) sum += closes[i];
        return sum / n;
    }

    public double max(int n, String end, boolean includeEnd) {
        int[] w = window(n, end, includeEnd);
        double best = Double.NEGATIVE_INFINITY;
        for (int i = w[0]; i <= w[1]; i++) best = Math.max(best, closes[i]);
        return best;
    }

    public double min(int n, String end, boolean includeEnd) {
        int[] w = window(n, end, includeEnd);
        double best = Double.POSITIVE_INFINITY;
        for (int i = w[0]; i <= w[1]; i++) best = Math.min(best, closes[i]);
        return best;
    }

    /** Sample standard deviation of the last n daily log returns up to the end day, times the square root of 252. */
    public double vol(int n, String end) {
        if (n < 2) throw new PlanException("波动率至少需要 2 个日收益率");
        int last = indexOf(end);
        if (last - n < 0) throw new PlanException(end + " 之前不足 " + (n + 1) + " 个收盘价，算不出 " + n + " 日波动率");
        double[] r = new double[n];
        double mean = 0;
        for (int k = 0; k < n; k++) {
            r[k] = Math.log(closes[last - n + k + 1] / closes[last - n + k]);
            mean += r[k];
        }
        mean /= n;
        double ss = 0;
        for (double x : r) ss += (x - mean) * (x - mean);
        return Math.sqrt(ss / (n - 1)) * Math.sqrt(252);
    }

    /** Share of rolling h-day returns C(t+h)/C(t)-1 with both ends inside [from, to] that satisfy "return cmp x". */
    public double windowShare(int h, String from, String to, String cmp, double x) {
        checkDate(from);
        checkDate(to);
        if (!"<".equals(cmp) && !"<=".equals(cmp) && !">".equals(cmp) && !">=".equals(cmp)) {
            throw new PlanException("窗口占比的比较符只能是 < <= > >=，不是“" + cmp + "”");
        }
        if (h < 1) throw new PlanException("窗口长度必须为正整数");
        if (lastDate() == null || to.compareTo(lastDate()) > 0) {
            throw new PlanException("样本终点 " + to + " 晚于序列最后一个已收盘交易日 " + lastDate());
        }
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
            double ret = closes[i + h] / closes[i] - 1;
            boolean hit = "<".equals(cmp) ? ret < x : "<=".equals(cmp) ? ret <= x : ">".equals(cmp) ? ret > x : ret >= x;
            if (hit) hits++;
        }
        return (double) hits / windows;
    }

    /** Number of windows and the first and last dates of the sample, for the recipe text. */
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
            throw new PlanException(date + " 晚于系统金价序列在截止时点前最后一个已收盘交易日 " + lastDate());
        }
        throw new PlanException("系统金价序列里没有 " + date + " 这一天（不是交易日）");
    }

    private static void checkDate(String date) {
        try {
            LocalDate.parse(date);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new PlanException("日期格式不对：" + date);
        }
    }
}
