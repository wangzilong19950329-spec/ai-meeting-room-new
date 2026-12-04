package com.aimeeting.room.service.batchsearch;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses structured per-question answer blocks from a batch search reply.
 */
public final class BatchSearchReplyParser {

    private static final Pattern BLOCK_HEADER_PATTERN = Pattern.compile(
            "(?m)^[ \\t#*]*【\\s*问题\\s*\\d+\\s*[｜|]\\s*编号\\s*([^\\s】]+)\\s*】");

    private static final Pattern FIELD_PATTERN = Pattern.compile(
            "(?m)^[ \\t\\-*]*(?:\\*\\*)?(数值|单位|数据对应的时期(?:[（(][^）)]*[）)])?|来源网址(?:[（(][^）)]*[）)])?|来源发布日期(?:[（(][^）)]*[）)])?|原文引用(?:[（(][^）)]*[）)])?)(?:\\*\\*)?\\s*[：:]");

    private BatchSearchReplyParser() {
    }

    public static Map<String, BatchAnswer> parse(String reply) {
        if (reply == null || reply.isBlank()) {
            return Collections.emptyMap();
        }

        Matcher headerMatcher = BLOCK_HEADER_PATTERN.matcher(reply);
        if (!headerMatcher.find()) {
            return Collections.emptyMap();
        }

        Map<String, BatchAnswer> result = new LinkedHashMap<>();
        String currentId = headerMatcher.group(1).trim();
        int currentStart = headerMatcher.start();
        int currentBodyStart = headerMatcher.end();

        while (headerMatcher.find()) {
            int nextStart = headerMatcher.start();
            BatchAnswer answer = parseBlock(currentId, reply.substring(currentStart, nextStart),
                    reply.substring(currentBodyStart, nextStart));
            result.put(currentId, answer);
            currentId = headerMatcher.group(1).trim();
            currentStart = nextStart;
            currentBodyStart = headerMatcher.end();
        }

        BatchAnswer last = parseBlock(currentId, reply.substring(currentStart), reply.substring(currentBodyStart));
        result.put(currentId, last);
        return result;
    }

    private static BatchAnswer parseBlock(String id, String rawBlock, String body) {
        Map<String, String> fields = new HashMap<>();
        Matcher fieldMatcher = FIELD_PATTERN.matcher(body);

        if (fieldMatcher.find()) {
            String currentKey = normalizeFieldKey(fieldMatcher.group(1));
            int currentValueStart = fieldMatcher.end();

            while (fieldMatcher.find()) {
                fields.put(currentKey, body.substring(currentValueStart, fieldMatcher.start()).trim());
                currentKey = normalizeFieldKey(fieldMatcher.group(1));
                currentValueStart = fieldMatcher.end();
            }
            fields.put(currentKey, body.substring(currentValueStart).trim());
        }

        String raw = rawBlock.trim();
        String value = fields.getOrDefault("value", "");
        String unit = fields.getOrDefault("unit", "");
        String period = fields.getOrDefault("period", "");
        String source = fields.getOrDefault("source", "");
        String publishedDate = fields.getOrDefault("publishedDate", "");
        String quote = fields.getOrDefault("quote", "");
        boolean notFound = fields.containsKey("value") ? value.contains("查不到") : raw.contains("查不到");

        return new BatchAnswer(id, value, unit, period, source, publishedDate, quote, notFound, raw);
    }

    private static String normalizeFieldKey(String label) {
        if (label.startsWith("数值")) {
            return "value";
        }
        if (label.startsWith("单位")) {
            return "unit";
        }
        if (label.startsWith("数据对应的时期")) {
            return "period";
        }
        if (label.startsWith("来源网址")) {
            return "source";
        }
        if (label.startsWith("来源发布日期")) {
            return "publishedDate";
        }
        return "quote";
    }
}
