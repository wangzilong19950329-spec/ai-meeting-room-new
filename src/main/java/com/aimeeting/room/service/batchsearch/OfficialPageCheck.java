package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.PageCheck.Result;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies a searched {@link BatchAnswer} against the readable text of its official source page.
 */
public final class OfficialPageCheck {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern DATE_PREFIX = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("[+\\-]?\\d+(?:,\\d+)*(?:\\.\\d+)?");
    private static final Pattern YEAR_20XX = Pattern.compile("20\\d{2}");

    private static final int MAX_ANCHOR_DISTANCE = 120;
    private static final int MIN_QUOTE_MATCH = 25;

    private OfficialPageCheck() {
    }

    public static PageCheck check(BatchAnswer answer, String pageText) {
        if (answer == null) {
            return new PageCheck(Result.SKIP, "SKIP：回答为空");
        }
        String normValue = normalize(answer.value()).trim();
        if (normValue.isEmpty() || DATE_PREFIX.matcher(normValue).find()) {
            return new PageCheck(Result.SKIP, "SKIP：数值为日期或空");
        }
        Matcher firstNumber = NUMBER_PATTERN.matcher(normValue);
        if (!firstNumber.find()) {
            return new PageCheck(Result.SKIP, "SKIP：数值不含数字");
        }
        String nToken = firstNumber.group();

        if (pageText == null || pageText.isBlank()) {
            return new PageCheck(Result.FAIL, "FAIL：页面内容为空");
        }
        String normPage = normalize(pageText).trim();
        List<Integer> nPositions = occurrences(normPage, nToken);

        if (!nPositions.isEmpty()) {
            if (sig(nToken) >= 3) {
                return new PageCheck(Result.PASS, "A：数值 " + nToken + " 直接命中");
            }
            for (String anchor : extractAnchors(answer, nToken)) {
                List<Integer> anchorPositions = occurrences(normPage, anchor);
                if (hasPairWithin(nPositions, anchorPositions, MAX_ANCHOR_DISTANCE)) {
                    return new PageCheck(Result.PASS, "A：数值与 " + stripSign(anchor) + " 同处");
                }
            }
        }

        String normQuote = normalize(stripOuterQuotes(answer.quote())).trim();
        if (normQuote.length() >= MIN_QUOTE_MATCH
                && normPage.length() >= MIN_QUOTE_MATCH
                && matchesQuoteFragment(normPage, normQuote, nToken)) {
            return new PageCheck(Result.PASS, "B：引文片段命中");
        }

        if (nPositions.isEmpty()) {
            return new PageCheck(Result.FAIL, "FAIL：页面未出现数值 " + nToken);
        }
        return new PageCheck(Result.FAIL, "FAIL：数值出现但缺少锚点或引文命中");
    }

    private static List<String> extractAnchors(BatchAnswer answer, String nToken) {
        String combined = normalize(safe(answer.value()) + " " + safe(answer.period()) + " " + safe(answer.quote()));
        String nUnsigned = stripSign(nToken);
        String nCommaFree = nUnsigned.replace(",", "");

        Set<String> anchors = new LinkedHashSet<>();
        Matcher matcher = NUMBER_PATTERN.matcher(combined);
        while (matcher.find()) {
            String token = matcher.group();
            String unsigned = stripSign(token);
            if (unsigned.equals(nUnsigned) || unsigned.replace(",", "").equals(nCommaFree)) {
                continue;
            }
            if (YEAR_20XX.matcher(unsigned).matches()) {
                continue;
            }
            if (sig(token) >= 3) {
                anchors.add(token);
            }
        }
        return new ArrayList<>(anchors);
    }

    private static List<Integer> occurrences(String text, String token) {
        String unsigned = stripSign(token);
        String commaFree = unsigned.replace(",", "");

        Set<String> forms = new LinkedHashSet<>();
        forms.add(unsigned);
        forms.add(commaFree);
        if (commaFree.indexOf('.') < 0 && commaFree.length() > 3) {
            forms.add(commaGroup(commaFree));
        }

        List<Integer> positions = new ArrayList<>();
        for (String form : forms) {
            int from = 0;
            while (from <= text.length() - form.length()) {
                int idx = text.indexOf(form, from);
                if (idx < 0) {
                    break;
                }
                int end = idx + form.length();
                boolean leftOk = idx == 0 || !isDisallowedBefore(text.charAt(idx - 1));
                boolean rightOk = end == text.length() || !Character.isDigit(text.charAt(end));
                if (leftOk && rightOk) {
                    positions.add(idx);
                }
                from = idx + 1;
            }
        }
        return positions;
    }

    private static boolean matchesQuoteFragment(String page, String quote, String nToken) {
        int pLen = page.length();
        int qLen = quote.length();
        int[] prev = new int[qLen + 1];
        int[] curr = new int[qLen + 1];

        for (int i = 0; i < pLen; i++) {
            char pc = page.charAt(i);
            for (int j = 0; j < qLen; j++) {
                if (pc == quote.charAt(j)) {
                    int len = prev[j] + 1;
                    curr[j + 1] = len;
                    if (len >= MIN_QUOTE_MATCH && isEndOfMaximalMatch(page, quote, i, j)) {
                        String fragment = quote.substring(j + 1 - len, j + 1);
                        if (!occurrences(fragment, nToken).isEmpty()) {
                            return true;
                        }
                    }
                } else {
                    curr[j + 1] = 0;
                }
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return false;
    }

    private static boolean isEndOfMaximalMatch(String page, String quote, int i, int j) {
        return i + 1 == page.length()
                || j + 1 == quote.length()
                || page.charAt(i + 1) != quote.charAt(j + 1);
    }

    private static boolean hasPairWithin(List<Integer> a, List<Integer> b, int maxDistance) {
        for (int pa : a) {
            for (int pb : b) {
                if (Math.abs(pa - pb) <= maxDistance) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int sig(String token) {
        String digits = stripSign(token).replace(",", "").replace(".", "");
        int idx = 0;
        while (idx < digits.length() && digits.charAt(idx) == '0') {
            idx++;
        }
        return digits.length() - idx;
    }

    private static String stripSign(String token) {
        if (!token.isEmpty() && (token.charAt(0) == '+' || token.charAt(0) == '-')) {
            return token.substring(1);
        }
        return token;
    }

    private static String commaGroup(String digits) {
        StringBuilder sb = new StringBuilder(digits.length() + digits.length() / 3);
        int len = digits.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) {
                sb.append(',');
            }
            sb.append(digits.charAt(i));
        }
        return sb.toString();
    }

    private static boolean isDisallowedBefore(char c) {
        return Character.isDigit(c) || c == '.' || c == ',';
    }

    private static String stripOuterQuotes(String quote) {
        if (quote == null || quote.isEmpty()) {
            return "";
        }
        String trimmed = quote.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        int start = isQuoteMark(trimmed.charAt(0)) ? 1 : 0;
        int end = trimmed.length();
        if (end > start && isQuoteMark(trimmed.charAt(end - 1))) {
            end--;
        }
        return trimmed.substring(start, end);
    }

    private static boolean isQuoteMark(char c) {
        return c == '"' || c == '“' || c == '”' || c == '「' || c == '」';
    }

    private static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String replaced = text.toLowerCase(Locale.ROOT).replace('\u2212', '-');
        return WHITESPACE.matcher(replaced).replaceAll(" ");
    }

    private static String safe(String text) {
        return text != null ? text : "";
    }
}
