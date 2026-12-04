package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.OfficialSeriesQuery.Kind;
import com.aimeeting.room.service.batchsearch.Verification.Status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies a searched {@link BatchAnswer} against official data fetched from {@link OfficialSeriesSource}.
 */
public final class OfficialSeriesVerifier {

    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern CN_YEAR_MONTH = Pattern.compile("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月");
    private static final Pattern ISO_YEAR_MONTH = Pattern.compile("(\\d{4})-(\\d{2})");

    private OfficialSeriesVerifier() {
    }

    public static Verification verify(OfficialSeriesQuery query, BatchAnswer answer, OfficialSeriesSource source) {
        if (query == null || answer == null || answer.notFound()) {
            return unavailable("无有效检索结果");
        }
        Double searched = AnswerNumbers.first(answer.value());
        if (searched == null) {
            return unavailable("无法从检索答案中提取数值: " + answer.value());
        }

        try {
            switch (query.kind()) {
                case TREASURY_REAL:
                case TREASURY_NOMINAL:
                case TREASURY_BREAKEVEN:
                    return verifyTreasury(query, searched, source);
                case CFTC_GOLD_MM_LONG:
                case CFTC_GOLD_MM_SHORT:
                case CFTC_GOLD_MM_NET_CHANGE:
                case CFTC_GOLD_MM_NET_SHARE:
                    return verifyCftc(query, answer, searched, source);
                case BLS_UNEMPLOYMENT:
                    return verifyBlsUnemployment(answer, searched, source);
                case BLS_PAYROLL_CHANGE:
                    return verifyBlsPayrollChange(answer, searched, source);
                default:
                    return unavailable("未知官方序列类型: " + query.kind());
            }
        } catch (RuntimeException e) {
            return unavailable("官方数据获取或解析失败: " + e.getMessage());
        }
    }

    private static Verification verifyTreasury(OfficialSeriesQuery query, double searched, OfficialSeriesSource source) {
        LocalDate end = query.end();
        if (end == null) {
            return unavailable("缺少截止日期");
        }
        LocalDate start = query.start();
        Map<String, Map<LocalDate, Map<String, Double>>> cache = new HashMap<>();

        if (start == null) {
            Double endVal = loadTreasuryPoint(query.kind(), query.tenorYears(), end, source, cache);
            if (endVal == null) {
                return unavailable("官方收益率缺少日期 " + end);
            }
            return compare(searched, endVal, 0.005);
        }

        Double startVal = loadTreasuryPoint(query.kind(), query.tenorYears(), start, source, cache);
        Double endVal = loadTreasuryPoint(query.kind(), query.tenorYears(), end, source, cache);
        if (startVal == null || endVal == null) {
            return unavailable("官方收益率缺少区间端点: " + start + " .. " + end);
        }
        double bpChange = (double) Math.round((endVal - startVal) * 100.0);
        return compare(searched, bpChange == 0.0 ? 0.0 : bpChange, 1.0);
    }

    private static Double loadTreasuryPoint(
            Kind kind,
            int tenorYears,
            LocalDate date,
            OfficialSeriesSource source,
            Map<String, Map<LocalDate, Map<String, Double>>> cache) {
        if (kind == Kind.TREASURY_REAL) {
            return lookupColumn(loadTreasuryTable(true, date.getYear(), source, cache), date, tenorYears + " YR");
        }
        if (kind == Kind.TREASURY_NOMINAL) {
            return lookupColumn(loadTreasuryTable(false, date.getYear(), source, cache), date, tenorYears + " Yr");
        }
        Double nomVal = lookupColumn(loadTreasuryTable(false, date.getYear(), source, cache), date, tenorYears + " Yr");
        Double realVal = lookupColumn(loadTreasuryTable(true, date.getYear(), source, cache), date, tenorYears + " YR");
        if (nomVal == null || realVal == null) {
            return null;
        }
        return BigDecimal.valueOf(nomVal).subtract(BigDecimal.valueOf(realVal)).doubleValue();
    }

    private static Map<LocalDate, Map<String, Double>> loadTreasuryTable(
            boolean real,
            int year,
            OfficialSeriesSource source,
            Map<String, Map<LocalDate, Map<String, Double>>> cache) {
        String key = (real ? "R:" : "N:") + year;
        return cache.computeIfAbsent(key, k -> TreasuryCsv.parse(source.treasuryCsv(real, year)));
    }

    private static Double lookupColumn(Map<LocalDate, Map<String, Double>> table, LocalDate date, String column) {
        Map<String, Double> row = table.get(date);
        return row != null ? row.get(column) : null;
    }

    private static Verification verifyCftc(
            OfficialSeriesQuery query, BatchAnswer answer, double searched, OfficialSeriesSource source) {
        if (query.kind() == Kind.CFTC_GOLD_MM_NET_CHANGE) {
            LocalDate start = query.start();
            LocalDate end = query.end();
            if (start == null || end == null) {
                return unavailable("缺少CFTC区间日期");
            }
            Map<LocalDate, CftcRow> rows = indexCftc(source.cftcGoldJson(start, end));
            CftcRow startRow = rows.get(start);
            CftcRow endRow = rows.get(end);
            if (startRow == null || endRow == null) {
                return unavailable("CFTC官方数据缺少日期: " + start + " .. " + end);
            }
            long startNet = startRow.managedMoneyLong() - startRow.managedMoneyShort();
            long endNet = endRow.managedMoneyLong() - endRow.managedMoneyShort();
            double official = (double) (endNet - startNet);
            return compare(searched, official == 0.0 ? 0.0 : official, 1e-6);
        }

        LocalDate reportDate = extractFirstDate(answer.period());
        if (reportDate == null) {
            return unavailable("回答时期中未包含CFTC统计日期: " + answer.period());
        }
        Map<LocalDate, CftcRow> rows = indexCftc(source.cftcGoldJson(reportDate, reportDate));
        CftcRow row = rows.get(reportDate);
        if (row == null) {
            return unavailable("CFTC官方数据缺少统计日 " + reportDate);
        }

        if (query.kind() == Kind.CFTC_GOLD_MM_LONG) {
            return compare(searched, (double) row.managedMoneyLong(), 1e-6);
        }
        if (query.kind() == Kind.CFTC_GOLD_MM_SHORT) {
            return compare(searched, (double) row.managedMoneyShort(), 1e-6);
        }
        if (row.openInterest() <= 0) {
            return unavailable("CFTC总未平仓合约数无效: " + row.openInterest());
        }
        long net = row.managedMoneyLong() - row.managedMoneyShort();
        double share = net * 100.0 / row.openInterest();
        return compare(searched, share, 0.01);
    }

    private static Map<LocalDate, CftcRow> indexCftc(String json) {
        Map<LocalDate, CftcRow> map = new HashMap<>();
        for (CftcRow row : CftcGold.parse(json)) {
            map.put(row.reportDate(), row);
        }
        return map;
    }

    private static Verification verifyBlsUnemployment(
            BatchAnswer answer, double searched, OfficialSeriesSource source) {
        YearMonth month = extractYearMonth(answer.period());
        if (month == null) {
            return unavailable("回答时期中未包含统计月份: " + answer.period());
        }
        Map<YearMonth, Double> series = BlsSeries.parse(source.blsJson("LNS14000000"));
        Double official = series.get(month);
        if (official == null) {
            return unavailable("BLS LNS14000000 缺少月份 " + month);
        }
        return compare(searched, official, 0.05);
    }

    private static Verification verifyBlsPayrollChange(
            BatchAnswer answer, double searched, OfficialSeriesSource source) {
        YearMonth month = extractYearMonth(answer.period());
        if (month == null) {
            return unavailable("回答时期中未包含统计月份: " + answer.period());
        }
        Map<YearMonth, Double> series = BlsSeries.parse(source.blsJson("CES0000000001"));
        Double current = series.get(month);
        Double previous = series.get(month.minusMonths(1));
        if (current == null || previous == null) {
            return unavailable("BLS CES0000000001 缺少月份 " + month + " 或上月数据");
        }
        double officialThousands = current - previous;
        double normalizedSearched = normalizeToThousands(searched, answer.unit());
        return compare(normalizedSearched, officialThousands == 0.0 ? 0.0 : officialThousands, 1e-6);
    }

    private static double normalizeToThousands(double value, String unit) {
        if (unit == null) {
            return value;
        }
        if (unit.contains("万人")) {
            return value * 10.0;
        }
        if (unit.contains("千")) {
            return value;
        }
        if (unit.contains("人")) {
            return value / 1000.0;
        }
        return value;
    }

    private static LocalDate extractFirstDate(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = ISO_DATE.matcher(text);
        return matcher.find() ? LocalDate.parse(matcher.group(1)) : null;
    }

    private static YearMonth extractYearMonth(String text) {
        if (text == null) {
            return null;
        }
        Matcher cnMatcher = CN_YEAR_MONTH.matcher(text);
        if (cnMatcher.find()) {
            int year = Integer.parseInt(cnMatcher.group(1));
            int month = Integer.parseInt(cnMatcher.group(2));
            if (month >= 1 && month <= 12) {
                return YearMonth.of(year, month);
            }
        }
        Matcher isoMatcher = ISO_YEAR_MONTH.matcher(text);
        if (isoMatcher.find()) {
            int year = Integer.parseInt(isoMatcher.group(1));
            int month = Integer.parseInt(isoMatcher.group(2));
            if (month >= 1 && month <= 12) {
                return YearMonth.of(year, month);
            }
        }
        return null;
    }

    private static Verification compare(double searched, double official, double tolerance) {
        double normalizedOfficial = official == 0.0 ? 0.0 : official;
        boolean matched = Math.abs(searched - normalizedOfficial) <= tolerance;
        String searchedText = formatNumber(searched);
        String officialText = formatNumber(normalizedOfficial);
        if (matched) {
            return new Verification(Status.MATCH, normalizedOfficial,
                    "核对一致（检索 " + searchedText + "，官方 " + officialText + "）");
        }
        return new Verification(Status.MISMATCH, normalizedOfficial,
                "数值不一致：检索 " + searchedText + "，官方 " + officialText);
    }

    private static Verification unavailable(String note) {
        return new Verification(Status.UNAVAILABLE, null, note);
    }

    static String formatNumber(double value) {
        if (value == 0.0) {
            return "0";
        }
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
