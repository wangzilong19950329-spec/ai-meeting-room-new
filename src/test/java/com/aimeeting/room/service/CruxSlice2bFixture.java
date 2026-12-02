package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Uses the frozen H2 harness, adding only scripted provider replies and observable API assertions. */
@ExtendWith(SpringExtension.class)
abstract class CruxSlice2bFixture extends CruxSlice1Fixture {
    static final String REVIEW = "crux-peer-review";
    static final String REVIEW_REWRITE = "crux-peer-review-rewrite";
    static final String RESPONSE = "crux-peer-response";
    static final String RESPONSE_REWRITE = "crux-peer-response-rewrite";
    static final String ESTIMATE = "crux-peer-reestimate";
    static final String ESTIMATE_REWRITE = "crux-peer-reestimate-rewrite";
    static final String EXTERNAL = "fixture-independent-ok";
    static final String UNAVAILABLE = "fixture-independent-401";
    static final List<String> BINS = List.of("A", "B", "C", "D", "E");
    static final JSONObject REPLAY = replay();
    static final Pattern OPINION = Pattern.compile("(?m)^同事意见 (\\d+)（(M\\d+-(?:O|D\\d+))）[ \\t]*\\r?\\n");
    final List<Issue> issues = new ArrayList<>();
    final Map<Long, List<Delivery>> deliveries = new LinkedHashMap<>();
    boolean failedResponses;

    @BeforeEach
    void setUpPeerReplies() { reply = this::peerReply; }

    long meeting(int count, String... reviewers) throws Exception {
        JSONObject request = request("CRUX");
        JSONArray requested = request.getJSONArray("members");
        while (requested.size() > count) requested.remove(requested.size() - 1);
        while (requested.size() < count) {
            int n = requested.size() + 1;
            requested.add(JSON.parseObject("{\"memberName\":\"席位" + n + "\",\"modelType\":\"fixture-" + n
                    + "\",\"persona\":\"独立分析" + n + "\"}"));
        }
        request.put("externalReviewerModelTypes", Arrays.asList(reviewers));
        JSONObject response = postJson("/api/meetings", request);
        assertOk(response);
        long id = response.getLongValue("data");
        seedInputs(id, visibleFacts());
        chinese = true;
        return id;
    }

    long member(long id, int number) { return seats(id).get(number - 1).getId(); }

    int number(long id, Long memberId) {
        for (int i = 0; i < seats(id).size(); i++) if (seats(id).get(i).getId().equals(memberId)) return i + 1;
        throw new AssertionError("Unknown member " + memberId);
    }

    String target(long id, int author, String suffix) { return "M" + member(id, author) + "-" + suffix; }

    int author(Call call) {
        Matcher target = Pattern.compile("M(\\d+)-(?:O|D\\d+)").matcher(call.prompt);
        assertTrue(target.find(), "review prompt must map every target to a stable member ID");
        return number(call.meetingId, Long.valueOf(target.group(1)));
    }

    int reviewer(Call call) {
        for (int i = 0; i < seats(call.meetingId).size(); i++) {
            if (seats(call.meetingId).get(i).getModelType().equals(call.model)) return i + 1;
        }
        return 0;
    }

    String peerReply(Call call) {
        switch (call.stage) {
            case BLIND:
            case REWRITE: return blind(number(call.meetingId, call.memberId));
            case REVIEW:
            case REVIEW_REWRITE:
                if (UNAVAILABLE.equals(call.model)) throw new ModelCallFailed("http_401", "Claude CLI 401 Unauthorized");
                return reviewReply(call);
            case RESPONSE:
            case RESPONSE_REWRITE: return responseReply(call);
            case ESTIMATE:
            case ESTIMATE_REWRITE: return estimateReply(call);
            case "crux-peer-reply":
            case "crux-peer-reply-rewrite": {
                Matcher numbers = Pattern.compile("答复 (\\d+)").matcher(call.prompt);
                Map<String, String> replies = new LinkedHashMap<>();
                while (numbers.find()) replies.put(numbers.group(1), "【答复 " + numbers.group(1)
                        + "】仍坚持\n理由：F-1只确定起点，推理上的不同解释仍存在。\n分歧类型：推理");
                assertFalse(replies.isEmpty(), "reply prompt must number its items");
                return String.join("\n\n", replies.values());
            }
            default: return defaultReply(call);
        }
    }

    String reviewReply(Call call) {
        int author = author(call), reviewer = reviewer(call);
        StringBuilder raw = new StringBuilder("先核对原文，再逐项判断。\n\n");
        for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) {
            Issue issue = issues.stream().filter(i -> i.author == author && i.reviewer == reviewer
                    && i.suffix.equals(suffix)).findFirst().orElse(null);
            raw.append("【审查 ").append(target(call.meetingId, author, suffix)).append("】结论：")
                    .append(issue == null ? "没问题\n说明：F-1只确定预测起点，未冒充未来观测。"
                            : "有问题\n问题类型：" + issue.type + "\n说明：" + issue.explanation).append("\n\n");
        }
        return raw.toString();
    }

    List<Delivery> received(Call call) {
        Matcher headings = OPINION.matcher(call.prompt);
        List<Delivery> result = new ArrayList<>();
        while (headings.find()) {
            int n = Integer.parseInt(headings.group(1));
            String target = headings.group(2);
            int start = headings.end();
            Matcher next = OPINION.matcher(call.prompt);
            int end = next.find(start) ? next.start() : call.prompt.length();
            String body = call.prompt.substring(start, end);
            List<Issue> matching = issues.stream().filter(i -> target(call.meetingId, i.author, i.suffix).equals(target)
                    && body.stripLeading().startsWith(i.explanation)).collect(Collectors.toList());
            assertEquals(1, matching.size(), "each anonymous opinion must preserve one complete review explanation: " + n);
            result.add(new Delivery(n, matching.get(0)));
        }
        assertFalse(result.isEmpty(), "response input must use the experiment's 同事意见 n（target） labels");
        deliveries.put(call.memberId, result);
        return result;
    }

    String responseReply(Call call) {
        StringBuilder raw = new StringBuilder();
        for (Delivery delivery : received(call)) {
            Issue issue = delivery.issue;
            raw.append("【回应 ").append(delivery.number).append("】").append(issue.response)
                    .append("\n理由：").append(issue.reason).append('\n');
            if (issue.kept != null) raw.append("保留：").append(issue.kept).append('\n');
            raw.append('\n');
        }
        return raw.toString();
    }

    String estimateReply(Call call) {
        int author = number(call.meetingId, call.memberId);
        List<Delivery> received = deliveries.get(call.memberId);
        assertNotNull(received, "re-estimate follows a response attempt");
        double[] finalPoints = blindPoints(author);
        Map<String, Integer> counted = new LinkedHashMap<>();
        StringBuilder impacts = new StringBuilder();
        if (!failedResponses) for (Delivery delivery : received) {
            Issue issue = delivery.issue;
            if ("坚持".equals(issue.response)) continue;
            Integer earlier = counted.putIfAbsent(issue.suffix, delivery.number);
            double[] delta = earlier == null ? issue.delta : new double[5];
            for (int b = 0; b < 5; b++) finalPoints[b] += delta[b];
            impacts.append("【影响 ").append(delivery.number).append("】\n").append(changesLine(delta)).append('\n')
                    .append(earlier == null ? "F-1只确定起点；按已接受的意见调整，保留的部分不另作概率调整。"
                            : "与意见 " + earlier + " 重合，合并入【影响 " + earlier + "】，不重复计数。")
                    .append("\n\n");
        }
        return outcomeLine(finalPoints) + "\n理由：F-1为起点，F-2只是历史参照；按同事意见及自己的回应重新权衡。\n\n" + impacts;
    }

    String outcomeLine(double... points) {
        StringBuilder line = new StringBuilder("【结果题】");
        for (int i = 0; i < 5; i++) line.append(outcome.getJSONArray("options").getJSONObject(i).getString("label"))
                .append('：').append(decimal(points[i])).append("%　");
        return line.toString().stripTrailing();
    }

    String changesLine(double... changes) {
        StringBuilder line = new StringBuilder("变化：");
        for (int i = 0; i < 5; i++) line.append(outcome.getJSONArray("options").getJSONObject(i).getString("label"))
                .append(' ').append(changes[i] > 0 ? "+" : "").append(decimal(changes[i])).append('　');
        return line.toString().stripTrailing();
    }

    static String decimal(double value) { return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value); }

    static String blind(int author) {
        JSONObject original = REPLAY.getJSONObject("blind").getJSONArray("members").getJSONObject((author - 1) % 3);
        StringBuilder raw = new StringBuilder("【结果题】");
        List<String> labels = List.of("跌超31%", "跌10–31%", "±10%以内", "涨10–31%", "涨超31%");
        for (int b = 0; b < 5; b++) raw.append(labels.get(b)).append('：')
                .append(decimal(original.getJSONObject("outcome").getDoubleValue(BINS.get(b)))).append("%　");
        raw.append("\n理由：").append(original.getString("reason")).append("\n\n");
        JSONArray drivers = original.getJSONArray("drivers");
        for (int d = 0; d < drivers.size(); d++) {
            JSONObject driver = drivers.getJSONObject(d);
            raw.append("【驱动 ").append(d + 1).append("】").append(driver.getString("claim"))
                    .append("\n依据：").append(driver.getString("evidence"))
                    .append("\n我的预测：").append(driver.getString("prediction"))
                    .append("\n什么情况说明我错了：").append(driver.getString("falsification"))
                    .append("\n对结果题的影响：").append(driver.getString("outcome_impact"))
                    .append("\n重要性：").append(driver.getIntValue("importance")).append("\n\n");
        }
        return raw.toString();
    }

    static double[] blindPoints(int author) {
        JSONObject values = REPLAY.getJSONObject("blind").getJSONArray("members").getJSONObject((author - 1) % 3).getJSONObject("outcome");
        return BINS.stream().mapToDouble(values::getDoubleValue).toArray();
    }

    void mixedIssues() {
        addReplayIssue(1, 2, "D3", 1, 8, 3, new double[]{0, 2, 2, -3, -1});
        addReplayIssue(3, 2, "D3", 6, 8, 2, new double[]{0, 2, 2, -3, -1});
        addReplayIssue(1, 3, "O", 2, 9, 8, new double[]{0, 0, 3, -3, 0});
        addReplayIssue(2, 3, "O", 4, 9, 2, new double[]{0, 0, 3, -3, 0});
        addReplayIssue(2, 3, "D2", 4, 9, 4, new double[]{0, 1, 0, -1, 0});
        addSyntheticIssue(1, 3, "D1", "跳步或跨期限", 9, 1);
        addSyntheticIssue(1, 3, "D3", "有别的解释", 9, 7);
    }

    void addReplayIssue(int reviewer, int author, String suffix, int reviewCall, int responseCall, int responseNumber, double[] delta) {
        String block = block(callResource(reviewCall).getString("raw_reply_text"), "审查 M" + author + "-" + suffix);
        issues.add(new Issue(reviewer, author, suffix, field(block, "问题类型"), field(block, "说明"),
                block(callResource(responseCall).getString("raw_reply_text"), "回应 " + responseNumber), delta));
    }

    void addSyntheticIssue(int reviewer, int author, String suffix, String type, int responseCall, int responseNumber) {
        String prompt = callResource(responseCall).getString("prompt");
        String heading = "同事意见 " + responseNumber + "（M" + author + "-" + suffix + "）\n";
        int start = prompt.indexOf(heading) + heading.length();
        int end = prompt.indexOf("\n\n", start);
        issues.add(new Issue(reviewer, author, suffix, type, prompt.substring(start, end),
                block(callResource(responseCall).getString("raw_reply_text"), "回应 " + responseNumber), new double[5]));
    }

    static JSONObject callResource(int n) { return REPLAY.getJSONArray("calls").getJSONObject(n - 1); }

    static String block(String raw, String heading) {
        Matcher match = Pattern.compile("(?ms)^【" + Pattern.quote(heading) + "】.*?(?=^【|\\z)").matcher(raw);
        assertTrue(match.find(), "missing replay block " + heading);
        return match.group().strip();
    }

    static String field(String block, String name) {
        Matcher field = Pattern.compile("(?ms)^" + Pattern.quote(name) + "：(.*?)(?=^(?:问题类型|说明|理由|保留)：|\\z)").matcher(block);
        return field.find() ? field.group(1).strip() : null;
    }

    JSONArray section(long id, String name) throws Exception { return requiredArray(apiView(id), name); }

    static JSONArray requiredArray(JSONObject owner, String name) {
        assertNotNull(owner, "missing owner for " + name);
        JSONArray value = owner.getJSONArray(name);
        assertNotNull(value, "view must expose " + name);
        return value;
    }

    JSONObject authorRecord(long id, String section, int author) throws Exception {
        return section(id, section).stream().map(x -> (JSONObject) x)
                .filter(x -> x.getLongValue("authorId") == member(id, author)).findFirst()
                .orElseThrow(() -> new AssertionError("missing " + section + " for author " + author));
    }

    JSONObject targetClass(long id, int author, String suffix) throws Exception {
        return section(id, "targetClasses").stream().map(x -> (JSONObject) x)
                .filter(x -> target(id, author, suffix).equals(x.getString("targetId"))).findFirst()
                .orElseThrow(() -> new AssertionError("missing class for " + target(id, author, suffix)));
    }

    void assertConcluded(long id) { assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus()); }

    void assertRewrite(long id, String stage, String rewriteStage, int count) {
        List<AiMeetingV2ModelCall> rows = v2.modelCalls(id, null, null);
        List<AiMeetingV2ModelCall> rewrites = rows.stream().filter(c -> rewriteStage.equals(c.getStage())).collect(Collectors.toList());
        assertEquals(count, rewrites.size(), "exactly one rewrite per failed reply");
        for (AiMeetingV2ModelCall rewrite : rewrites) {
            AiMeetingV2ModelCall first = rows.stream().filter(c -> c.getId().equals(rewrite.getParentCallId())).findFirst().orElseThrow();
            assertEquals(stage, first.getStage());
            assertEquals(1, first.getAttempt());
            assertEquals(2, rewrite.getAttempt());
            assertEquals(first.getMemberId(), rewrite.getMemberId());
            assertEquals(first.getModel(), rewrite.getModel());
        }
        assertStoredCalls(id);
    }

    static void assertPoints(JSONObject probabilities, double... expected) {
        assertNotNull(probabilities);
        assertEquals(BINS.size(), probabilities.size());
        for (int b = 0; b < 5; b++) assertEquals(expected[b] / 100, probabilities.getDoubleValue(BINS.get(b)), .000001, BINS.get(b));
    }

    static JSONObject probabilities(JSONObject answer) {
        return requiredArray(answer, "answers").getJSONObject(0).getJSONObject("probabilities");
    }

    static JSONObject replay() {
        try (InputStream stream = CruxSlice2bFixture.class.getResourceAsStream("/crux-slice2b/subtle-replay.json")) {
            assertNotNull(stream);
            return JSON.parseObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        } catch (Exception failure) { throw new AssertionError(failure); }
    }

    static final class Issue {
        final int reviewer, author;
        final String suffix, type, explanation, response, reason, kept;
        final double[] delta;

        Issue(int reviewer, int author, String suffix, String type, String explanation, String responseBlock, double[] delta) {
            this.reviewer = reviewer;
            this.author = author;
            this.suffix = suffix;
            this.type = type;
            this.explanation = explanation;
            this.response = responseBlock.substring(responseBlock.indexOf('】') + 1, responseBlock.indexOf('\n')).strip();
            this.reason = field(responseBlock, "理由");
            this.kept = field(responseBlock, "保留");
            this.delta = delta;
        }
    }

    static final class Delivery {
        final int number;
        final Issue issue;
        Delivery(int number, Issue issue) { this.number = number; this.issue = issue; }
    }
}
