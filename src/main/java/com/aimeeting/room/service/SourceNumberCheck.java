package com.aimeeting.room.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares the amounts in a claim with the source after converting units. A reading model judges meaning well but
 * misreads orders of magnitude (it called 80 亿 and 800 億 "the same" twice), so the arithmetic is the program's.
 */
final class SourceNumberCheck {
    private static final String MONTHS = "january|february|march|april|may|june|july|august|september|october|november|december";
    /** Dates and bare years are not amounts. */
    private static final Pattern DATES = Pattern.compile("\\d{4}[-/年]\\d{1,2}[-/月](?:\\d{1,2}日?)?|\\d{1,2}月\\d{1,2}日|\\d{1,2}月"
            + "|(?:" + MONTHS + ")\\s+\\d{1,2},?\\s+\\d{4}|(?:" + MONTHS + ")\\s+\\d{4}"
            + "|\\b(?:199\\d|20[0-3]\\d)\\b(?!\\s*(?:亿|億|万|萬|million|billion|thousand|%))", Pattern.CASE_INSENSITIVE);
    /**
     * An amount with its unit and currency. A comma separates thousands only before exactly three digits: NFKC turns
     * a Chinese comma into ",", and "5，6亿元" is two amounts, not 56亿.
     */
    private static final Pattern QUANTITY = Pattern.compile(
            "(HK\\$|US\\$|RMB|￥|¥|\\$)?\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)\\s*"
                    + "(%|千万|百万|亿|億|万|萬|billion|bn|million|mn|thousand)?\\s*(港元|港币|港幣|美元|人民币|人民幣|元)?",
            Pattern.CASE_INSENSITIVE);
    private static final Map<String, Double> SCALE = Map.of("千万", 1e7, "百万", 1e6, "亿", 1e8, "億", 1e8, "万", 1e4, "萬", 1e4,
            "billion", 1e9, "bn", 1e9, "million", 1e6, "mn", 1e6);
    private static final Map<String, String> CURRENCY = Map.of("hk$", "港元", "港元", "港元", "港币", "港元", "港幣", "港元",
            "us$", "美元", "$", "美元", "美元", "美元", "rmb", "人民币", "人民币", "人民币", "人民幣", "人民币");
    private static final double TOLERANCE = 0.015;
    /** How much of the source on each side of the quote is searched for an amount a power of ten away. */
    private static final int PARAGRAPH = 600;

    private SourceNumberCheck() {
    }

    /**
     * Each claimed amount is looked up in the reading's quote, then in the whole source. If only a value a power of
     * ten away is found, in the quote or in the paragraph around it, it is a mismatch; so is the same value in another
     * currency. An amount or percentage found nowhere in the whole source is reported absent. A bare number under 100
     * is not an amount unless it carries a currency, so share prices are compared but counts and ratios are not.
     */
    static Result check(String claim, String quote, String sourceText) {
        Quantities claimed = quantities(claim);
        Quantities quoted = quantities(quote);
        Quantities source = quantities(sourceText);
        Quantities near = quantities(paragraph(quote, sourceText));
        List<String> mismatches = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        for (Amount amount : claimed.amounts) {
            Amount match = closest(amount.value, quoted.amounts);
            if (match == null) {
                Double shifted = powerOfTenAway(amount.value, quoted.amounts);
                if (shifted != null) {
                    mismatches.add(format(amount.value) + " 与原文 " + format(shifted) + " 差了数量级");
                    continue;
                }
                match = closest(amount.value, source.amounts);
            }
            if (match == null) {
                Double shifted = powerOfTenAway(amount.value, near.amounts);
                if (shifted != null) mismatches.add(format(amount.value) + " 与原文 " + format(shifted) + " 差了数量级");
                else absent.add(format(amount.value));
            } else if (amount.currency != null && match.currency != null && !amount.currency.equals(match.currency)) {
                mismatches.add(format(amount.value) + amount.currency + " 与原文的 " + match.currency + " 币种不同");
            }
        }
        for (double percent : claimed.percents) {
            if (source.percents.stream().noneMatch(p -> Math.abs(p - percent) < 0.005)) absent.add(format(percent) + "%");
        }
        return new Result(mismatches, absent);
    }

    /** The stretch of source around where the quote's first part appears; the quote alone if it cannot be found. */
    private static String paragraph(String quote, String text) {
        if (quote == null || text == null) return quote;
        String head = quote.split("……")[0].trim();
        if (head.length() > 40) head = head.substring(0, 40);
        int at = head.isEmpty() ? -1 : text.indexOf(head);
        if (at < 0) return quote;
        return text.substring(Math.max(0, at - PARAGRAPH), Math.min(text.length(), at + quote.length() + PARAGRAPH));
    }

    private static Quantities quantities(String text) {
        Quantities out = new Quantities();
        if (text == null) return out;
        String plain = DATES.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll(" ");
        Matcher m = QUANTITY.matcher(plain);
        while (m.find()) {
            double value;
            try {
                value = Double.parseDouble(m.group(2).replace(",", ""));
            } catch (NumberFormatException unparsable) {
                continue;
            }
            String unit = m.group(3) == null ? "" : m.group(3).toLowerCase(Locale.ROOT);
            String currency = currency(m.group(1), m.group(4));
            if ("%".equals(unit)) out.percents.add(value);
            else if ("thousand".equals(unit)) out.amounts.add(new Amount(value * 1e3, currency));
            else if (!unit.isEmpty()) out.amounts.add(new Amount(value * SCALE.get(unit), currency));
            else if (currency != null || value >= 100) out.amounts.add(new Amount(value, currency));
        }
        return out;
    }

    /** "元" alone is the yuan; 港元 and 美元 are matched first, so it never stands for them. */
    private static String currency(String prefix, String suffix) {
        if (prefix != null) return CURRENCY.get(prefix.toLowerCase(Locale.ROOT).replace("￥", "rmb").replace("¥", "rmb"));
        if (suffix == null) return null;
        return "元".equals(suffix) ? "人民币" : CURRENCY.get(suffix);
    }

    private static Amount closest(double value, List<Amount> candidates) {
        return candidates.stream().filter(candidate -> close(value, candidate.value)).findFirst().orElse(null);
    }

    private static Double powerOfTenAway(double value, List<Amount> candidates) {
        for (Amount candidate : candidates) {
            for (int k = -4; k <= 4; k++) {
                if (k != 0 && close(value * Math.pow(10, k), candidate.value)) return candidate.value;
            }
        }
        return null;
    }

    private static boolean close(double value, double reference) {
        return reference != 0 && Math.abs(value - reference) / Math.abs(reference) <= TOLERANCE;
    }

    private static String format(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e15 ? String.format(Locale.ROOT, "%,d", (long) value)
                : String.format(Locale.ROOT, "%,.2f", value);
    }

    private static final class Amount {
        private final double value;
        private final String currency;

        private Amount(double value, String currency) {
            this.value = value;
            this.currency = currency;
        }
    }

    private static final class Quantities {
        private final List<Amount> amounts = new ArrayList<>();
        private final List<Double> percents = new ArrayList<>();
    }

    static final class Result {
        final List<String> mismatches;
        final List<String> absent;

        Result(List<String> mismatches, List<String> absent) {
            this.mismatches = mismatches;
            this.absent = absent;
        }
    }
}
