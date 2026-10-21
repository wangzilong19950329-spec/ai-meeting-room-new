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
    private static final Pattern QUANTITY = Pattern.compile(
            "(\\d[\\d,]*(?:\\.\\d+)?)\\s*(%|千万|百万|亿|億|万|萬|billion|bn|million|mn|thousand)?", Pattern.CASE_INSENSITIVE);
    private static final Map<String, Double> SCALE = Map.of("千万", 1e7, "百万", 1e6, "亿", 1e8, "億", 1e8, "万", 1e4, "萬", 1e4,
            "billion", 1e9, "bn", 1e9, "million", 1e6, "mn", 1e6);
    private static final double TOLERANCE = 0.015;

    private SourceNumberCheck() {
    }

    /**
     * Each claimed amount is looked up in the reading's quote; if only a value a power of ten away is there, it is a
     * mismatch. An amount or percentage found nowhere in the whole source is reported absent.
     */
    static Result check(String claim, String quote, String sourceText) {
        Quantities claimed = quantities(claim);
        Quantities quoted = quantities(quote);
        Quantities source = quantities(sourceText);
        List<String> mismatches = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        for (double amount : claimed.amounts) {
            if (amount < 100 || anyClose(amount, quoted.amounts)) continue;
            Double shifted = powerOfTenAway(amount, quoted.amounts);
            if (shifted != null) {
                mismatches.add(format(amount) + " 与原文 " + format(shifted) + " 差了数量级");
            } else if (!anyClose(amount, source.amounts)) {
                absent.add(format(amount));
            }
        }
        for (double percent : claimed.percents) {
            if (source.percents.stream().noneMatch(p -> Math.abs(p - percent) < 0.005)) absent.add(format(percent) + "%");
        }
        return new Result(mismatches, absent);
    }

    private static Quantities quantities(String text) {
        Quantities out = new Quantities();
        if (text == null) return out;
        String plain = DATES.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll(" ");
        Matcher m = QUANTITY.matcher(plain);
        while (m.find()) {
            double value;
            try {
                value = Double.parseDouble(m.group(1).replace(",", ""));
            } catch (NumberFormatException unparsable) {
                continue;
            }
            String unit = m.group(2) == null ? "" : m.group(2).toLowerCase(Locale.ROOT);
            if ("%".equals(unit)) out.percents.add(value);
            else if (!unit.isEmpty()) out.amounts.add(value * SCALE.get(unit));
            else if (value >= 100) out.amounts.add(value);
        }
        return out;
    }

    private static boolean anyClose(double value, List<Double> candidates) {
        return candidates.stream().anyMatch(candidate -> close(value, candidate));
    }

    private static Double powerOfTenAway(double value, List<Double> candidates) {
        for (double candidate : candidates) {
            for (int k = -4; k <= 4; k++) {
                if (k != 0 && close(value * Math.pow(10, k), candidate)) return candidate;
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

    private static final class Quantities {
        private final List<Double> amounts = new ArrayList<>();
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
