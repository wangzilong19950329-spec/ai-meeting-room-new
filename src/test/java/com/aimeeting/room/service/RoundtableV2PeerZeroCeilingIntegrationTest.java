package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "ai.meeting.crux.max-peer-calls=0")
class RoundtableV2PeerZeroCeilingIntegrationTest extends CruxSlice2cFixture {
    @Test
    void zeroBudgetSkipsEveryReviewAsUnreviewedButKeepsBlindAndShadowCallsAndFinishes() throws Exception {
        long id = meeting(3, EXTERNAL);
        startAndRun(id);
        assertTrue(peerCalls(id).isEmpty());
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(3, captured(id, SHADOW).size());
        assertEquals(9, section(id, "peerReviews").size());
        for (Object raw : section(id, "peerReviews")) assertLimited((JSONObject) raw);
        assertEquals(15, section(id, "targetClasses").size());
        for (Object raw : section(id, "targetClasses")) assertEquals("未审", ((JSONObject) raw).getString("classification"));
        assertTrue(section(id, "critiqueLedger").isEmpty());
        assertTrue(section(id, "peerResponses").isEmpty());
        assertTrue(section(id, "peerReplies").isEmpty());
        for (int a = 1; a <= 3; a++) {
            JSONObject estimate = authorRecord(id, "peerReestimates", a);
            assertEquals("无意见，沿用盲答", estimate.getString("reason"));
            assertPoints(probabilities(estimate), blindPoints(a));
        }
        assertEquals(apiView(id).getJSONObject("result").get("blindOutcome"), apiView(id).getJSONObject("result").get("finalOutcome"));
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "CARD unaffected by zero peer budget, mode={0}")
    @NullSource
    @ValueSource(strings = "CARD")
    void cardMeetingsIgnoreReplyProtocolAndCeilingAndKeepTheirExactPrompts(String mode) throws Exception {
        JSONObject request = request(mode);
        request.put("externalReviewerModelTypes", List.of(EXTERNAL));
        JSONObject created = postJson("/api/meetings", request);
        assertOk(created);
        long id = created.getLongValue("data");
        seedInputs(id, JSON.parseArray("[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"公开资料支持判断\"}]"));
        startAndRun(id);
        for (String stage : List.of("research_plan", "divergence")) {
            assertEquals(3, captured(id, stage).size());
            assertEquals(resource("legacy-" + stage + "-prompt.txt"), captured(id, stage).get(0).prompt);
            assertEquals(resource("legacy-" + stage + "-system.txt"), captured(id, stage).get(0).system);
        }
        assertTrue(peerCalls(id).isEmpty());
        assertNoNewSections(apiView(id));
        assertConcluded(id);
    }
}
