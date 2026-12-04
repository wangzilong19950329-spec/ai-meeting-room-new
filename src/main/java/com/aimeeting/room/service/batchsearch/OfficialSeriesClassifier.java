package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.OfficialSeriesQuery.Kind;

import java.time.LocalDate;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies research questions into verifiable official data series queries.
 */
public final class OfficialSeriesClassifier {

    private static final Pattern RANGE_PATTERN = Pattern.compile(
            "从\\s*(\\d{4}-\\d{2}-\\d{2})(?:收盘)?\\s*至\\s*(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern DATE_PATTERN = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern TENOR_PATTERN = Pattern.compile("(\\d+)\\s*年期");

    private OfficialSeriesClassifier() {
    }

    public static Optional<OfficialSeriesQuery> classify(String questionText) {
        if (questionText == null || questionText.isBlank()) {
            return Optional.empty();
        }

        if (questionText.contains("盈亏平衡通胀率")) {
            return buildTreasuryQuery(Kind.TREASURY_BREAKEVEN, questionText);
        }
        if (questionText.contains("恒定期限") && questionText.contains("国债收益率")) {
            Kind kind = questionText.contains("实际") ? Kind.TREASURY_REAL : Kind.TREASURY_NOMINAL;
            return buildTreasuryQuery(kind, questionText);
        }

        if (questionText.contains("管理基金")
                && questionText.contains("黄金")
                && (questionText.contains("COMEX") || questionText.contains("CFTC"))) {
            return classifyCftcGold(questionText);
        }

        if (questionText.contains("失业率") && !questionText.contains("失业人数")) {
            return Optional.of(new OfficialSeriesQuery(Kind.BLS_UNEMPLOYMENT, 0, null, null));
        }
        if (questionText.contains("非农就业人数") && questionText.contains("环比")) {
            return Optional.of(new OfficialSeriesQuery(Kind.BLS_PAYROLL_CHANGE, 0, null, null));
        }

        return Optional.empty();
    }

    private static Optional<OfficialSeriesQuery> buildTreasuryQuery(Kind kind, String text) {
        Matcher tenorMatcher = TENOR_PATTERN.matcher(text);
        if (!tenorMatcher.find()) {
            return Optional.empty();
        }
        int tenor = Integer.parseInt(tenorMatcher.group(1));

        Matcher rangeMatcher = RANGE_PATTERN.matcher(text);
        if (rangeMatcher.find()) {
            LocalDate start = LocalDate.parse(rangeMatcher.group(1));
            LocalDate end = LocalDate.parse(rangeMatcher.group(2));
            return Optional.of(new OfficialSeriesQuery(kind, tenor, start, end));
        }

        Matcher dateMatcher = DATE_PATTERN.matcher(text);
        if (dateMatcher.find()) {
            LocalDate point = LocalDate.parse(dateMatcher.group(1));
            return Optional.of(new OfficialSeriesQuery(kind, tenor, null, point));
        }
        return Optional.empty();
    }

    private static Optional<OfficialSeriesQuery> classifyCftcGold(String text) {
        if (text.contains("净多头占总未平仓合约")) {
            return Optional.of(new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_NET_SHARE, 0, null, null));
        }
        if (text.contains("多头持仓量")) {
            return Optional.of(new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_LONG, 0, null, null));
        }
        if (text.contains("空头持仓量")) {
            return Optional.of(new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_SHORT, 0, null, null));
        }
        if (text.contains("净多头")) {
            Matcher rangeMatcher = RANGE_PATTERN.matcher(text);
            if (rangeMatcher.find()) {
                LocalDate start = LocalDate.parse(rangeMatcher.group(1));
                LocalDate end = LocalDate.parse(rangeMatcher.group(2));
                return Optional.of(new OfficialSeriesQuery(Kind.CFTC_GOLD_MM_NET_CHANGE, 0, start, end));
            }
        }
        return Optional.empty();
    }
}
