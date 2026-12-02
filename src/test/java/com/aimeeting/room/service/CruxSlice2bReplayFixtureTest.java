package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CruxSlice2bReplayFixtureTest extends CruxSlice2bFixture {
    @Test
    void allTwelveExperimentCallsRetainTheirExactPromptsSystemsAndRawReplies() throws Exception {
        assertEquals(12, REPLAY.getJSONArray("calls").size());
        for (Object raw : REPLAY.getJSONArray("calls")) {
            JSONObject call = (JSONObject) raw;
            for (String field : List.of("system", "prompt", "raw_reply_text")) {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(call.getString(field).getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) hex.append(String.format("%02x", b & 255));
                assertEquals(call.getJSONObject("sha256").getString(field), hex.toString(), call.getString("file") + " " + field);
            }
        }
        assertTrue(callResource(9).getString("raw_reply_text").contains("【回应 1】部分承认"));
        assertTrue(callResource(9).getString("raw_reply_text").contains("保留："));
        assertTrue(callResource(9).getString("raw_reply_text").contains("【回应 7】坚持"));
    }

    @ParameterizedTest(name = "modified experiment blind author {0}")
    @ValueSource(ints = {1, 2, 3})
    void modifiedBlindFixturesPreserveReasoningAndParseWithTheFrozenBlindContract(int author) {
        Set<String> facts = visibleFacts().stream().map(x -> ((JSONObject) x).getString("id")).collect(Collectors.toSet());
        var parsed = SectionedChineseAnswerParser.blind(blind(author), outcome, facts, (long) author);
        assertNull(parsed.error);
        assertEquals(4, parsed.drivers.size());
        assertPoints(parsed.answers.getJSONObject(0).getJSONObject("probabilities"), blindPoints(author));
        JSONObject original = REPLAY.getJSONObject("blind").getJSONArray("members").getJSONObject(author - 1);
        assertEquals(original.getString("reason"), parsed.answers.getJSONObject(0).getJSONArray("reasons").getJSONObject(0).getString("text"));
        for (int d = 0; d < 4; d++) assertEquals(original.getJSONArray("drivers").getJSONObject(d).getString("evidence"), parsed.drivers.getJSONObject(d).getString("basis"));
        if (author == 2) assertTrue(blind(author).contains("375.1吨"));
        if (author == 3) assertTrue(blind(author).contains("合计的基准约为75%"));
    }

    @Test
    void scriptedRepliesExercisePartialAcceptanceInsistenceAndNonDuplicatedPointChanges() throws Exception {
        long id = meeting(3);
        mixedIssues();
        for (int author : List.of(2, 3)) {
            StringBuilder prompt = new StringBuilder();
            int n = 0;
            for (Issue issue : issues) if (issue.author == author) prompt.append("同事意见 ").append(++n).append('（')
                    .append(target(id, author, issue.suffix)).append("）\n").append(issue.explanation).append("\n\n");
            Call response = new Call(id, member(id, author), RESPONSE, "fixture", "", prompt.toString());
            String replied = responseReply(response);
            String estimate = estimateReply(new Call(id, member(id, author), ESTIMATE, "fixture", "", ""));
            assertEquals(author == 2 ? 2 : 5, deliveries.get(response.memberId).size());
            assertTrue(estimate.contains(outcomeLine(4, 25, 42, 24, 5)));
            assertTrue(estimate.contains(changesLine(0, 0, 0, 0, 0)));
            assertTrue(estimate.contains("合并入【影响"));
            if (author == 3) {
                assertTrue(replied.contains("】部分承认\n理由：") && replied.contains("保留："));
                assertTrue(replied.contains("】坚持\n理由："));
                Delivery insisted = deliveries.get(response.memberId).stream().filter(d -> "坚持".equals(d.issue.response)).findFirst().orElseThrow();
                assertFalse(estimate.contains("【影响 " + insisted.number + "】"));
            }
        }
        assertTrue(calls.isEmpty(), "fixture checks make no provider calls");
    }
}
