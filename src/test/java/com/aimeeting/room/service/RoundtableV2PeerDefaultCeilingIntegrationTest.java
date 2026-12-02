package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2PeerDefaultCeilingIntegrationTest extends CruxSlice2cFixture {
    @Test
    void omittedSettingAllowsExactlySixtyPeerCallsIncludingReplyRewritesThenFinishes() throws Exception {
        long id = meeting(5, "fixture-external-a", "fixture-external-b", "fixture-external-c", "fixture-external-d");
        for (int author = 1; author <= 5; author++) {
            insist(author % 5 + 1, author, "D1", WITHDRAW);
            insist((author + 1) % 5 + 1, author, "D1", WITHDRAW);
            insist(0, author, "D1", WITHDRAW);
        }
        reply = call -> {
            String raw = replyStage(call);
            return REPLY.equals(call.stage) ? raw.replaceAll("(?m)^理由：.*", "") : raw;
        };
        startAndRun(id);
        assertEquals(60, peerCalls(id).size(), "default setting is sixty provider attempts per meeting");
        assertEquals(30, captured(id, REVIEW).size());
        assertEquals(5, captured(id, RESPONSE).size());
        assertFalse(captured(id, REPLY_REWRITE).isEmpty());
        assertEquals(30, section(id, "peerReplies").size());
        assertEquals(30, section(id, "critiqueLedger").size());
        assertTrue(section(id, "peerReplies").stream().map(x -> (JSONObject) x)
                .anyMatch(x -> !x.getBooleanValue("failed") && x.getString("rawText").contains("撤回")));
        for (Object raw : section(id, "peerReplies")) {
            JSONObject record = (JSONObject) raw;
            if (record.getBooleanValue("failed")) assertLimited(record);
        }
        assertTrue(section(id, "critiqueLedger").stream().map(x -> (JSONObject) x).anyMatch(x -> "未答复".equals(x.getString("reply"))));
        assertRewrite(id, REPLY, REPLY_REWRITE, captured(id, REPLY_REWRITE).size());
        assertConcluded(id);
    }
}
