package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** MEETING_MODE is an opt-in checkpoint; absence is the historical CARD behavior. */
class RoundtableV2CruxModeIntegrationTest extends CruxSlice1Fixture {
    @Test
    void creationPersistsCruxBeforeAnyModelCallAndStillGeneratesTheIssueCard() throws Exception {
        long id = create("CRUX");
        assertEquals("CRUX", record(id, MODE, 0L).getString("discussionMode"));
        assertEquals(1, records.selectByMeetingId(id).size());
        assertTrue(calls.isEmpty());
        assertTrue(jobs.isEmpty());
        assertEquals(MeetingStatusEnum.CREATED.getCode(), rooms.selectById(id).getStatus());
        store(id, "FACT_BASE", 0L, visibleFacts());
        store(id, "OUTCOME_Q", 0L, outcome);
        chinese = true;

        startAndRun(id);

        assertNotNull(v2.view(id).getIssueCard());
        assertEquals(2, v2.view(id).getIssueCard().getJSONArray("subQuestions").size());
        assertEquals(1, captured(id, "issue_card").size());
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        assertStoredCalls(id);
    }

    @ParameterizedTest(name = "CARD prompt compatibility: {0}")
    @NullSource
    @ValueSource(strings = "CARD")
    void omittedAndExplicitCardKeepTheOldPromptsByteForByte(String mode) throws Exception {
        long id = create(mode);
        assertTrue(records.selectByMeetingId(id).isEmpty(), "CARD needs no opt-in record");
        seedInputs(id, JSON.parseArray("[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"公开资料支持判断\"}]"));

        startAndRun(id);

        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        List<org.junit.jupiter.api.function.Executable> snapshots = new java.util.ArrayList<>();
        for (String stage : List.of("research_plan", "divergence")) {
            List<Call> stageCalls = captured(id, stage);
            assertEquals(3, stageCalls.size());
            snapshots.add(() -> assertEquals(resource("legacy-" + stage + "-prompt.txt"), stageCalls.get(0).prompt, stage + " prompt"));
            snapshots.add(() -> assertEquals(resource("legacy-" + stage + "-system.txt"), stageCalls.get(0).system, stage + " system"));
        }
        assertAll(snapshots);
        assertTrue(captured(id, BLIND).isEmpty());
        assertTrue(captured(id, SHADOW).isEmpty());
    }

    @ParameterizedTest(name = "unsupported mode: {0}")
    @ValueSource(strings = {"OTHER", "crux", " "})
    void unsupportedModeIsRefusedInsteadOfSilentlyBecomingCard(String mode) throws Exception {
        JSONObject response = postJson("/api/meetings", request(mode));
        assertNotEquals(200, response.getIntValue("code"));
        assertTrue(response.getString("msg").contains("模式"), response.toJSONString());
        assertTrue(calls.isEmpty());
        assertTrue(jobs.isEmpty());
    }

    @Test
    void topicWithoutPriceOutcomeCannotEnterCruxBlindAnswers() throws Exception {
        outcome = null;
        card.put("topic", "如何改善团队沟通");
        card.remove("priceSeries");
        when(domain.appliesTo(any())).thenReturn(false);
        JSONObject response = postJson("/api/meetings", request("CRUX"));
        if (response.getIntValue("code") != 200) {
            assertPriceOutcomeReason(response.getString("msg"));
            return;
        }
        long id = response.getLongValue("data");
        seedInputs(id, JSON.parseArray("[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"公开资料支持判断\"}]"));
        JSONObject started = postJson("/api/meetings/" + id + "/start", new JSONObject());
        if (started.getIntValue("code") != 200) {
            assertPriceOutcomeReason(started.getString("msg"));
            return;
        }
        assertEquals(1, jobs.size());
        jobs.removeFirst().run();
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        var reason = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(workflow).markReviewedEvidenceBlocked(eq(id), reason.capture());
        assertPriceOutcomeReason(reason.getValue());
        assertNull(records.selectOne(id, "RESULT", 0L));
        assertTrue(captured(id, BLIND).isEmpty());
        assertTrue(captured(id, "divergence").isEmpty(), "must not fall back to CARD");
        assertTrue(captured(id, SHADOW).isEmpty());
    }

    @Test
    void restartPreservesTheModeButClearsPriorAnswersAndShadowVotes() throws Exception {
        long id = seededCrux();
        long member = seats(id).get(0).getId();
        store(id, "ANSWER", member, JSON.parseObject("{\"obsolete\":true}"));
        store(id, CARD_ANSWER, member, JSON.parseObject("{\"obsolete\":true}"));
        store(id, "RESULT", 0L, JSON.parseObject("{\"obsolete\":true}"));
        rooms.updateStatus(id, MeetingStatusEnum.CONCLUDED.getCode());
        String savedMode = records.selectOne(id, MODE, 0L).getPayload();

        assertOk(postJson("/api/meetings/" + id + "/restart", new JSONObject()));

        assertEquals(savedMode, records.selectOne(id, MODE, 0L) == null ? null
                : records.selectOne(id, MODE, 0L).getPayload());
        assertEquals(List.of(MODE), records.selectByMeetingId(id).stream()
                .map(AiMeetingV2Record::getKind).collect(Collectors.toList()));
        assertEquals(MeetingStatusEnum.CREATED.getCode(), rooms.selectById(id).getStatus());
        store(id, "FACT_BASE", 0L, visibleFacts());
        store(id, "OUTCOME_Q", 0L, outcome);
        startAndRun(id);
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(3, captured(id, SHADOW).size());
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
    }

    @ParameterizedTest(name = "pause and cold service resume after {0}")
    @ValueSource(strings = {BLIND, SHADOW})
    void pauseResumeWithFreshServiceKeepsModeStableIdsAndCompletedCalls(String pauseStage) throws Exception {
        long id = seededCrux();
        long member = seats(id).get(0).getId();
        onCall = call -> {
            if (call.stage.equals(pauseStage) && Long.valueOf(member).equals(call.memberId)) {
                rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
            }
        };
        startAndRun(id);
        assertEquals(1, captured(id, pauseStage).size(), "exercise the requested pause boundary");
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        assertNull(records.selectOne(id, "RESULT", 0L));
        String answer = records.selectOne(id, "ANSWER", member).getPayload();
        String mode = records.selectOne(id, MODE, 0L).getPayload();
        List<AiMeetingV2ModelCall> before = v2.modelCalls(id, null, null);
        long epoch = rooms.selectById(id).getRunEpoch();
        onCall = call -> { };
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        assertEquals(1, jobs.size());
        jobs.removeFirst();
        RoundtableV2Service fresh = freshService();
        fresh.run(id, rooms.selectById(id).getRunEpoch());

        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        assertEquals(mode, records.selectOne(id, MODE, 0L).getPayload());
        assertEquals(answer, records.selectOne(id, "ANSWER", member).getPayload());
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(3, captured(id, SHADOW).size());
        List<AiMeetingV2ModelCall> after = fresh.modelCalls(id, null, null);
        assertEquals(before, after.subList(0, before.size()));
        assertTrue(after.subList(before.size(), after.size()).stream().allMatch(c -> c.getRunEpoch() > epoch));
        Map<String, String> checkpoints = payloads(id);
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(after, fresh.modelCalls(id, null, null));
        assertEquals(checkpoints, payloads(id));
    }

    private Map<String, String> payloads(long id) {
        Map<String, String> result = new TreeMap<>();
        for (AiMeetingV2Record row : records.selectByMeetingId(id)) {
            result.put(row.getKind() + ":" + row.getMemberId(), row.getPayload());
        }
        return result;
    }

    private static void assertPriceOutcomeReason(String reason) {
        assertNotNull(reason);
        assertTrue(reason.contains("价格") && (reason.contains("结果题") || reason.contains("OUTCOME")), reason);
    }
}
