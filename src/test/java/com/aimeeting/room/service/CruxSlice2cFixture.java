package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Reuses the experiment's blind answers, critiques and author responses at the provider boundary. */
@ExtendWith(SpringExtension.class)
abstract class CruxSlice2cFixture extends CruxSlice2bFixture {
    static final String REPLY = "crux-peer-reply";
    static final String REPLY_REWRITE = "crux-peer-reply-rewrite";
    static final String LIMIT = "超出调用上限";
    static final String WITHDRAW = "撤回\n理由：F-1只确定起点，作者没有把预测冒充已观测事实；撤回这条质疑。";
    static final String REASONING = "仍坚持\n理由：F-1不能支持这一推导，仍有其他解释。\n分歧类型：推理";
    static final String FACTUAL = "仍坚持\n理由：F-6的数字单位与原文口径仍待核实。\n分歧类型：事实口径";
    static final String OBSERVABLE = "未来130个交易日内，联邦基金目标区间上限较起点下降的基点数";
    static final String PREDICTION = "同期联邦基金目标区间上限较起点下降至少100个基点，与作者的不超过50个基点互斥。";
    static final String RESOLVING = "联邦基金目标区间公告；发布方：美联储；可判定日期：2027-07-01。";
    static final String FORECAST = "仍坚持\n理由：F-1界定起点，但我对同期宽松幅度的判断与作者不同。\n分歧类型：预测\n可观察量："
            + OBSERVABLE + "\n我的预测：" + PREDICTION + "\n判定数据：" + RESOLVING;
    static final Pattern REPLY_ITEM = Pattern.compile("(?m)^答复 (\\d+)（(M\\d+-(?:O|D\\d+))）[ \\t]*\\r?\\n");
    /** User request 2026-12-05: a partly accepted critique goes back to its reviewer like an insisted one. */
    static final List<String> NOT_FULLY_ACCEPTED = List.of("坚持", "部分承认");
    final Map<Issue, String> replyBodies = new LinkedHashMap<>();

    @BeforeEach
    void setUpReviewerReplies() { reply = this::replyStage; }

    String replyStage(Call call) {
        if (!List.of(REPLY, REPLY_REWRITE).contains(call.stage)) return peerReply(call);
        StringBuilder text = new StringBuilder();
        for (ReplyItem item : replyItems(call)) text.append("【答复 ").append(item.number).append('】')
                .append(replyBodies.getOrDefault(item.issue, REASONING)).append("\n\n");
        return text.toString();
    }

    Issue insist(int reviewer, int author, String suffix, String body) {
        return opinion(reviewer, author, suffix, "坚持", body);
    }

    Issue opinion(int reviewer, int author, String suffix, String stance, String body) {
        String explanation, response;
        if (author == 3 && suffix.equals("D3") && stance.equals("坚持")) {
            String prompt = callResource(9).getString("prompt"), heading = "同事意见 7（M3-D3）\n";
            int start = prompt.indexOf(heading) + heading.length();
            explanation = prompt.substring(start, prompt.indexOf("\n\n", start));
            response = block(callResource(9).getString("raw_reply_text"), "回应 7");
        } else {
            explanation = "F-1只确定预测起点，F-2只是历史参照，尚不能支撑此处推导出的预测范围。";
            response = "【回应 1】" + stance + "\n理由：F-1界定预测起点，F-2是历史参照；我保留对未来区间的独立判断。";
            if (stance.equals("部分承认")) response += "\n保留：保留预测方向，只承认历史参照不能保证未来区间。";
        }
        Issue issue = new Issue(reviewer, author, suffix, "有别的解释",
                "对作者" + author + "的" + suffix + "意见（审查者" + reviewer + "）：" + explanation, response, new double[5]);
        issues.add(issue);
        replyBodies.put(issue, body);
        return issue;
    }

    List<ReplyItem> replyItems(Call call) {
        Matcher headings = REPLY_ITEM.matcher(call.prompt);
        List<ReplyItem> result = new ArrayList<>();
        while (headings.find()) {
            String target = headings.group(2);
            List<Issue> matching = issues.stream().filter(i -> i.reviewer == reviewer(call)
                    && target(call.meetingId, i.author, i.suffix).equals(target) && NOT_FULLY_ACCEPTED.contains(i.response))
                    .collect(Collectors.toList());
            assertEquals(1, matching.size(), "reply items identify only this reviewer's insisted or partly accepted critique: " + target);
            result.add(new ReplyItem(Integer.parseInt(headings.group(1)), matching.get(0)));
        }
        assertFalse(result.isEmpty(), "reply input uses 答复 n（target） labels");
        assertEquals(result.size(), result.stream().map(i -> i.number).distinct().count());
        for (int n = 0; n < result.size(); n++) assertEquals(n + 1, result.get(n).number, "local numbering starts at one");
        return result;
    }

    JSONObject ledgerRow(long id, Issue issue) throws Exception {
        return rowFor(section(id, "critiqueLedger"), id, issue);
    }

    JSONObject rowFor(JSONArray rows, long id, Issue issue) {
        List<JSONObject> found = rows.stream().map(x -> (JSONObject) x).filter(x ->
                x.getLongValue("authorId") == member(id, issue.author)
                        && target(id, issue.author, issue.suffix).equals(x.getString("targetId"))
                        && (issue.reviewer == 0 ? x.get("reviewerMemberId") == null
                        : x.getLongValue("reviewerMemberId") == member(id, issue.reviewer))).collect(Collectors.toList());
        assertEquals(1, found.size(), "one durable row for each reviewer, author and target");
        return found.get(0);
    }

    JSONObject replyRecord(long id, int author, int reviewer) throws Exception {
        List<JSONObject> found = section(id, "peerReplies").stream().map(x -> (JSONObject) x)
                .filter(x -> x.getLongValue("authorId") == member(id, author)
                        && (reviewer == 0 ? x.get("reviewerMemberId") == null
                        : x.getLongValue("reviewerMemberId") == member(id, reviewer))).collect(Collectors.toList());
        assertEquals(1, found.size(), "one reply record per reviewer/author pair");
        return found.get(0);
    }

    List<AiMeetingV2ModelCall> peerCalls(long id) {
        return v2.modelCalls(id, null, null).stream().filter(c -> c.getStage().startsWith("crux-peer-"))
                .collect(Collectors.toList());
    }

    void assertLimited(JSONObject record) {
        assertNotNull(record);
        assertTrue(record.getBooleanValue("failed"));
        assertTrue(record.getString("reason").contains(LIMIT), record.toJSONString());
    }

    void assertNoNewSections(JSONObject view) {
        for (String name : List.of("peerReplies", "cruxes", "sourceChecks"))
            assertTrue(view.getJSONArray(name) == null || view.getJSONArray(name).isEmpty(), name);
    }

    void privateFact(long id, int author, String factId, String text) {
        JSONObject research = JSON.parseObject("{\"rounds\":[],\"facts\":[],\"visibleFactIds\":[]}");
        research.put("memberId", member(id, author));
        research.put("memberName", seats(id).get(author - 1).getMemberName());
        JSONObject fact = new JSONObject(true);
        fact.put("id", factId);
        fact.put("tier", "F");
        fact.put("statement", text);
        research.getJSONArray("facts").add(fact);
        research.getJSONArray("visibleFactIds").add(factId);
        store(id, "RESEARCH", member(id, author), research);
    }

    static final class ReplyItem {
        final int number;
        final Issue issue;
        ReplyItem(int number, Issue issue) { this.number = number; this.issue = issue; }
    }
}
