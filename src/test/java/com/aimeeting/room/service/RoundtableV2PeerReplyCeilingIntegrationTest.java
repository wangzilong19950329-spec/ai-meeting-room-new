package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "ai.meeting.crux.max-peer-calls=12")
class RoundtableV2PeerReplyCeilingIntegrationTest extends CruxSlice2cFixture {
    @ParameterizedTest(name = "reply ceiling, first attempt invalid={0}")
    @ValueSource(booleans = {false, true})
    void ceilingInReplyStageKeepsCompletedRepliesAndRecordsEveryRemainingPairWithoutCalling(boolean invalid) throws Exception {
        long id = meeting(3, EXTERNAL);
        insist(1, 3, "D1", WITHDRAW);
        insist(2, 3, "D2", WITHDRAW);
        insist(0, 3, "D3", WITHDRAW);
        reply = call -> {
            String raw = replyStage(call);
            return invalid && REPLY.equals(call.stage) ? raw.replaceAll("(?m)^理由：.*", "") : raw;
        };
        startAndRun(id);
        assertEquals(12, peerCalls(id).size());
        assertEquals(9, captured(id, REVIEW).size());
        assertEquals(1, captured(id, RESPONSE).size());
        int called = captured(id, REPLY).size();
        assertTrue(called >= 1 && called < 3, "ceiling lands inside the reply stage irrespective of its ordering with re-estimate");
        assertEquals(3, section(id, "peerReplies").size());
        int limited = 0;
        for (Issue issue : issues) {
            JSONObject stored = replyRecord(id, issue.author, issue.reviewer);
            JSONObject row = ledgerRow(id, issue);
            if (stored.getBooleanValue("failed")) {
                limited++;
                assertLimited(stored);
                assertEquals("未答复", row.getString("reply"));
                assertEquals("最终分歧", targetClass(id, 3, issue.suffix).getString("classification"));
            } else {
                assertEquals("撤回", row.getString("reply"));
                assertEquals("经审查成立", targetClass(id, 3, issue.suffix).getString("classification"));
                assertNotNull(stored.getString("rawText"));
            }
        }
        assertTrue(limited > 0 && limited <= 3);
        if (!invalid) assertEquals(3 - called, limited);
        else {
            assertEquals(1, called, "a required rewrite consumes the last available slot or is itself blocked");
            JSONObject first = replyRecord(id, author(captured(id, REPLY).get(0)), reviewer(captured(id, REPLY).get(0)));
            String original = captured(id, REPLY).get(0).raw;
            assertTrue(java.util.stream.Stream.of(first.getString("rawText"), first.getString("firstRawReply"))
                    .anyMatch(text -> original.equals(text)), "returned invalid text remains inspectable");
        }
        assertTrue(section(id, "cruxes").isEmpty());
        assertTrue(section(id, "sourceChecks").isEmpty());
        assertStoredCalls(id);
        assertConcluded(id);
        var before = v2.modelCalls(id, null, null);
        freshService().run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(before, v2.modelCalls(id, null, null));
    }

    @Test
    void exactCeilingAllowsTheLastReestimateRewriteToSucceed() throws Exception {
        long id = meeting(3, EXTERNAL);
        opinion(1, 3, "D1", "承认", WITHDRAW);
        reply = call -> {
            String raw = replyStage(call);
            return ESTIMATE.equals(call.stage) ? "缺少结果题" : raw;
        };
        startAndRun(id);
        assertEquals(12, peerCalls(id).size());
        assertEquals(1, captured(id, ESTIMATE).size());
        assertEquals(1, captured(id, ESTIMATE_REWRITE).size(), "the twelfth call is allowed, only the thirteenth is prohibited");
        assertFalse(authorRecord(id, "peerReestimates", 3).getBooleanValue("fallback"));
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 3)), blindPoints(3));
        assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "re-estimate rewrite blocked, first reply parseable={0}")
    @ValueSource(booleans = {false, true})
    void blockedReestimateRewritePreservesFirstValidAnswerOrFallsBackWhenNothingParsed(boolean parseable) throws Exception {
        long id = meeting(3, EXTERNAL);
        opinion(1, 3, "D1", "承认", WITHDRAW);
        reply = call -> {
            String raw = replyStage(call);
            if (REVIEW.equals(call.stage) && captured(id, REVIEW).size() == 1)
                return raw.replace(block(raw, "审查 " + target(id, author(call), "D4")), "");
            if (ESTIMATE.equals(call.stage)) return parseable ? outcomeLine(9, 19, 39, 28, 5) + raw.substring(raw.indexOf('\n')) : "缺少结果题";
            return raw;
        };
        startAndRun(id);
        assertEquals(12, peerCalls(id).size());
        assertEquals(1, captured(id, REVIEW_REWRITE).size());
        assertEquals(1, captured(id, ESTIMATE).size());
        assertTrue(captured(id, ESTIMATE_REWRITE).isEmpty());
        JSONObject estimate = authorRecord(id, "peerReestimates", 3);
        assertTrue(estimate.getString("reason").contains(LIMIT));
        if (parseable) {
            assertFalse(estimate.getBooleanValue("failed"));
            assertFalse(estimate.getBooleanValue("fallback"));
            assertEquals(List.of("OUTCOME"), estimate.getJSONArray("unexplainedOutcome"));
            assertTrue(estimate.getString("reason").contains("未说明理由"));
            assertPoints(probabilities(estimate), 9, 19, 39, 28, 5);
            assertEquals(1, estimate.getJSONArray("influences").size());
            var options = apiView(id).getJSONObject("result").getJSONObject("finalOutcome").getJSONArray("options");
            assertEquals(.0567, options.getJSONObject(0).getDoubleValue("mean"), .000051);
        } else {
            assertLimited(estimate);
            assertTrue(estimate.getBooleanValue("fallback"));
            assertPoints(probabilities(estimate), blindPoints(3));
        }
        assertConcluded(id);
    }
}
