package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Third evidence tier for one low-confidence fact or gap. The user's local Codex API (the Responses endpoint with
 * web search, on luna) finds the original source; the program fetches that source itself; a separate reading of the
 * fetched text on sol — no search, nothing but the claim and the source — says whether it supports, contradicts, partly
 * supports or does not address the claim. Number findings are doubts: a supported reading with doubts is read once
 * more, and that reading decides. A failed recheck stays partial with its doubts. Codex's own quote is never taken on
 * trust. An unreadable source gets one search for a public copy; without a readable source or first reading, the check
 * did not happen.
 */
@Slf4j
@Service
public class CodexSourceVerifier {
    public static final String VERIFIED = "VERIFIED";
    public static final String CONTRADICTED = "CONTRADICTED";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String UNAVAILABLE = "UNAVAILABLE";
    public static final String PARTIAL = "PARTIAL";
    /** The source found is older than the event the claim describes, so it is about something else. */
    public static final String EVENT_NOT_FOUND = "EVENT_NOT_FOUND";
    /** Dates in a claim, as 2026-10-20 or 2026年10月20日; one right after 截至/截止 is an as-of date, not an event. */
    private static final java.util.regex.Pattern CLAIM_DATE = java.util.regex.Pattern.compile(
            "(截至|截止)?\\s*(\\d{4})(?:-|年)(\\d{1,2})(?:-|月)(\\d{1,2})日?");

    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final String INSTRUCTIONS = "你是事实核查员。用网络搜索找到并打开最原始的出处：公司公告、交易所披露、"
            + "政府和统计机构发布优先，其次是首发报道；只根据打开的原文判断，不凭记忆。只输出 JSON。";
    private static final int SOURCE_CHARS = 60000;
    private static final Set<String> READINGS = Set.of("SUPPORTED", "CONTRADICTED", "PARTIAL", "NOT_ADDRESSED");

    private final ModelRegistryStore registry;
    private final MeetingCallLogService callLog;
    @Autowired(required = false) private RoundtableV2ModelCallService modelCallService;
    private final SourceDocumentFetcher fetcher;
    private final String selector;
    private final String readSelector;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.MINUTES)
            .callTimeout(6, TimeUnit.MINUTES)
            .build();

    public CodexSourceVerifier(ModelRegistryStore registry, MeetingCallLogService callLog, SourceDocumentFetcher fetcher,
                               @Value("${AI_MEETING_SOURCE_CHECK_MODEL:gpt-5.6-luna}") String selector,
                               @Value("${AI_MEETING_SOURCE_READ_MODEL:gpt-6.1-sol}") String readSelector) {
        this.registry = registry;
        this.callLog = callLog;
        this.fetcher = fetcher;
        this.selector = selector;
        this.readSelector = readSelector;
    }

    /** Reasons a reply lacked what the check needs; Codex is asked once more with the reason. */
    private static final Map<String, String> RETRY_REASONS = Map.of(
            "SOURCE_PROOF_MISSING", "缺少 sourceUrl，或缺口问题缺少 statement",
            "SOURCE_DATE_MISSING", "publishedAt 不是 YYYY-MM-DD 格式的原文发布日期",
            "CODEX_REPLY_INVALID", "回复不是要求的 JSON");

    public JSONObject check(String asOf, JSONObject fact) {
        return verify(asOf, fact, "");
    }

    /**
     * A member contested a verdict: Codex is told which source was used, what it concluded and what the member
     * objected to, and asked for a more direct original; the program fetches and judges it as in a first check.
     */
    public JSONObject recheck(String asOf, JSONObject fact, JSONObject previous, String appeal) {
        String told = "\n\n【异议复核】上一次核对用的出处：" + previous.getString("sourceUrl") + "（发布于 " + previous.getString("publishedAt")
                + "），结论：" + previous.getString("status") + (previous.getString("explanation") == null ? "" : "，说明：" + previous.getString("explanation"))
                + "。议员的异议：" + appeal + "。请重新打开原文核对；如果上一次的出处不对，换一个更直接的原始出处（公司公告、交易所披露、官方统计）。";
        return verify(asOf, fact, told);
    }

    private JSONObject verify(String asOf, JSONObject fact, String extra) {
        ModelEntry entry = registry.getByModelId(selector);
        ModelEntry reader = registry.getByModelId(readSelector);
        if (!usable(entry) || !usable(reader)) return verdict(fact, UNAVAILABLE, "SOURCE_CHECK_MODEL_MISSING");
        String input = prompt(asOf, fact) + extra;
        JSONObject reply = ask(entry, input, asOf, fact, false);
        String retry = RETRY_REASONS.get(String.valueOf(reply.getString("reason")));
        if (retry != null) {
            reply = ask(entry, input + "\n\n【上一版不合格】" + retry + "。请重新打开原文核对，按要求输出完整 JSON。", asOf, fact, true);
        }
        if (reply.getString("reason") != null) return reply;
        String text = fetcher.fetchText(reply.getString("sourceUrl"));
        if (text == null) {
            // Some sites refuse programs (sec.gov answers 403); the same filing is usually public elsewhere.
            JSONObject other = ask(entry, input + "\n\n【上一版不合格】程序打不开你给的链接（" + reply.getString("sourceUrl")
                    + "）。请换一个可公开访问的原文页面：优先公司官网投资者关系、港交所披露易、巨潮资讯，不要用 sec.gov。"
                    + "按要求输出完整 JSON。", asOf, fact, true);
            String otherText = other.getString("reason") == null ? fetcher.fetchText(other.getString("sourceUrl")) : null;
            if (otherText == null) return withSource(verdict(fact, UNAVAILABLE, "SOURCE_FETCH_FAILED"), reply, null);
            reply = other;
            text = otherText;
        }
        return checkAgainstSource(reader, asOf, fact, reply, text);
    }

    private static boolean usable(ModelEntry entry) {
        return entry != null && entry.isEnabled() && entry.getApiUrl() != null;
    }

    /** The reader decides; number doubts prompt one recheck of a supported claim and remain available for audit. */
    private JSONObject checkAgainstSource(ModelEntry entry, String asOf, JSONObject fact, JSONObject reply, String text) {
        String sourceUrl = reply.getString("sourceUrl");
        boolean gap = "G".equals(fact.getString("tier"));
        String claim = gap ? reply.getString("statement") : fact.getString("statement");
        JSONObject reading = read(entry, asOf, fact, claim, sourceUrl, text, "");
        if (reading == null) return withSource(verdict(fact, UNAVAILABLE, "SUPPORT_CHECK_FAILED"), reply, null);
        String quote = trimmed(reading.getString("quote"));
        SourceNumberCheck.Result numbers = SourceNumberCheck.check(claim, quote, text);
        List<String> doubts = new ArrayList<>(numbers.mismatches);
        if (!numbers.absent.isEmpty()) doubts.add("程序在原文未找到数值：" + String.join("、", numbers.absent));
        if ("SUPPORTED".equals(reading.getString("verdict")) && !doubts.isEmpty()) {
            reading = read(entry, asOf, fact, claim, sourceUrl, text, String.join("；", doubts));
            if (reading == null) {
                JSONObject failed = verdict(fact, PARTIAL, "SUPPORT_RECHECK_FAILED");
                failed.put("explanation", "支持复核失败，以下程序疑点尚未核清，不是裁决：" + String.join("；", doubts));
                failed.put("numberDoubts", doubts);
                return withSource(failed, reply, quote);
            }
            quote = trimmed(reading.getString("quote"));
        }
        String judged = reading.getString("verdict");
        String explanation = trimmed(reading.getString("explanation"));
        JSONObject verdict;
        if ("SUPPORTED".equals(judged)) {
            verdict = verdict(fact, VERIFIED, null);
            verdict.put("statement", claim);
        } else if ("NOT_ADDRESSED".equals(judged)) {
            verdict = verdict(fact, NOT_FOUND, "NOT_ADDRESSED");
        } else if (gap) {
            verdict = verdict(fact, NOT_FOUND, "ANSWER_NOT_SUPPORTED");
        } else if ("CONTRADICTED".equals(judged)) {
            verdict = verdict(fact, CONTRADICTED, null);
            verdict.put("statement", firstNonBlank(quote, explanation));
        } else {
            verdict = verdict(fact, PARTIAL, "PARTLY_IN_SOURCE");
        }
        String published = reply.getString("publishedAt");
        String event = gap ? null : earliestEventDate(claim);
        if (published != null && event != null && published.compareTo(event) < 0) {
            verdict = verdict(fact, EVENT_NOT_FOUND, "SOURCE_PREDATES_EVENT");
            verdict.put("statement", firstNonBlank(quote, explanation));
            explanation = "原文发布于 " + published + "，早于说法里的 " + event + "：找到的是另一件事，没有找到说法里的事件";
        }
        if (explanation != null) verdict.put("explanation", explanation);
        if (!doubts.isEmpty()) verdict.put("numberDoubts", doubts);
        return withSource(verdict, reply, quote);
    }

    /** The earliest event date in a claim, as yyyy-MM-dd; as-of dates do not count. */
    static String earliestEventDate(String claim) {
        if (claim == null) return null;
        String earliest = null;
        java.util.regex.Matcher m = CLAIM_DATE.matcher(claim);
        while (m.find()) {
            if (m.group(1) != null) continue;
            try {
                String date = LocalDate.of(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))).toString();
                if (earliest == null || date.compareTo(earliest) < 0) earliest = date;
            } catch (java.time.DateTimeException notADate) {
                // e.g. 2026-13-40 is not a date
            }
        }
        return earliest;
    }

    private JSONObject read(ModelEntry entry, String asOf, JSONObject fact, String claim, String url, String text, String doubts) {
        String source = text.length() > SOURCE_CHARS ? text.substring(0, SOURCE_CHARS) : text;
        String prompt = "截至 " + asOf + "，核对这条资料是否与原文一致。\n资料：" + claim
                + "\n它回答的问题：" + fact.getString("question")
                + "\n\n【原文（程序从 " + url + " 抓取，可能很长）】\n" + source
                + "\n\n判断：SUPPORTED（资料每一部分都能从原文读出，包括数值、比较对象、变化方向、时间）；"
                + "CONTRADICTED（原文与资料的某个部分相反或数值不同）；PARTIAL（一部分能从原文读出，其余部分原文没有提到，且没有相反的说法）；"
                + "NOT_ADDRESSED（原文没有谈这件事）。quote 逐字复制原文中支撑判断的句子（两处可用“……”连接）。"
                + "\n只输出 JSON：{\"verdict\":\"\",\"quote\":\"\",\"explanation\":\"不超过80字\"}";
        if (!doubts.isEmpty()) {
            prompt += "\n\n【程序疑点】以下只是程序疑点，不是裁决。请逐项对照原文复核，以原文为准，重新给出判断：\n" + doubts;
        }
        JSONObject body = new JSONObject(true);
        body.put("model", entry.getModelId());
        body.put("messages", List.of(
                Map.of("role", "system", "content", "你是严格的事实核对员。只依据给出的原文判断，不用常识或记忆补全。只输出 JSON。"),
                Map.of("role", "user", "content", prompt)));
        JSONObject response = post(entry, entry.getApiUrl(), body, !doubts.isEmpty());
        if (response == null) return null;
        try {
            String content = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
            JSONObject reading = parseObject(content == null ? "" : content);
            return reading == null || !READINGS.contains(reading.getString("verdict")) ? null : reading;
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /** Posts one request and records its usage; returns the parsed body, or null when the call failed. */
    private JSONObject post(ModelEntry entry, String url, JSONObject body, boolean continuation) {
        try {
            return request(entry, url, body, false, continuation);
        } catch (ModelCallFailed failure) {
            log.warn("Codex reading failed: {}", failure.getKind());
            return null;
        }
    }

    private JSONObject ask(ModelEntry entry, String input, String asOf, JSONObject fact, boolean continuation) {
        JSONObject body = new JSONObject(true);
        body.put("model", entry.getModelId());
        body.put("instructions", INSTRUCTIONS);
        body.put("input", input);
        body.put("tools", List.of(Map.of("type", "web_search")));
        try {
            return readReply(request(entry, responsesUrl(entry.getApiUrl()), body, true, continuation), asOf, fact);
        } catch (ModelCallFailed failure) {
            log.warn("Codex source check failed for {}: {}", fact.getString("id"), failure.getKind());
            String reason = failure.getKind().startsWith("http_")
                    ? "CODEX_HTTP_" + failure.getKind().substring(5) : "CODEX_OUTCOME_UNKNOWN";
            return verdict(fact, UNAVAILABLE, reason);
        }
    }

    private JSONObject request(ModelEntry entry, String url, JSONObject body, boolean responses, boolean continuation) {
        String system = responses ? body.getString("instructions")
                : body.getJSONArray("messages").getJSONObject(0).getString("content");
        String prompt = responses ? body.getString("input")
                : body.getJSONArray("messages").getJSONObject(1).getString("content");
        Supplier<JSONObject> send = () -> send(entry, url, body);
        Function<JSONObject, String> raw = responses ? CodexSourceVerifier::responseText
                : response -> response.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content");
        return modelCallService == null ? send.get()
                : modelCallService.call(entry.getModelId(), system, prompt, continuation, send, raw);
    }

    private JSONObject send(ModelEntry entry, String url, JSONObject body) {
        long started = System.currentTimeMillis();
        try {
            Request.Builder request = new Request.Builder().url(url).post(RequestBody.create(body.toJSONString(), JSON_TYPE));
            if (entry.getApiKey() != null && !entry.getApiKey().isBlank()) {
                request.header("Authorization", "Bearer " + entry.getApiKey().trim());
            }
            try (Response response = client.newCall(request.build()).execute()) {
                String text = response.body() == null ? null : response.body().string();
                if (callLog != null) {
                    callLog.recordApiCall(entry.getModelId(), System.currentTimeMillis() - started,
                            response.isSuccessful() ? "ok" : "http_" + response.code(), body, text);
                }
                if (!response.isSuccessful() || text == null) {
                    throw new ModelCallFailed("http_" + response.code(), "原文核对模型调用失败：HTTP " + response.code());
                }
                return JSON.parseObject(text);
            }
        } catch (ModelCallFailed failure) {
            throw failure;
        } catch (Exception failure) {
            if (callLog != null) {
                callLog.recordApiCall(entry.getModelId(), System.currentTimeMillis() - started, "error", body, null);
            }
            throw new ModelCallFailed("error", failure.getMessage());
        }
    }

    /**
     * Reads Codex's reply: where the source is and when it was published. Without a link or a date, or with a source
     * published after the meeting's as-of date, there is nothing to check; a reply carrying no reason goes on to the
     * program's own reading of the source.
     */
    static JSONObject readReply(JSONObject response, String asOf, JSONObject fact) {
        JSONObject reply = parseObject(responseText(response));
        String status = reply == null ? null : reply.getString("status");
        if (!VERIFIED.equals(status) && !CONTRADICTED.equals(status) && !NOT_FOUND.equals(status)) {
            return verdict(fact, UNAVAILABLE, "CODEX_REPLY_INVALID");
        }
        if (NOT_FOUND.equals(status)) return verdict(fact, NOT_FOUND, "SOURCE_NOT_FOUND");
        String statement = trimmed(reply.getString("statement"));
        String sourceUrl = trimmed(reply.getString("sourceUrl"));
        if (sourceUrl == null || ("G".equals(fact.getString("tier")) && statement == null)) {
            return verdict(fact, NOT_FOUND, "SOURCE_PROOF_MISSING");
        }
        LocalDate published;
        try {
            published = LocalDate.parse(String.valueOf(reply.getString("publishedAt")).trim());
        } catch (RuntimeException unparsable) {
            return verdict(fact, NOT_FOUND, "SOURCE_DATE_MISSING");
        }
        if (published.isAfter(LocalDate.parse(asOf))) return verdict(fact, NOT_FOUND, "SOURCE_AFTER_AS_OF");
        JSONObject found = verdict(fact, status, null);
        found.put("statement", statement);
        found.put("sourceUrl", stripTracking(sourceUrl));
        found.put("publishedAt", published.toString());
        return found;
    }

    private static String responseText(JSONObject response) {
        StringBuilder text = new StringBuilder();
        JSONArray output = response == null ? null : response.getJSONArray("output");
        for (int i = 0; output != null && i < output.size(); i++) {
            JSONObject item = output.getJSONObject(i);
            if (!"message".equals(item.getString("type"))) continue;
            JSONArray content = item.getJSONArray("content");
            for (int j = 0; content != null && j < content.size(); j++) {
                String part = content.getJSONObject(j).getString("text");
                if (part != null) text.append(part);
            }
        }
        return text.toString();
    }

    private static String prompt(String asOf, JSONObject fact) {
        StringBuilder sb = new StringBuilder();
        boolean gap = "G".equals(fact.getString("tier"));
        if (gap) {
            sb.append("截至 ").append(asOf).append("，用原文回答这个问题：").append(fact.getString("question")).append("\n");
        } else {
            sb.append("截至 ").append(asOf).append("，核对这条资料是否与原文一致：\n资料：").append(fact.getString("statement"))
                    .append("\n它回答的问题：").append(fact.getString("question")).append("\n");
            if (fact.getString("source") != null) sb.append("此前给出的来源：").append(fact.getString("source")).append("\n");
        }
        sb.append("规则：只采用 ").append(asOf).append(" 及以前发布的原文；quote 原样摘录原文中支撑判断的一句话；")
                .append("statement 用一句话写原文的说法，其中的数字必须原样出现在 quote 里；publishedAt 写原文的发布日期；")
                .append("sourceUrl 必须是你打开过的原文页面，不能凭记忆给链接；")
                .append("问题涉及比较或变化时，statement 写出比较双方的数值和日期，并都出现在 quote 中（quote 可以摘录两处原文，用“……”连接）。\n");
        if (gap) {
            sb.append("在原文里找到答案 status=VERIFIED；找不到原文 status=NOT_FOUND。\n");
        } else {
            sb.append("原文与资料一致 status=VERIFIED；原文说法不同 status=CONTRADICTED（statement 写原文的说法）；")
                    .append("找不到原文 status=NOT_FOUND。\n");
        }
        sb.append("只输出 JSON：{\"status\":\"\",\"statement\":\"\",\"quote\":\"\",\"sourceUrl\":\"\",\"publishedAt\":\"YYYY-MM-DD\"}");
        return sb.toString();
    }

    private static JSONObject verdict(JSONObject fact, String status, String reason) {
        JSONObject verdict = new JSONObject(true);
        verdict.put("factId", fact.getString("id"));
        verdict.put("status", status);
        if (reason != null) verdict.put("reason", reason);
        return verdict;
    }

    private static JSONObject withSource(JSONObject verdict, JSONObject reply, String quote) {
        if (quote != null) verdict.put("quote", quote);
        verdict.put("sourceUrl", reply.getString("sourceUrl"));
        verdict.put("publishedAt", reply.getString("publishedAt"));
        return verdict;
    }

    /** The registry stores the chat-completions URL; web search lives on the Responses endpoint beside it. */
    private static String responsesUrl(String apiUrl) {
        String base = apiUrl.replaceAll("/+$", "");
        if (base.endsWith("/chat/completions")) return base.substring(0, base.length() - "/chat/completions".length()) + "/responses";
        if (base.endsWith("/responses")) return base;
        return base + "/responses";
    }

    private static String stripTracking(String url) {
        return url.replaceAll("([?&])utm_[a-z]+=[^&#]*&?", "$1").replaceAll("[?&]$", "");
    }

    private static String firstNonBlank(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    private static String trimmed(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static JSONObject parseObject(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return JSON.parseObject(text.substring(start, end + 1));
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}
