package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2PeerResponseIntegrationTest extends CruxSlice2bFixture {
    @Test
    void authorsReceiveAllProblemsAnonymouslyAndKeepPartialAcceptanceAndInsistenceVerbatim() throws Exception {
        long id = meeting(3, EXTERNAL);
        mixedIssues();
        addSyntheticIssue(0, 3, "D3", "有别的解释", 9, 7);
        // Distinguish two otherwise identical opinions while retaining their original reasoning.
        Issue external = issues.remove(issues.size() - 1);
        issues.add(new Issue(0, 3, "D3", external.type, "请核对 F-11。" + external.explanation,
                block(callResource(9).getString("raw_reply_text"), "回应 7"), new double[5]));
        startAndRun(id);
        assertEquals(2, captured(id, RESPONSE).size());
        assertEquals(Set.of(member(id, 2), member(id, 3)), captured(id, RESPONSE).stream().map(c -> c.memberId).collect(Collectors.toSet()));
        for (Call call : captured(id, RESPONSE)) {
            List<Delivery> delivered = deliveries.get(call.memberId);
            assertEquals(call.memberId == member(id, 2) ? 2 : 6, delivered.size());
            assertEquals(delivered.size(), delivered.stream().map(d -> d.number).distinct().count());
            for (int n = 1; n <= delivered.size(); n++) {
                final int expected = n;
                assertTrue(delivered.stream().anyMatch(d -> d.number == expected));
            }
            assertTrue(call.prompt.contains(blind(number(id, call.memberId))));
            for (String instruction : List.of("每条意见恰好回应一次", "承认", "部分承认", "坚持", "完整事实编号", "保留：",
                    "不要求同意意见", "不重写整份答案", "不要联网或调用工具")) assertTrue(call.prompt.contains(instruction), instruction);
            String anonymous = call.prompt.substring(call.prompt.indexOf("同事意见 1（"));
            for (String secret : List.of(EXTERNAL, "fixture-甲", "fixture-乙", "fixture-丙", "审查者：", "reviewerMemberId")) {
                assertFalse(anonymous.contains(secret), "reviewer identity leaked: " + secret);
            }
            for (String other : List.of("甲", "乙", "丙")) assertFalse(anonymous.contains("「" + other + "」"));
            for (Delivery delivery : delivered) assertTrue(anonymous.contains(delivery.issue.explanation));
        }
        JSONArray ledger = section(id, "critiqueLedger");
        assertEquals(8, ledger.size());
        JSONObject partial = ledger.stream().map(x -> (JSONObject) x).filter(x -> "部分承认".equals(x.getString("response"))).findFirst().orElseThrow();
        Issue original = issues.stream().filter(i -> "部分承认".equals(i.response)).findFirst().orElseThrow();
        assertEquals(original.kept, partial.getString("kept"));
        assertEquals(original.reason, partial.getString("responseReason"));
        assertEquals(2, ledger.stream().map(x -> (JSONObject) x).filter(x -> "坚持".equals(x.getString("response"))).count());
        assertEquals(2, section(id, "peerResponses").size());
        assertTrue(captured(id, RESPONSE_REWRITE).isEmpty());
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @Test
    void missingResponseItemGetsOneNamedRewriteAndAcceptedRawReplyIsPublished() throws Exception {
        long id = meeting(3);
        mixedIssues();
        reply = call -> {
            String raw = peerReply(call);
            return RESPONSE.equals(call.stage) && call.memberId == member(id, 2)
                    ? raw.replace(block(raw, "回应 2"), "") : raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, RESPONSE_REWRITE).size());
        Call first = captured(id, RESPONSE).stream().filter(c -> c.memberId == member(id, 2)).findFirst().orElseThrow();
        Call rewrite = captured(id, RESPONSE_REWRITE).get(0);
        String repair = rewrite.prompt.substring(first.prompt.length());
        assertTrue(repair.contains("2") && repair.contains("回应"), repair);
        JSONObject response = authorRecord(id, "peerResponses", 2);
        assertFalse(response.getBooleanValue("failed"));
        assertEquals(rewrite.raw, response.getString("rawText"));
        assertEquals(2, requiredArray(response, "items").size());
        assertRewrite(id, RESPONSE, RESPONSE_REWRITE, 1);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "invalid response: {0}")
    @ValueSource(strings = {"missing", "duplicate", "unknown", "bad-choice", "missing-reason", "no-fact", "partial-without-kept", "blank-kept"})
    void failedResponsesLeaveEveryItemUnansweredButStillRequireReestimate(String defect) throws Exception {
        long id = meeting(3);
        addReplayIssue(1, 2, "D3", 1, 8, 3, new double[5]);
        addReplayIssue(3, 2, "D3", 6, 8, 2, new double[5]);
        failedResponses = true;
        reply = call -> {
            String raw = peerReply(call);
            if (!List.of(RESPONSE, RESPONSE_REWRITE).contains(call.stage)) return raw;
            switch (defect) {
                case "missing": return raw.replace(block(raw, "回应 2"), "");
                case "duplicate": return raw + block(raw, "回应 1");
                case "unknown": return raw + "【回应 99】坚持\n理由：F-1没有改变。\n";
                case "bad-choice": return raw.replace("】承认", "】同意");
                case "missing-reason": return raw.replaceAll("(?m)^理由：[^\\n]*", "");
                case "no-fact": return raw.replaceAll("(?m)^理由：[^\\n]*", "理由：我同意同事。");
                case "partial-without-kept": return raw.replace("】承认", "】部分承认");
                case "blank-kept": return raw.replace("】承认", "】部分承认\n保留：   ");
                default: throw new AssertionError(defect);
            }
        };
        startAndRun(id);
        assertEquals(1, captured(id, RESPONSE_REWRITE).size());
        JSONObject response = authorRecord(id, "peerResponses", 2);
        assertTrue(response.getBooleanValue("failed"));
        assertFalse(response.getString("reason").isBlank());
        assertTrue(response.toJSONString().contains("【回应"));
        JSONArray ledger = section(id, "critiqueLedger");
        assertEquals(2, ledger.size());
        for (Object raw : ledger) {
            JSONObject row = (JSONObject) raw;
            assertEquals("未回应", row.getString("response"));
            assertNull(row.get("changes"));
            assertNull(row.get("kept"));
        }
        assertEquals(1, captured(id, ESTIMATE).size(), "mandatory even after failed responses");
        assertTrue(captured(id, ESTIMATE).get(0).prompt.contains("未回应"));
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 2)), 4, 23, 40, 27, 6);
        // A successful critique with no valid response is neither established nor unreviewed; see fixture README.
        assertEquals("未回应", targetClass(id, 2, "D3").getString("classification"));
        assertRewrite(id, RESPONSE, RESPONSE_REWRITE, 1);
        assertConcluded(id);
    }

    @Test
    void unansweredCritiqueTakesPrecedenceOverACleanReviewAndDiscardsTheInvalidResponse() throws Exception {
        long id = meeting(3);
        addReplayIssue(1, 2, "D3", 1, 8, 3, new double[5]);
        failedResponses = true;
        reply = call -> {
            String raw = peerReply(call);
            return List.of(RESPONSE, RESPONSE_REWRITE).contains(call.stage)
                    ? raw + "\n【回应 99】坚持\n理由：F-1没有改变。\n" : raw;
        };
        startAndRun(id);
        List<Call> reviews = captured(id, REVIEW).stream().filter(c -> author(c) == 2).collect(Collectors.toList());
        assertEquals(2, reviews.size());
        String heading = "审查 " + target(id, 2, "D3");
        assertEquals(1, reviews.stream().filter(c -> block(c.raw, heading).contains("结论：没问题")).count());
        assertEquals(1, reviews.stream().filter(c -> block(c.raw, heading).contains("结论：有问题")).count());
        assertTrue(captured(id, REVIEW_REWRITE).isEmpty());
        assertEquals(1, captured(id, RESPONSE_REWRITE).size());
        assertTrue(authorRecord(id, "peerResponses", 2).getBooleanValue("failed"));
        JSONArray ledger = section(id, "critiqueLedger");
        assertEquals(1, ledger.size());
        assertEquals("未回应", ledger.getJSONObject(0).getString("response"));
        assertEquals("未回应", targetClass(id, 2, "D3").getString("classification"));
        assertEquals("经审查成立", targetClass(id, 2, "D1").getString("classification"));
        assertConcluded(id);
    }

    @Test
    void onlyInsistedItemsStillTriggerReestimateWithoutAnyImpactBlocks() throws Exception {
        long id = meeting(3);
        addSyntheticIssue(1, 3, "D3", "有别的解释", 9, 7);
        startAndRun(id);
        assertEquals(1, captured(id, RESPONSE).size());
        assertEquals(1, captured(id, ESTIMATE).size());
        assertFalse(captured(id, ESTIMATE).get(0).raw.contains("【影响"));
        assertTrue(requiredArray(authorRecord(id, "peerReestimates", 3), "influences").isEmpty());
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 3)), 4, 24, 39, 28, 5);
        assertEquals("最终分歧", targetClass(id, 3, "D3").getString("classification"));
        assertNull(section(id, "critiqueLedger").getJSONObject(0).get("changes"));
        assertConcluded(id);
    }
}
