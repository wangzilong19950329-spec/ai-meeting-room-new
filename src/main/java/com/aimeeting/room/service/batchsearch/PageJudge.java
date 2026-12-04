package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Upgrades a search answer to F only when four things hold: the program finds the answer's number on a cited page; a
 * judge model, shown the page around each occurrence, says the page states this number for this question; the
 * sentence the judge copies is really on the page and contains the number; and the judge counts the site as an
 * official source (the publisher itself, or a government site reposting official data). Anything else leaves the
 * answer L, with the reason in its note.
 *
 * Validated on 2026-12-04 (48 real answers and the same 48 with one digit changed): no changed number passed, 32 of
 * 35 page-supported real numbers passed, none of 12 unsupported ones did.
 */
final class PageJudge {

    /** Characters kept on each side of an occurrence; 800 cut off a table header in the experiment. */
    static final int WINDOW = 1500;
    static final int MAX_WINDOWS = 6;
    static final int MAX_URLS = 3;
    static final int CHUNK = 8;

    private static final Pattern NUMBER = Pattern.compile("[+\\-]?\\d[\\d,]*(?:\\.\\d+)?");
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s；;，,）)]+");
    private static final Pattern DATE_VALUE = Pattern.compile("^\\s*\\d{4}-\\d{2}-\\d{2}");

    private PageJudge() {
    }

    /** The result for one question: upgraded or not, and the note to keep. */
    static final class Outcome {
        final boolean upgraded;
        final String note;

        Outcome(boolean upgraded, String note) {
            this.upgraded = upgraded;
            this.note = note;
        }
    }

    static final class Verdict {
        final boolean yes;
        final String reason;
        final String evidence;
        final String publisher;

        Verdict(boolean yes, String reason, String evidence, String publisher) {
            this.yes = yes;
            this.reason = reason;
            this.evidence = evidence;
            this.publisher = publisher;
        }
    }

    static final class SourceItem {
        final String id;
        final String question;
        final String url;

        SourceItem(String id, String question, String url) {
            this.id = id;
            this.question = question;
            this.url = url;
        }
    }

    private static final class Candidate {
        final BatchQuestion question;
        final BatchAnswer answer;
        final String url;
        final String page;
        final String token;
        final List<Integer> hits;

        Candidate(BatchQuestion question, BatchAnswer answer, String url, String page, String token, List<Integer> hits) {
            this.question = question;
            this.answer = answer;
            this.url = url;
            this.page = page;
            this.token = token;
            this.hits = hits;
        }
    }

    static Map<String, Outcome> check(List<BatchQuestion> questions, Map<String, BatchAnswer> answers, SearchCheck check) {
        Map<String, String> pageCache = new HashMap<>();
        List<Candidate> candidates = new ArrayList<>();
        for (BatchQuestion q : questions) {
            BatchAnswer a = answers.get(q.id());
            if (a == null || a.notFound() || a.value() == null || a.value().isBlank()) continue;
            if (DATE_VALUE.matcher(a.value()).find()) continue;
            String token = mainToken(a.value());
            if (token == null) continue;
            for (String url : urls(a.source())) {
                String text = read(url, check.pages(), pageCache);
                if (text == null) continue;
                String page = normalize(text);
                List<Integer> hits = occurrences(page, token);
                if (!hits.isEmpty()) {
                    candidates.add(new Candidate(q, a, url, page, token, hits));
                    break;
                }
            }
        }
        Map<String, Outcome> out = new LinkedHashMap<>();
        if (candidates.isEmpty()) return out;

        Map<String, Candidate> supported = new LinkedHashMap<>();
        Map<String, String> evidence = new HashMap<>();
        for (int i = 0; i < candidates.size(); i += CHUNK) {
            List<Candidate> chunk = candidates.subList(i, Math.min(candidates.size(), i + CHUNK));
            Map<String, Verdict> verdicts;
            try {
                verdicts = pageVerdicts(check.judge().run(pagePrompt(chunk)));
            } catch (RuntimeException e) {
                for (Candidate c : chunk) out.put(c.question.id(), new Outcome(false, "页面核对未完成：" + e.getMessage()));
                continue;
            }
            for (Candidate c : chunk) {
                Verdict v = verdicts.get(c.question.id());
                String why = rejection(c, v);
                if (why != null) {
                    out.put(c.question.id(), new Outcome(false, why));
                } else {
                    supported.put(c.question.id(), c);
                    evidence.put(c.question.id(), normalize(v.evidence));
                }
            }
        }
        if (supported.isEmpty()) return out;

        List<SourceItem> items = new ArrayList<>();
        for (Candidate c : supported.values()) items.add(new SourceItem(c.question.id(), c.question.text(), c.url));
        Map<String, Verdict> official;
        try {
            official = sourceVerdicts(check.judge().run(sourcePrompt(items)));
        } catch (RuntimeException e) {
            for (String id : supported.keySet()) out.put(id, new Outcome(false, "来源判断未完成：" + e.getMessage()));
            return out;
        }
        for (Candidate c : supported.values()) {
            String id = c.question.id();
            Verdict v = official.get(id);
            String sentence = "页面原句：" + evidence.get(id) + "（" + c.url + "）";
            if (v != null && v.yes) {
                out.put(id, new Outcome(true, sentence + "；来源：" + v.publisher + "，" + v.reason));
            } else {
                out.put(id, new Outcome(false, sentence + "；来源网站不算官方来源：" + (v == null ? "没有给出判断" : v.reason)));
            }
        }
        return out;
    }

    /** Null when the judge's verdict holds up; otherwise why the answer stays L. */
    private static String rejection(Candidate c, Verdict v) {
        if (v == null) return "页面核对没有给出结论";
        if (!v.yes) return "页面核对不支持：" + v.reason;
        String ev = normalize(v.evidence == null ? "" : v.evidence);
        if (ev.isEmpty() || !c.page.contains(ev)) return "页面核对给出的原句不在页面上";
        if (occurrences(ev, c.token).isEmpty()) return "页面核对给出的原句里没有这个数";
        return null;
    }

    static String pagePrompt(List<Candidate> chunk) {
        StringBuilder items = new StringBuilder();
        for (Candidate c : chunk) {
            if (items.length() > 0) items.append("\n\n");
            BatchAnswer a = c.answer;
            items.append('[').append(c.question.id()).append("]\n原题：").append(c.question.text())
                    .append("\n答案：数值 ").append(a.value()).append("；单位 ").append(nz(a.unit())).append("；时期 ").append(nz(a.period()))
                    .append("\n原文引用：").append(a.quote() == null || a.quote().isBlank() ? "（无）" : a.quote())
                    .append("\n页面片段（来源 ").append(c.url).append("）：\n").append(excerpt(c.page, c.hits));
        }
        return resource("page-judge-prompt.md").replace("{ITEMS}", items.toString());
    }

    static String sourcePrompt(List<SourceItem> items) {
        StringBuilder body = new StringBuilder();
        for (SourceItem it : items) {
            if (body.length() > 0) body.append('\n');
            body.append('[').append(it.id).append("] 题目：").append(it.question.split("\\R", 2)[0])
                    .append("\n    来源网址：").append(it.url);
        }
        return resource("official-source-prompt.md").replace("{ITEMS}", body.toString());
    }

    static Map<String, Verdict> pageVerdicts(String reply) {
        Map<String, Verdict> out = new HashMap<>();
        for (JSONObject o : array(reply)) {
            String id = id(o);
            if (id.isEmpty()) continue;
            out.put(id, new Verdict("支持".equals(text(o.get("verdict"))), text(o.get("reason")), text(o.get("evidence")), ""));
        }
        return out;
    }

    static Map<String, Verdict> sourceVerdicts(String reply) {
        Map<String, Verdict> out = new HashMap<>();
        for (JSONObject o : array(reply)) {
            String id = id(o);
            if (id.isEmpty()) continue;
            boolean yes = Boolean.TRUE.equals(o.getBoolean("official")) || Boolean.TRUE.equals(o.getBoolean("original"));
            out.put(id, new Verdict(yes, text(o.get("reason")), "", text(o.get("publisher"))));
        }
        return out;
    }

    /** The answer's most specific number: the one with the most significant digits, the first on a tie. */
    static String mainToken(String value) {
        Matcher m = NUMBER.matcher(value);
        String best = null;
        while (m.find()) {
            if (best == null || significant(m.group()) > significant(best)) best = m.group();
        }
        return best;
    }

    static List<Integer> occurrences(String text, String token) {
        Set<Integer> hits = new TreeSet<>();
        for (String form : forms(token)) {
            Matcher m = Pattern.compile("(?<![\\d.,])" + Pattern.quote(form) + "(?!\\d)").matcher(text);
            while (m.find()) hits.add(m.start());
        }
        return new ArrayList<>(hits);
    }

    /** The number as written, without its sign (pages say "fell 8%"), without or with thousands separators. */
    private static Set<String> forms(String token) {
        Set<String> out = new LinkedHashSet<>();
        String t = token.startsWith("+") ? token.substring(1) : token;
        String bare = t.startsWith("-") ? t.substring(1) : t;
        for (String f : new String[]{t, t.replace(",", ""), bare, bare.replace(",", "")}) {
            if (!f.isEmpty()) out.add(f);
        }
        String digits = bare.replace(",", "");
        if (!digits.contains(".") && digits.length() > 3 && digits.length() < 19) {
            out.add(String.format(Locale.ROOT, "%,d", Long.parseLong(digits)));
        }
        return out;
    }

    private static int significant(String token) {
        String s = token.replace("+", "").replace("-", "").replace(",", "").replace(".", "");
        int i = 0;
        while (i < s.length() - 1 && s.charAt(i) == '0') i++;
        return s.length() - i;
    }

    private static String excerpt(String page, List<Integer> hits) {
        List<int[]> spans = new ArrayList<>();
        for (int h : hits.subList(0, Math.min(MAX_WINDOWS, hits.size()))) {
            int a = Math.max(0, h - WINDOW), b = Math.min(page.length(), h + WINDOW);
            if (!spans.isEmpty() && a <= spans.get(spans.size() - 1)[1]) {
                spans.get(spans.size() - 1)[1] = Math.max(spans.get(spans.size() - 1)[1], b);
            } else {
                spans.add(new int[]{a, b});
            }
        }
        List<String> parts = new ArrayList<>();
        for (int[] s : spans) parts.add(page.substring(s[0], s[1]));
        return String.join("\n……\n", parts);
    }

    static List<String> urls(String source) {
        Set<String> out = new LinkedHashSet<>();
        if (source != null) {
            Matcher m = URL.matcher(source);
            while (m.find() && out.size() < MAX_URLS) out.add(m.group());
        }
        return new ArrayList<>(out);
    }

    /** A page read can time out; it is retried once, and only a page actually read is remembered. */
    private static String read(String url, PageSource pages, Map<String, String> cache) {
        String cached = cache.get(url);
        if (cached != null) return cached;
        String text = readOnce(url, pages);
        if (text == null) text = readOnce(url, pages);
        if (text != null) cache.put(url, text);
        return text;
    }

    private static String readOnce(String url, PageSource pages) {
        try {
            String t = pages.text(url);
            return t == null || t.isBlank() ? null : t;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Unicode whitespace, including the no-break spaces many official pages use, collapses to one space. */
    static String normalize(String text) {
        return text == null ? "" : text.replace('−', '-').replaceAll("(?U)\\s+", " ").trim();
    }

    private static List<JSONObject> array(String reply) {
        if (reply == null) return Collections.emptyList();
        int start = reply.indexOf('['), end = reply.lastIndexOf(']');
        if (start < 0 || end <= start) return Collections.emptyList();
        JSONArray array;
        try {
            array = JSONArray.parseArray(reply.substring(start, end + 1));
        } catch (RuntimeException unreadable) {
            return Collections.emptyList();
        }
        List<JSONObject> out = new ArrayList<>();
        for (Object o : array) {
            if (o instanceof JSONObject) out.add((JSONObject) o);
        }
        return out;
    }

    private static String id(JSONObject o) {
        Object raw = o.containsKey("id") ? o.get("id") : o.containsKey("key") ? o.get("key") : o.get("k");
        return text(raw).replace("[", "").replace("]", "").trim();
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String resource(String name) {
        try (InputStream in = PageJudge.class.getResourceAsStream("/batch-search/" + name)) {
            if (in == null) throw new IllegalStateException("missing prompt resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
