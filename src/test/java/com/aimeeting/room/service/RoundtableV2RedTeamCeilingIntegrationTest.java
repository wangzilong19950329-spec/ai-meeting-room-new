package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "ai.meeting.crux.max-peer-calls=7")
class RoundtableV2RedTeamCeilingIntegrationTest extends CruxSlice2dFixture {
    @Test
    void ceilingBeforeRedCallRecordsSkippedWorkWithoutAPhantomProviderAttempt() throws Exception {
        long id = redMeeting(RED_MODEL);
        reply = call -> {
            String raw = redStage(call);
            if (REVIEW.equals(call.stage) && captured(id, REVIEW).size() == 1)
                return raw.replace(block(raw, "审查 " + target(id, author(call), "D4")), "");
            return raw;
        };
        startAndRun(id);
        assertEquals(6, captured(id, REVIEW).size());
        assertEquals(1, captured(id, REVIEW_REWRITE).size());
        assertTrue(captured(id, RED).isEmpty());
        assertTrue(captured(id, RED_REWRITE).isEmpty());
        assertEquals(7, peerCalls(id).size());
        assertLimited(redView(id));
        assertEquals(RED_MODEL, redView(id).getString("model"));
        assertTrue(requiredArray(redView(id), "blocks").isEmpty());
        assertTrue(section(id, "critiqueLedger").isEmpty());
        for (Object raw : section(id, "targetClasses")) assertEquals("经审查成立", ((JSONObject) raw).getString("classification"));
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @Test
    void redCallConsumesTheLastSlotAndAllExpandedResponsesBecomeUnanswered() throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinions();
        startAndRun(id);
        assertEquals(1, captured(id, RED).size());
        assertEquals(7, peerCalls(id).size());
        assertFalse(redView(id).getBooleanValue("failed"));
        assertEquals(8, section(id, "critiqueLedger").size());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertTrue(captured(id, ESTIMATE).isEmpty());
        assertTrue(captured(id, REPLY).isEmpty());
        for (Issue issue : redBlocks.keySet()) {
            assertEquals("未回应", redLedger(id, issue).getString("response"));
            assertEquals("未回应", targetClass(id, issue.author, issue.suffix).getString("classification"));
        }
        for (int a = 1; a <= 3; a++) {
            assertLimited(authorRecord(id, "peerResponses", a));
            JSONObject estimate = authorRecord(id, "peerReestimates", a);
            assertLimited(estimate);
            assertTrue(estimate.getBooleanValue("fallback"));
            assertPoints(probabilities(estimate), blindPoints(a));
        }
        assertEquals(apiView(id).getJSONObject("result").get("blindOutcome"), apiView(id).getJSONObject("result").get("finalOutcome"));
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @Test
    void blockedRedRewriteKeepsFirstRawTextAndDoesNotDeliverPartialBlocks() throws Exception {
        long id = redMeeting(RED_MODEL);
        String broken = redRaw(id).replace(block(redRaw(id), "红队 " + CENTER), "");
        reply = call -> RED.equals(call.stage) ? broken : redStage(call);
        startAndRun(id);
        assertEquals(1, captured(id, RED).size());
        assertEquals(7, peerCalls(id).size());
        assertTrue(captured(id, RED_REWRITE).isEmpty());
        assertLimited(redView(id));
        assertEquals(broken, redView(id).getString("firstRawReply"));
        assertTrue(requiredArray(redView(id), "blocks").isEmpty());
        assertTrue(section(id, "critiqueLedger").isEmpty());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertStoredCalls(id);
        assertConcluded(id);
    }
}
