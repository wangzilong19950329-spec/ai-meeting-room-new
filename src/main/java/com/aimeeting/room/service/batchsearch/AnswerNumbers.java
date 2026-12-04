package com.aimeeting.room.service.batchsearch;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts numeric values from free-form answer text.
 */
public final class AnswerNumbers {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("[+\\-\u2212]?\\d+(?:,\\d{3})*(?:\\.\\d+)?");

    private AnswerNumbers() {
    }

    public static Double first(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Matcher matcher = NUMBER_PATTERN.matcher(value);
        if (!matcher.find()) {
            return null;
        }
        String normalized = matcher.group().replace(",", "").replace('\u2212', '-');
        double parsed = Double.parseDouble(normalized);
        return parsed == 0.0 ? 0.0 : parsed;
    }
}
