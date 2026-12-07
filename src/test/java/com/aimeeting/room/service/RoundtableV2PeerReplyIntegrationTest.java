package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RoundtableV2PeerReplyIntegrationTest extends CruxSlice2cFixture {
    @Test
    void repliesGroupOwnInsistedAndPartlyAcceptedItemsByReviewerAndAuthorWithOriginalAnswerAndVisibleFacts() throws Exception {
        long id = meeting(3, EXTERNAL);
        insist(1, 3, "D1", FORECAST);
        insist(1, 3, "D3", WITHDRAW);
        insist(2, 3, "D2", FACTUAL);
        insist(1, 2, "D1", REASONING);
        insist(0, 3, "D4", REASONING);
        opinion(2, 3, "O", "部分承认", WITHDRAW);
        privateFact(id, 3, "F-900", "作者独有的库存资料");
        privateFact(id, 1, "F-901", "审查者独有的仓单资料");
        String wholeAnswer = "作者独有开场。\r\n" + blind(3).replace("\n", "\r\n");
        reply = call -> BLIND.equals(call.stage) && call.memberId == member(id, 3) ? wholeAnswer : replyStage(call);
        onCall = call -> {
            if (REPLY.equals(call.stage)) {
                for (int author : List.of(2, 3)) assertNotNull(records.selectOne(id, "PEER_RESPONSE", member(id, author)));
                assertNull(records.selectOne(id, "RESULT", 0L));
            }
            if (RESPONSE.equals(call.stage) && captured(id, RESPONSE).size() == 1) {
                JSONArray changed = visibleFacts();
                changed.add(JSON.parseObject("{\"id\":\"F-902\",\"tier\":\"F\",\"statement\":\"审查后才新增的事实\"}"));
                records.updatePayload(records.selectOne(id, "FACT_BASE", 0L).getId(), changed.toJSONString());
            }
        };
        startAndRun(id);
        List<Call> replies = captured(id, REPLY);
        assertEquals(4, replies.size(), "one call per reviewer/author pair, not per critique");
        assertEquals(Set.of("1:3", "2:3", "1:2", "0:3"), replies.stream()
                .map(c -> reviewer(c) + ":" + author(c)).collect(Collectors.toSet()));
        for (Call call : replies) {
            List<ReplyItem> items = replyItems(call);
            List<Issue> expected = issues.stream().filter(i -> i.author == author(call) && i.reviewer == reviewer(call)
                    && NOT_FULLY_ACCEPTED.contains(i.response)).collect(Collectors.toList());
            assertEquals(Set.copyOf(expected), items.stream().map(i -> i.issue).collect(Collectors.toSet()));
            for (Issue issue : expected) {
                assertTrue(call.prompt.contains(issue.explanation), "original critique is intact");
                assertTrue(call.prompt.contains(issue.reason), "author's response reason is intact");
                assertTrue(call.prompt.contains("作者回应：" + issue.response));
                if (issue.kept != null) assertTrue(call.prompt.contains("作者保留：" + issue.kept), "the retained part is shown");
            }
            if (author(call) == 3 && reviewer(call) == 2) assertEquals(2, items.size(), "the partly accepted O joins D2");
            assertTrue(call.prompt.contains("作者部分承认时，只判断作者保留的部分"), "wording validated on meeting 108");
            for (Issue issue : issues) if (!expected.contains(issue)) assertFalse(call.prompt.contains(issue.explanation));
            assertTrue(call.prompt.contains(record(id, "ANSWER", member(id, author(call))).getString("rawText")));
            if (author(call) == 3) {
                assertTrue(call.prompt.contains(wholeAnswer));
                assertTrue(call.prompt.contains("F-900") && call.prompt.contains("作者独有的库存资料"));
                assertFalse(call.prompt.contains("F-901") || call.prompt.contains("审查者独有的仓单资料"));
            }
            assertFalse(call.prompt.contains("F-902") || call.prompt.contains("影子理由"));
            Call review = captured(id, REVIEW).stream().filter(c -> c.model.equals(call.model) && author(c) == author(call))
                    .findFirst().orElseThrow();
            assertEquals(review.system, call.system, "same member persona or neutral non-member role");
            for (Object raw : visibleFacts()) {
                JSONObject fact = (JSONObject) raw;
                assertTrue(call.prompt.contains(fact.getString("id")));
                assertTrue(call.prompt.contains(fact.getString(fact.containsKey("statement") ? "statement" : "question")), fact.getString("id"));
            }
            for (String token : List.of("撤回", "仍坚持", "理由：", "事实口径", "推理", "预测", "可观察量：", "我的预测：",
                    "判定数据：", "发布方", "可判定日期", "互斥", "同一", "不要联网或调用工具"))
                assertTrue(call.prompt.contains(token), "missing reply instruction " + token);
            JSONObject stored = replyRecord(id, author(call), reviewer(call));
            assertEquals(call.raw, stored.getString("rawText"));
            assertFalse(stored.getBooleanValue("failed"));
            assertEquals(items.size(), requiredArray(stored, "items").size());
            assertEquals(call.model, stored.getString("reviewerModel"));
            assertEquals(call.memberId, stored.getLong("reviewerMemberId"));
        }
        Call external = replies.stream().filter(c -> EXTERNAL.equals(c.model)).findFirst().orElseThrow();
        assertNull(external.memberId);
        assertTrue(external.system.contains("独立审查员") && external.system.contains("不是议员"));
        for (String stage : List.of(BLIND, SHADOW, RESPONSE, ESTIMATE))
            assertTrue(captured(id, stage).stream().noneMatch(c -> EXTERNAL.equals(c.model)));
        assertEquals(3, seats(id).size());
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "no reply for {0}")
    @ValueSource(strings = {"没意见", "承认", "回应失败"})
    void noReviewerCallForCleanFullyAcceptedOrUnansweredItems(String stance) throws Exception {
        long id = meeting(3);
        if (!stance.equals("没意见")) opinion(1, 3, "D1", stance.equals("回应失败") ? "坚持" : stance, REASONING);
        if (stance.equals("回应失败")) {
            failedResponses = true;
            reply = call -> {
                String raw = replyStage(call);
                return List.of(RESPONSE, RESPONSE_REWRITE).contains(call.stage) ? raw.replace("】坚持", "】不确定") : raw;
            };
        }
        startAndRun(id);
        assertTrue(captured(id, REPLY).isEmpty());
        assertTrue(captured(id, REPLY_REWRITE).isEmpty());
        assertTrue(section(id, "peerReplies").isEmpty());
        assertTrue(section(id, "cruxes").isEmpty());
        assertTrue(section(id, "sourceChecks").isEmpty());
        assertEquals(stance.equals("没意见") ? 0 : 1, captured(id, ESTIMATE).size());
        if (!stance.equals("没意见")) assertNull(section(id, "critiqueLedger").getJSONObject(0).get("reply"));
        assertConcluded(id);
    }

    /**
     * User request 2026-12-05: the reviewer answers the part the author kept. 撤回 means the kept part stands, so the
     * target was revised; 仍坚持 leaves the kept part disputed and a factual dispute goes to the source check.
     */
    @Test
    void aPartlyAcceptedCritiqueIsAnsweredOnItsRetainedPartAndClassifiedByTheReply() throws Exception {
        long id = meeting(3);
        Issue stands = opinion(1, 3, "D1", "部分承认", WITHDRAW);
        Issue disputed = opinion(2, 3, "D2", "部分承认", FACTUAL);
        startAndRun(id);
        assertEquals(2, captured(id, REPLY).size());
        assertEquals(List.of("坚持", "部分承认"),
                record(id, "PEER_RESPONSE", member(id, 3)).getJSONArray("replyStances").toJavaList(String.class));
        JSONObject standsRow = ledgerRow(id, stands);
        assertEquals("部分承认", standsRow.getString("response"));
        assertEquals(stands.kept, standsRow.getString("kept"));
        assertEquals("撤回", standsRow.getString("reply"));
        JSONObject disputedRow = ledgerRow(id, disputed);
        assertEquals("仍坚持", disputedRow.getString("reply"));
        assertEquals("事实口径", disputedRow.getString("disputeType"));
        assertEquals("经审查修正", targetClass(id, target(id, 3, "D1")));
        assertEquals("最终分歧", targetClass(id, target(id, 3, "D2")));
        JSONArray checks = section(id, "sourceChecks");
        assertEquals(1, checks.size());
        assertEquals("部分承认", checks.getJSONObject(0).getString("response"));
        assertEquals(disputed.kept, checks.getJSONObject(0).getString("kept"));
        assertConcluded(id);
    }

    private String targetClass(long id, String target) throws Exception {
        return section(id, "targetClasses").stream().map(x -> (JSONObject) x)
                .filter(x -> target.equals(x.getString("targetId"))).findFirst().orElseThrow().getString("classification");
    }

    @ParameterizedTest(name = "reply independent of re-estimate parse failure={0}")
    @ValueSource(booleans = {false, true})
    void reviewerRepliesRunEvenWhenReestimateChangesOutcomeOrFailsTwice(boolean failure) throws Exception {
        long id = meeting(3);
        Issue issue = insist(1, 3, "D1", WITHDRAW);
        reply = call -> List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)
                ? failure ? "结果题缺失" : outcomeLine(4, 24, 37, 30, 5) + "\n理由：F-1仍是起点，重新权衡但不接受质疑。"
                : replyStage(call);
        startAndRun(id);
        assertEquals(1, captured(id, REPLY).size());
        assertEquals(1, captured(id, ESTIMATE).size());
        assertEquals(failure ? 1 : 0, captured(id, ESTIMATE_REWRITE).size());
        assertEquals(failure, authorRecord(id, "peerReestimates", 3).getBooleanValue("fallback"));
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 3)), failure ? blindPoints(3) : new double[]{4, 24, 37, 30, 5});
        assertEquals("撤回", ledgerRow(id, issue).getString("reply"));
        assertEquals("经审查成立", targetClass(id, 3, "D1").getString("classification"));
        assertConcluded(id);
    }

    @Test
    void oneRewriteNamesEveryMissingDuplicateUnknownNumberAndInvalidPartThenStoresItsParent() throws Exception {
        long id = meeting(3);
        for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) insist(1, 3, suffix, REASONING);
        reply = call -> {
            String raw = replyStage(call);
            if (!REPLY.equals(call.stage)) return raw;
            return raw.replace(block(raw, "答复 1"), "")
                    .replace(block(raw, "答复 2"), "【答复 2】也许\n理由：F-1尚不足以裁决。")
                    .replace(block(raw, "答复 3"), "【答复 3】仍坚持\n理由：没有根据\n分歧类型：价值观")
                    .replace(block(raw, "答复 4"), "【答复 4】仍坚持\n理由：F-1不能决定未来。\n分歧类型：预测")
                    + "\n" + block(raw, "答复 2") + "\n【答复 99】撤回\n理由：F-1只确定起点。\n";
        };
        startAndRun(id);
        assertEquals(1, captured(id, REPLY_REWRITE).size());
        String correction = captured(id, REPLY_REWRITE).get(0).prompt.substring(captured(id, REPLY).get(0).prompt.length());
        String diagnostics = correction.substring(0, correction.indexOf("上一版原文："));
        for (String token : List.of("1", "2", "3", "4", "99", "缺", "重复", "未知", "也许", "理由", "分歧类型", "可观察量", "我的预测", "判定数据"))
            assertTrue(diagnostics.contains(token), diagnostics);
        JSONObject record = replyRecord(id, 3, 1);
        assertFalse(record.getBooleanValue("failed"));
        assertEquals(captured(id, REPLY).get(0).raw, record.getString("firstRawReply"));
        assertEquals(captured(id, REPLY_REWRITE).get(0).raw, record.getString("rawText"));
        assertEquals(5, section(id, "critiqueLedger").size());
        assertTrue(section(id, "critiqueLedger").stream().map(x -> (JSONObject) x).allMatch(x -> "仍坚持".equals(x.getString("reply"))));
        assertRewrite(id, REPLY, REPLY_REWRITE, 1);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "twice invalid reviewer reply: {0}")
    @ValueSource(strings = {"missing", "duplicate", "unknown", "choice", "reason", "no-fact", "invisible-fact",
            "type", "unknown-type", "observable", "prediction", "data", "publisher", "date"})
    void twiceInvalidReplyMarksWholePairUnrepliedAndKeepsRawFailureWithoutCreatingCrux(String defect) throws Exception {
        long id = meeting(3);
        insist(1, 3, "D1", FORECAST);
        insist(1, 3, "D3", WITHDRAW);
        reply = call -> {
            String raw = replyStage(call);
            if (!List.of(REPLY, REPLY_REWRITE).contains(call.stage)) return raw;
            int n = replyItems(call).stream().filter(x -> x.issue.suffix.equals("D1")).findFirst().orElseThrow().number;
            String heading = "答复 " + n, first = block(raw, heading), broken;
            switch (defect) {
                case "missing": return raw.replace(first, "");
                case "duplicate": return raw + first;
                case "unknown": return raw + "【答复 99】撤回\n理由：F-1只确定起点。\n";
                case "choice": broken = first.replace("】仍坚持", "】部分坚持"); break;
                case "reason": broken = first.replaceAll("(?m)^理由：.*", ""); break;
                case "no-fact": broken = first.replaceAll("(?m)^理由：.*", "理由：我仍不认同作者。"); break;
                case "invisible-fact": broken = first.replace("F-1", "F-99999"); break;
                case "type": broken = first.replace("分歧类型：预测", ""); break;
                case "unknown-type": broken = first.replace("分歧类型：预测", "分歧类型：价值观"); break;
                case "observable": broken = first.replace("可观察量：" + OBSERVABLE, "可观察量： "); break;
                case "prediction": broken = first.replace("我的预测：" + PREDICTION, ""); break;
                case "data": broken = first.replace("判定数据：" + RESOLVING, ""); break;
                case "publisher": broken = first.replace("发布方：美联储；", ""); break;
                case "date": broken = first.replace("可判定日期：2027-07-01。", ""); break;
                default: throw new AssertionError(defect);
            }
            return raw.replace(first, broken);
        };
        startAndRun(id);
        assertEquals(1, captured(id, REPLY).size());
        assertEquals(1, captured(id, REPLY_REWRITE).size());
        JSONObject failure = replyRecord(id, 3, 1);
        assertTrue(failure.getBooleanValue("failed"));
        assertFalse(failure.getString("reason").isBlank());
        assertEquals(captured(id, REPLY).get(0).raw, failure.getString("firstRawReply"));
        assertEquals(captured(id, REPLY_REWRITE).get(0).raw, failure.getString("rewriteRawReply"));
        for (Issue issue : issues) {
            JSONObject row = ledgerRow(id, issue);
            assertEquals("坚持", row.getString("response"));
            assertEquals("未答复", row.getString("reply"), "a valid withdrawal in an invalid whole reply must not be salvaged");
            for (String field : List.of("replyReason", "disputeType", "observable", "reviewerPrediction", "resolvingData")) assertNull(row.get(field));
            assertEquals("最终分歧", targetClass(id, 3, issue.suffix).getString("classification"));
        }
        assertTrue(section(id, "cruxes").isEmpty());
        assertTrue(section(id, "sourceChecks").isEmpty());
        assertRewrite(id, REPLY, REPLY_REWRITE, 1);
        assertConcluded(id);
    }

    @Test
    void externalReviewerReply401IsDurableUnrepliedAndDoesNotPauseOrSuppressMemberReply() throws Exception {
        long id = meeting(3, EXTERNAL);
        Issue external = insist(0, 3, "D1", FORECAST);
        Issue internal = insist(1, 3, "D3", WITHDRAW);
        reply = call -> {
            if (REPLY.equals(call.stage) && EXTERNAL.equals(call.model)) throw new ModelCallFailed("http_401", "Claude CLI 401 Unauthorized");
            return replyStage(call);
        };
        startAndRun(id);
        assertEquals(2, captured(id, REPLY).size());
        assertTrue(captured(id, REPLY_REWRITE).isEmpty());
        JSONObject failure = replyRecord(id, 3, 0);
        assertTrue(failure.getBooleanValue("failed"));
        assertTrue(failure.getString("reason").contains("401"));
        assertEquals(EXTERNAL, failure.getString("reviewerModel"));
        assertNull(failure.get("reviewerMemberId"));
        assertEquals("未答复", ledgerRow(id, external).getString("reply"));
        assertEquals("撤回", ledgerRow(id, internal).getString("reply"));
        assertEquals("最终分歧", targetClass(id, 3, "D1").getString("classification"));
        assertEquals("经审查成立", targetClass(id, 3, "D3").getString("classification"));
        assertTrue(section(id, "cruxes").isEmpty());
        List<AiMeetingV2ModelCall> stored = v2.modelCalls(id, null, null);
        assertEquals(calls.size(), stored.size());
        AiMeetingV2ModelCall failed = stored.stream().filter(c -> REPLY.equals(c.getStage()) && EXTERNAL.equals(c.getModel())).findFirst().orElseThrow();
        assertEquals("failed", failed.getStatus());
        assertTrue(failed.getErrorMessage().contains("401"));
        assertNull(failed.getMemberId());
        verify(workflow, never()).markReviewedEvidenceBlocked(eq(id), anyString());
        assertConcluded(id);
    }
}
