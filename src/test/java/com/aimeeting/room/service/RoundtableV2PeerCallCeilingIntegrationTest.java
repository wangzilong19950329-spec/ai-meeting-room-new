package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@TestPropertySource(properties = "ai.meeting.crux.max-peer-calls=7")
class RoundtableV2PeerCallCeilingIntegrationTest extends CruxSlice2cFixture {
    @Test
    void ceilingInMiddleOfResponsesPersistsUnansweredBlindFallbackAndUnrepliedWorkWithoutPause() throws Exception {
        long id = meeting(3);
        insist(2, 1, "D1", REASONING);
        insist(3, 2, "D1", REASONING);
        insist(1, 3, "D1", REASONING);
        startAndRun(id);
        assertEquals(7, peerCalls(id).size());
        assertEquals(6, captured(id, REVIEW).size());
        assertEquals(1, captured(id, RESPONSE).size());
        assertTrue(captured(id, ESTIMATE).isEmpty());
        assertTrue(captured(id, REPLY).isEmpty());
        long answered = captured(id, RESPONSE).get(0).memberId;
        for (Issue issue : issues) {
            JSONObject response = authorRecord(id, "peerResponses", issue.author);
            JSONObject row = ledgerRow(id, issue);
            if (member(id, issue.author) == answered) {
                assertFalse(response.getBooleanValue("failed"));
                assertEquals("坚持", row.getString("response"));
                assertEquals("未答复", row.getString("reply"));
                assertLimited(replyRecord(id, issue.author, issue.reviewer));
                assertEquals("最终分歧", targetClass(id, issue.author, "D1").getString("classification"));
            } else {
                assertLimited(response);
                assertEquals("未回应", row.getString("response"));
                assertNull(row.get("reply"));
                assertEquals("未回应", targetClass(id, issue.author, "D1").getString("classification"));
            }
            JSONObject estimate = authorRecord(id, "peerReestimates", issue.author);
            assertLimited(estimate);
            assertTrue(estimate.getBooleanValue("fallback"));
            assertPoints(probabilities(estimate), blindPoints(issue.author));
        }
        assertEquals(apiView(id).getJSONObject("result").get("blindOutcome"), apiView(id).getJSONObject("result").get("finalOutcome"));
        assertEquals(1, section(id, "peerReplies").size(), "only an actual author insistence schedules a reply");
        assertStoredCalls(id);
        verify(workflow, never()).markReviewedEvidenceBlocked(eq(id), anyString());
        assertConcluded(id);
    }

    @ParameterizedTest(name = "review attempt uses ceiling slot: {0}")
    @ValueSource(strings = {"rewrite", "external-401", "transient-retry"})
    void reviewRewritesFailuresAndProviderRetriesAllConsumeBudget(String kind) throws Exception {
        long id = kind.equals("external-401") ? meeting(3, UNAVAILABLE) : meeting(3);
        reply = call -> {
            if (kind.equals("rewrite") && REVIEW.equals(call.stage) && captured(id, REVIEW).size() == 1) {
                String raw = reviewReply(call);
                return raw.replace(block(raw, "审查 " + target(id, author(call), "D1")), "");
            }
            if (kind.equals("transient-retry") && REVIEW.equals(call.stage) && captured(id, REVIEW).size() == 1)
                throw new ModelCallFailed("http_503", "provider fixture 503");
            return replyStage(call);
        };
        startAndRun(id);
        assertEquals(7, peerCalls(id).size(), "count provider attempts, not successful logical reviews");
        if (kind.equals("rewrite")) {
            assertEquals(6, captured(id, REVIEW).size());
            assertRewrite(id, REVIEW, REVIEW_REWRITE, 1);
            assertTrue(section(id, "peerReviews").stream().map(x -> (JSONObject) x).noneMatch(x -> x.getBooleanValue("failed")));
        } else if (kind.equals("transient-retry")) {
            assertEquals(7, captured(id, REVIEW).size());
            assertEquals(1, peerCalls(id).stream().filter(c -> "failed".equals(c.getStatus())).count());
            assertTrue(section(id, "peerReviews").stream().map(x -> (JSONObject) x).noneMatch(x -> x.getBooleanValue("failed")));
        } else {
            assertEquals(9, section(id, "peerReviews").size(), "all skipped assignments are visible");
            assertEquals(2, section(id, "peerReviews").stream().map(x -> (JSONObject) x)
                    .filter(x -> x.getBooleanValue("failed") && x.getString("reason").contains(LIMIT)).count());
            assertEquals(2, peerCalls(id).stream().filter(c -> "failed".equals(c.getStatus())).count());
        }
        assertEquals(calls.size(), v2.modelCalls(id, null, null).size());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertTrue(captured(id, ESTIMATE).isEmpty());
        assertTrue(captured(id, REPLY).isEmpty());
        assertConcluded(id);
    }

    @Test
    void lastAllowedResponseCanSucceedButItsRequiredRewriteCannotExceedCeiling() throws Exception {
        long id = meeting(3);
        insist(2, 1, "D1", REASONING);
        insist(3, 2, "D1", REASONING);
        reply = call -> RESPONSE.equals(call.stage) ? "【回应 99】坚持\n理由：F-1只确定起点。" : replyStage(call);
        startAndRun(id);
        assertEquals(7, peerCalls(id).size());
        assertEquals(1, captured(id, RESPONSE).size());
        assertTrue(captured(id, RESPONSE_REWRITE).isEmpty());
        for (Issue issue : issues) {
            assertLimited(authorRecord(id, "peerResponses", issue.author));
            assertEquals("未回应", ledgerRow(id, issue).getString("response"));
        }
        JSONObject failed = authorRecord(id, "peerResponses", number(id, captured(id, RESPONSE).get(0).memberId));
        assertTrue(failed.toJSONString().contains("【回应 99】"), "retain a returned but invalid final-budget attempt");
        assertConcluded(id);
    }

    @ParameterizedTest(name = "count rewrite within {0}")
    @ValueSource(strings = {"crux-peer-response", "crux-peer-reestimate"})
    void responseAndReestimateRewritesUseTheSameSharedBudget(String stage) throws Exception {
        long id = meeting(2);
        opinion(2, 1, "D1", "承认", REASONING);
        opinion(1, 2, "D1", "承认", REASONING);
        reply = call -> {
            String raw = replyStage(call);
            return stage.equals(call.stage) ? "缺少要求的分节" : raw;
        };
        startAndRun(id);
        assertEquals(7, peerCalls(id).size());
        assertEquals(2, captured(id, REVIEW).size());
        assertEquals(2, captured(id, RESPONSE).size());
        if (stage.equals(RESPONSE)) {
            assertEquals(2, captured(id, RESPONSE_REWRITE).size());
            assertEquals(1, captured(id, ESTIMATE).size());
            assertRewrite(id, RESPONSE, RESPONSE_REWRITE, 2);
            assertEquals(1, section(id, "peerReestimates").stream().map(x -> (JSONObject) x)
                    .filter(x -> x.getBooleanValue("failed") && x.getString("reason").contains(LIMIT)).count());
        } else {
            assertEquals(2, captured(id, ESTIMATE).size());
            assertEquals(1, captured(id, ESTIMATE_REWRITE).size());
            assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
            assertEquals(1, section(id, "peerReestimates").stream().map(x -> (JSONObject) x)
                    .filter(x -> x.getBooleanValue("failed") && x.getString("reason").contains(LIMIT)).count());
        }
        assertConcluded(id);
    }

    @Test
    void transientFailureAtLastSlotCannotSneakAnAutomaticRetryPastTheCeiling() throws Exception {
        long id = meeting(3, EXTERNAL);
        reply = call -> {
            if (REVIEW.equals(call.stage) && captured(id, REVIEW).size() == 7)
                throw new ModelCallFailed("http_503", "last-slot fixture 503");
            return replyStage(call);
        };
        startAndRun(id);
        assertEquals(7, peerCalls(id).size());
        assertEquals("failed", peerCalls(id).get(6).getStatus());
        assertTrue(peerCalls(id).get(6).getErrorMessage().contains("503"));
        assertEquals(3, section(id, "peerReviews").stream().map(x -> (JSONObject) x)
                .filter(x -> x.getBooleanValue("failed") && x.getString("reason").contains(LIMIT)).count());
        assertConcluded(id);
    }

    @ParameterizedTest(name = "cold budget resumes after provider outage={0}")
    @ValueSource(booleans = {false, true})
    void coldResumeCountsPriorEpochAttemptsAndKeepsSucceededCalls(boolean outage) throws Exception {
        long id = meeting(3);
        insist(2, 1, "D1", REASONING);
        insist(3, 2, "D1", REASONING);
        AtomicBoolean stopped = new AtomicBoolean();
        onCall = call -> {
            if (REVIEW.equals(call.stage) && captured(id, REVIEW).size() == 2 && stopped.compareAndSet(false, true)) {
                if (outage) throw new ModelCallFailed("http_401", "member fixture 401");
                rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
            }
        };
        startAndRun(id);
        assertTrue(stopped.get());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        List<AiMeetingV2ModelCall> before = v2.modelCalls(id, null, null);
        onCall = call -> { };
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        jobs.removeFirst();
        RoundtableV2Service fresh = freshService();
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(7, peerCalls(id).size(), "a new run epoch does not replenish the meeting budget");
        assertEquals(before, v2.modelCalls(id, null, null).subList(0, before.size()));
        assertEquals(outage ? 0 : 1, captured(id, RESPONSE).size());
        List<String> successes = peerCalls(id).stream().filter(c -> "ok".equals(c.getStatus()))
                .map(c -> c.getStage() + c.getMemberId() + c.getPromptText()).collect(Collectors.toList());
        assertEquals(successes.size(), successes.stream().distinct().count());
        assertConcluded(id);
        List<AiMeetingV2ModelCall> after = v2.modelCalls(id, null, null);
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(after, v2.modelCalls(id, null, null));
    }

    @Test
    void budgetBelongsToEachMeetingAndDoesNotCountBlindShadowOrResearchCalls() throws Exception {
        insist(2, 1, "D1", REASONING);
        insist(3, 2, "D1", REASONING);
        for (int run = 0; run < 2; run++) {
            long id = meeting(3);
            startAndRun(id);
            assertEquals(7, peerCalls(id).size());
            assertEquals(6, captured(id, REVIEW).size());
            assertEquals(1, captured(id, RESPONSE).size());
            assertEquals(3, captured(id, BLIND).size());
            assertEquals(3, captured(id, SHADOW).size());
            assertEquals(3, captured(id, "research_plan").size());
            assertStoredCalls(id);
            assertConcluded(id);
        }
    }
}
