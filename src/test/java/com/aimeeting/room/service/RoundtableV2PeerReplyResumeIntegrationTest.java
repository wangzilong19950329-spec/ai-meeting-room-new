package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2PeerReplyResumeIntegrationTest extends CruxSlice2cFixture {
    @ParameterizedTest(name = "reply resume at {0}, outage={1}")
    @CsvSource({"crux-peer-reply,false", "crux-peer-reply,true",
            "crux-peer-reply-rewrite,false", "crux-peer-reply-rewrite,true"})
    void coldResumeKeepsSucceededRepliesNumberingAndLedgerIdenticalToAnUninterruptedRun(String stage, boolean outage) throws Exception {
        long id = meeting(3, EXTERNAL);
        insist(1, 3, "D1", FORECAST);
        insist(1, 3, "D3", WITHDRAW);
        insist(2, 3, "D2", FACTUAL);
        insist(0, 3, "D4", WITHDRAW);
        reply = call -> {
            String raw = replyStage(call);
            return stage.equals(REPLY_REWRITE) && call.stage.equals(REPLY) ? raw.replaceAll("(?m)^理由：.*", "") : raw;
        };
        List<AiMeetingV2Record> initial = new ArrayList<>(records.selectByMeetingId(id));
        startAndRun(id);
        assertEquals(3, captured(id, REPLY).size());
        JSONObject expected = apiView(id);
        List<String> expectedCalls = successfulCalls(v2.modelCalls(id, null, null));
        records.deleteByMeetingId(id);
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        for (AiMeetingV2Record row : initial) store(id, row.getKind(), row.getMemberId(), JSON.parse(row.getPayload()));
        rooms.updateStatus(id, MeetingStatusEnum.CREATED.getCode());
        calls.clear();
        deliveries.clear();
        AtomicBoolean interrupted = new AtomicBoolean();
        onCall = call -> {
            long memberCalls = captured(id, stage).stream().filter(c -> c.memberId != null).count();
            if (call.stage.equals(stage) && call.memberId != null && memberCalls == (outage ? 2 : 1) && interrupted.compareAndSet(false, true)) {
                if (outage) throw new ModelCallFailed("http_401", "member reply provider 401 unavailable");
                rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
            }
        };
        startAndRun(id);
        assertTrue(interrupted.get());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        assertNull(records.selectOne(id, "RESULT", 0L));
        List<AiMeetingV2ModelCall> before = v2.modelCalls(id, null, null);
        assertEquals(1, before.stream().filter(c -> stage.equals(c.getStage()) && c.getMemberId() != null && "ok".equals(c.getStatus())).count());
        if (outage) {
            assertEquals(1, before.stream().filter(c -> stage.equals(c.getStage()) && "failed".equals(c.getStatus())).count());
            assertTrue(section(id, "peerReplies").stream().map(x -> (JSONObject) x)
                    .anyMatch(x -> x.getBooleanValue("failed") && x.getString("reason").contains("401")));
        }
        long oldEpoch = rooms.selectById(id).getRunEpoch();
        onCall = call -> { };
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        assertEquals(1, jobs.size());
        jobs.removeFirst();
        RoundtableV2Service fresh = freshService();
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        List<AiMeetingV2ModelCall> after = fresh.modelCalls(id, null, null);
        assertEquals(before, after.subList(0, before.size()));
        assertTrue(after.subList(before.size(), after.size()).stream().allMatch(c -> c.getRunEpoch() > oldEpoch));
        assertEquals(expectedCalls, successfulCalls(after), "successful raw calls, inputs and item numbers are never repeated or changed");
        for (AiMeetingV2ModelCall rewrite : after) if (REPLY_REWRITE.equals(rewrite.getStage())) {
            AiMeetingV2ModelCall first = after.stream().filter(c -> c.getId().equals(rewrite.getParentCallId())).findFirst().orElseThrow();
            assertEquals(REPLY, first.getStage());
            assertEquals(first.getMemberId(), rewrite.getMemberId());
        }
        JSONObject resumed = apiView(id);
        for (String name : List.of("critiqueLedger", "targetClasses", "cruxes", "sourceChecks", "result"))
            assertEquals(expected.get(name), resumed.get(name), name);
        assertEquals(3, section(id, "peerReplies").size());
        assertTrue(section(id, "peerReplies").stream().map(x -> (JSONObject) x).noneMatch(x -> x.getBooleanValue("failed")));
        assertConcluded(id);
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(after, fresh.modelCalls(id, null, null));
    }

    private static List<String> successfulCalls(List<AiMeetingV2ModelCall> calls) {
        return calls.stream().filter(c -> "ok".equals(c.getStatus())).map(c -> c.getStage() + "\n" + c.getMemberId()
                + "\n" + c.getModel() + "\n" + c.getSystemText() + "\n" + c.getPromptText() + "\n" + c.getRawReply()).collect(Collectors.toList());
    }
}
