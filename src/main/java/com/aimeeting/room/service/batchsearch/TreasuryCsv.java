package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parses U.S. Treasury daily yield curve CSV responses.
 */
public final class TreasuryCsv {

    private static final DateTimeFormatter US_DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");

    private TreasuryCsv() {
    }

    public static Map<LocalDate, Map<String, Double>> parse(String csv) {
        if (csv == null || csv.isBlank()) {
            return Collections.emptyMap();
        }
        String cleaned = csv.startsWith("\uFEFF") ? csv.substring(1) : csv;
        String[] lines = cleaned.split("\\R");
        if (lines.length < 2) {
            return Collections.emptyMap();
        }

        String[] headers = splitCsvLine(lines[0]);
        Map<LocalDate, Map<String, Double>> rows = new LinkedHashMap<>();

        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = splitCsvLine(line);
            if (cols.length == 0 || cols[0].isEmpty()) {
                continue;
            }
            LocalDate date = parseDate(cols[0]);
            if (date == null) {
                continue;
            }
            Map<String, Double> row = new LinkedHashMap<>();
            int limit = Math.min(headers.length, cols.length);
            for (int c = 1; c < limit; c++) {
                Double value = tryParseDouble(cols[c]);
                if (value != null) {
                    row.put(headers[c], value);
                }
            }
            rows.put(date, row);
        }
        return rows;
    }

    private static String[] splitCsvLine(String line) {
        String[] parts = line.split(",", -1);
        for (int i = 0; i < parts.length; i++) {
            parts[i] = stripQuotes(parts[i].trim());
        }
        return parts;
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static LocalDate parseDate(String raw) {
        if (raw.indexOf('/') >= 0) {
            return LocalDate.parse(raw, US_DATE);
        }
        if (raw.indexOf('-') >= 0) {
            return LocalDate.parse(raw);
        }
        return null;
    }

    private static Double tryParseDouble(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
