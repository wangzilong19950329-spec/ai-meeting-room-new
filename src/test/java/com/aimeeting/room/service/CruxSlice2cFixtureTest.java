package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CruxSlice2cFixtureTest extends CruxSlice2cFixture {
    @Test
    void scriptedInsistenceReusesExperimentAndReplyNumbersBelongToTheCurrentPair() throws Exception {
        long id = meeting(3);
        Issue original = insist(1, 3, "D3", WITHDRAW);
        insist(1, 3, "D1", FORECAST);
        insist(2, 3, "D2", FACTUAL);
        assertEquals(field(block(callResource(9).getString("raw_reply_text"), "回应 7"), "理由"), original.reason);
        assertTrue(callResource(9).getString("prompt").contains(original.explanation.substring(original.explanation.indexOf('：') + 1)));
        String prompt = "答复 1（" + target(id, 3, "D3") + "）\n原意见及作者回应\n\n答复 2（" + target(id, 3, "D1") + "）\n原意见及作者回应\n";
        Call call = new Call(id, member(id, 1), REPLY, seats(id).get(0).getModelType(), "", prompt);
        assertEquals("【答复 1】" + WITHDRAW + "\n\n【答复 2】" + FORECAST + "\n\n", replyStage(call));
        assertEquals(List.of("D3", "D1"), replyItems(call).stream().map(i -> i.issue.suffix).collect(java.util.stream.Collectors.toList()));
        assertTrue(calls.isEmpty());
    }

    @Test
    void frozen2bDefaultRouteMaintainsReasoningDisputesForEveryLocallyNumberedItem() throws Exception {
        long id = meeting(3);
        String prompt = "答复 1（" + target(id, 3, "D3") + "）\n原意见\n答复 2（" + target(id, 3, "O") + "）\n原意见\n";
        Call call = new Call(id, member(id, 1), REPLY, seats(id).get(0).getModelType(), "", prompt);
        String raw = peerReply(call);
        for (int n : List.of(1, 2)) {
            String item = block(raw, "答复 " + n);
            assertTrue(item.startsWith("【答复 " + n + "】仍坚持"));
            assertTrue(item.contains("理由：F-1"));
            assertTrue(item.contains("分歧类型：推理"));
        }
        assertFalse(raw.contains("可观察量："));
        assertTrue(calls.isEmpty());
    }
}
