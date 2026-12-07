package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2RedTeamResumeIntegrationTest extends CruxSlice2dFixture {
    @ParameterizedTest
    @ValueSource(strings = {RED, RED_REWRITE, REPLY})
    void coldResumeReusesSuccessfulRedAttemptsAndPreservesDeliveryNumbersAndFinalLedger(String pauseStage) throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinions();
        reply = call -> RED_REWRITE.equals(pauseStage) && RED.equals(call.stage)
                ? redRaw(id).replace(block(redRaw(id), "红队 " + CENTER), "") : redStage(call);
        List<AiMeetingV2Record> initial = new ArrayList<>(records.selectByMeetingId(id));
        startAndRun(id);
        // Three red-team replies since partly accepted critiques are answered too (2026-12-07).
        assertEquals(REPLY.equals(pauseStage) ? 3 : 1, captured(id, pauseStage).size());
        JSONObject expected = apiView(id);
        List<String> expectedCalls = signatures(v2.modelCalls(id, null, null));
        records.deleteByMeetingId(id);
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        for (AiMeetingV2Record row : initial) store(id, row.getKind(), row.getMemberId(), JSON.parse(row.getPayload()));
        rooms.updateStatus(id, MeetingStatusEnum.CREATED.getCode());
        calls.clear();
        deliveries.clear();
        AtomicBoolean paused = new AtomicBoolean();
        onCall = call -> {
            if (pauseStage.equals(call.stage) && paused.compareAndSet(false, true)) rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
        };
        startAndRun(id);
        assertTrue(paused.get());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        assertNull(records.selectOne(id, "RESULT", 0L));
        List<AiMeetingV2ModelCall> before = v2.modelCalls(id, null, null);
        long epoch = rooms.selectById(id).getRunEpoch();
        assertEquals(1, before.stream().filter(c -> pauseStage.equals(c.getStage()) && "ok".equals(c.getStatus())).count());
        onCall = call -> { };
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        assertEquals(1, jobs.size());
        jobs.removeFirst();
        RoundtableV2Service fresh = freshService();
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        List<AiMeetingV2ModelCall> after = fresh.modelCalls(id, null, null);
        assertEquals(before, after.subList(0, before.size()));
        assertTrue(after.subList(before.size(), after.size()).stream().allMatch(c -> c.getRunEpoch() > epoch));
        assertEquals(expectedCalls, signatures(after), "same prompts, numbering, replies and provider count after restart");
        JSONObject resumed = apiView(id);
        for (String name : List.of("redTeam", "critiqueLedger", "targetClasses", "cruxes", "sourceChecks", "result"))
            assertEquals(expected.get(name), resumed.get(name), name);
        assertRewrite(id, RED, RED_REWRITE, RED_REWRITE.equals(pauseStage) ? 1 : 0);
        assertConcluded(id);
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(after, fresh.modelCalls(id, null, null));
    }
}
