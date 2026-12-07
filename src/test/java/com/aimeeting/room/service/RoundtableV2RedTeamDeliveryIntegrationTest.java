package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2RedTeamDeliveryIntegrationTest extends CruxSlice2dFixture {
    @Test
    void multipleSharedBlocksMayReferenceExistingOutcomeAndDriverTargetsAcrossMembers() throws Exception {
        long id = redMeeting(RED_MODEL);
        String first = block(redRaw(id), "红队 " + SHARED).replace(target(id, 1, "D1"), target(id, 1, "O"))
                .replace(target(id, 3, "D1"), target(id, 2, "D1"));
        String secondName = "共同判断 2";
        String second = block(redRaw(id), "红队 " + SHARED).replace(SHARED, secondName).replace("共同质疑：", "第二共同质疑：");
        redOpinionFromBlock(1, "O", SHARED, "承认", WITHDRAW, first);
        redOpinionFromBlock(2, "D1", SHARED, "承认", WITHDRAW, first);
        redOpinionFromBlock(1, "D1", secondName, "承认", WITHDRAW, second);
        redOpinionFromBlock(3, "D1", secondName, "承认", WITHDRAW, second);
        reply = call -> RED.equals(call.stage) ? CLEAN + "\n" + first + "\n\n" + second : redStage(call);
        startAndRun(id);
        assertEquals(4, section(id, "critiqueLedger").size());
        assertEquals(4, requiredArray(redView(id), "blocks").size());
        assertFalse(redView(id).getBooleanValue("failed"));
        assertTrue(captured(id, RED_REWRITE).isEmpty());
        for (Issue issue : redBlocks.keySet()) {
            assertEquals("承认", redLedger(id, issue).getString("response"));
            assertEquals("经审查修正", targetClass(id, issue.author, issue.suffix).getString("classification"));
        }
        assertEquals("经审查成立", targetClass(id, 2, "O").getString("classification"));
        assertEquals(3, captured(id, RESPONSE).size());
        assertEquals(3, captured(id, ESTIMATE).size());
        assertTrue(captured(id, REPLY).isEmpty());
        assertConcluded(id);
    }

    @Test
    void expandedCritiquesStayAnonymousAndDistinctThroughResponsesEstimatesLedgerAndPredictionCrux() throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinions();
        privateFact(id, 3, "F-901", "作者丙的私有线索，不进入共享底稿");
        startAndRun(id);
        assertEquals(8, section(id, "critiqueLedger").size(), "two outcome critiques per author plus two shared targets");
        assertEquals(3, captured(id, RESPONSE).size());
        assertEquals(3, captured(id, ESTIMATE).size());
        // Since 2026-12-07 each author's partly accepted CENTER critique also goes back to the red team: one reply per author.
        assertEquals(3, captured(id, REPLY).size());
        for (Call response : captured(id, RESPONSE)) {
            assertFalse(response.prompt.contains(RED_MODEL));
            assertFalse(response.prompt.contains("红队"));
            assertFalse(response.prompt.contains(DEVIATION));
            assertFalse(response.prompt.contains(CENTER));
            List<Delivery> delivered = deliveries.get(response.memberId);
            assertEquals(response.memberId == member(id, 2) ? 2 : 3, delivered.size());
            assertEquals(delivered.size(), delivered.stream().map(d -> d.number).distinct().count());
            assertEquals(2, delivered.stream().filter(d -> d.issue.suffix.equals("O")).count());
            for (int n = 1; n <= delivered.size(); n++) assertTrue(response.prompt.contains("同事意见 " + n + "（"));
        }
        for (Issue issue : redBlocks.keySet()) {
            JSONObject row = redLedger(id, issue);
            assertNull(row.get("reviewerMemberId"));
            assertEquals(RED_MODEL, row.getString("reviewerModel"));
            assertEquals(issue.type, row.getString("problemType"));
            assertEquals(issue.explanation, row.getString("explanation"));
            assertEquals(issue.response, row.getString("response"));
            assertEquals(issue.reason, row.getString("responseReason"));
            assertEquals(issue.kept, row.getString("kept"));
            if ("坚持".equals(issue.response)) {
                assertEquals("仍坚持", row.getString("reply"));
                assertEquals("预测", row.getString("disputeType"));
                assertNull(row.get("changes"));
            } else {
                assertNotNull(row.getJSONObject("changes"));
                for (String bin : BINS) assertEquals(0, row.getJSONObject("changes").getDoubleValue(bin));
                assertNotNull(row.getString("influenceText"));
                if ("部分承认".equals(issue.response)) assertEquals("撤回", row.getString("reply"), "the kept part stands");
                else assertNull(row.get("reply"));
            }
        }
        for (int a = 1; a <= 3; a++) {
            assertEquals("经审查修正", targetClass(id, a, "O").getString("classification"));
            assertPoints(probabilities(authorRecord(id, "peerReestimates", a)), blindPoints(a));
        }
        assertEquals("经审查修正", targetClass(id, 1, "D1").getString("classification"));
        assertEquals("最终分歧", targetClass(id, 3, "D1").getString("classification"));
        assertEquals("经审查成立", targetClass(id, 2, "D1").getString("classification"));
        for (Call any : captured(id, REPLY)) {
            assertNull(any.memberId);
            assertEquals(RED_MODEL, any.model);
            assertTrue(any.system.contains("红队审查员"));
            assertTrue(any.system.contains("不是议员"));
        }
        Issue insisted = redBlocks.keySet().stream().filter(i -> i.response.equals("坚持")).findFirst().orElseThrow();
        Call reply = captured(id, REPLY).stream().filter(c -> c.prompt.contains(insisted.explanation)).findFirst().orElseThrow();
        assertTrue(reply.prompt.contains(insisted.explanation));
        assertTrue(reply.prompt.contains(insisted.reason));
        assertTrue(reply.prompt.contains(record(id, "ANSWER", member(id, 3)).getString("rawText")));
        assertFalse(reply.prompt.contains("F-901"), "red-team reply uses the same shared facts as its review");
        assertFalse(reply.prompt.contains("作者丙的私有线索"));
        assertTrue(java.util.regex.Pattern.compile("答复 \\d+（" + target(id, 3, "D1") + "）").matcher(reply.prompt).find());
        JSONArray cruxes = section(id, "cruxes");
        assertEquals(1, cruxes.size());
        JSONObject crux = cruxes.getJSONObject(0);
        assertEquals("红队", crux.getString("source"));
        assertEquals(SHARED, crux.getString("blockName"));
        assertEquals(member(id, 3), crux.getLongValue("authorId"));
        assertNull(crux.get("reviewerMemberId"));
        assertEquals(RED_MODEL, crux.getString("reviewerModel"));
        assertEquals(target(id, 3, "D1"), crux.getString("targetId"));
        assertEquals(OBSERVABLE, crux.getString("observable"));
        assertEquals(PREDICTION, crux.getString("reviewerPrediction"));
        assertEquals(RESOLVING, crux.getString("resolvingData"));
        assertEquals(record(id, "ANSWER", member(id, 3)).getJSONArray("drivers").getJSONObject(0).getString("prediction"), crux.getString("authorPrediction"));
        assertStoredCalls(id);
        assertConcluded(id);
        JSONObject expected = apiView(id);
        int callCount = calls.size();
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        JSONObject cold = (JSONObject) JSON.toJSON(freshService().view(id));
        for (String name : List.of("redTeam", "peerResponses", "peerReestimates", "peerReplies", "critiqueLedger", "targetClasses", "cruxes", "result"))
            assertEquals(expected.get(name), cold.get(name), "durable view does not reconstruct from raw-call history: " + name);
        assertEquals(callCount, calls.size());
    }

    @Test
    void onlyProblemBlocksAreDeliveredAndAcceptedChangesEnterFinalPool() throws Exception {
        long id = redMeeting(RED_MODEL);
        for (int a = 1; a <= 3; a++) {
            Issue issue = redOpinion(a, "O", DEVIATION, "承认", WITHDRAW);
            issue.delta[2] = -3;
            issue.delta[3] = 3;
        }
        reply = call -> RED.equals(call.stage) ? block(redRaw(id), "红队 " + DEVIATION) + "\n\n【红队 " + CENTER + "】结论：没问题\n" : redStage(call);
        startAndRun(id);
        assertEquals(3, section(id, "critiqueLedger").size());
        for (int a = 1; a <= 3; a++) {
            assertEquals(1, deliveries.get(member(id, a)).size());
            double[] points = blindPoints(a);
            points[2] -= 3;
            points[3] += 3;
            assertPoints(probabilities(authorRecord(id, "peerReestimates", a)), points);
        }
        JSONObject result = apiView(id).getJSONObject("result");
        JSONArray blind = result.getJSONObject("blindOutcome").getJSONArray("options");
        JSONArray fin = result.getJSONObject("finalOutcome").getJSONArray("options");
        for (int b = 0; b < 5; b++) assertEquals(blind.getJSONObject(b).getDoubleValue("mean") + (b == 2 ? -.03 : b == 3 ? .03 : 0),
                fin.getJSONObject(b).getDoubleValue("mean"), .0001);
        assertEquals(result.get("finalOutcome"), result.get("outcome"));
        assertTrue(captured(id, REPLY).isEmpty());
        assertConcluded(id);
    }

    @Test
    void sameProviderKeepsExternalAndRedTeamRolesSeparateForTheSameAuthorAndTarget() throws Exception {
        long id = redMeeting(EXTERNAL, EXTERNAL);
        Issue ordinary = insist(0, 3, "D1", WITHDRAW);
        redOpinion(1, "D1", SHARED, "承认", WITHDRAW);
        Issue red = redOpinion(3, "D1", SHARED, "坚持", FORECAST);
        reply = call -> RED.equals(call.stage) ? CLEAN + "\n" + block(redRaw(id), "红队 " + SHARED) : redStage(call);
        startAndRun(id);
        assertEquals(9, captured(id, REVIEW).size());
        assertEquals(1, captured(id, RED).size());
        assertEquals(2, captured(id, REPLY).size());
        assertEquals(3, section(id, "critiqueLedger").size());
        for (Call call : captured(id, REPLY)) {
            assertNull(call.memberId);
            assertEquals(EXTERNAL, call.model);
            boolean isRed = call.system.contains("红队审查员");
            assertTrue(call.prompt.contains(isRed ? red.explanation : ordinary.explanation));
            assertFalse(call.prompt.contains(isRed ? ordinary.explanation : red.explanation));
        }
        List<JSONObject> ordinaryRows = section(id, "critiqueLedger").stream().map(x -> (JSONObject) x)
                .filter(x -> !"红队".equals(x.getString("source"))).collect(Collectors.toList());
        assertEquals(1, ordinaryRows.size());
        assertEquals("撤回", ordinaryRows.get(0).getString("reply"));
        assertEquals("仍坚持", redLedger(id, red).getString("reply"));
        assertEquals("最终分歧", targetClass(id, 3, "D1").getString("classification"));
        assertEquals(1, section(id, "cruxes").size());
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"withdraw", "fact", "invalid-twice", "401"})
    void redTeamRepliesUseExistingWithdrawalSourceCheckAndFailureRules(String scenario) throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinion(1, "D1", SHARED, "承认", WITHDRAW);
        Issue red = redOpinion(3, "D1", SHARED, "坚持", scenario.equals("withdraw") ? WITHDRAW : scenario.equals("fact") ? FACTUAL : FORECAST);
        reply = call -> {
            if (RED.equals(call.stage)) return CLEAN + "\n" + block(redRaw(id), "红队 " + SHARED);
            if (List.of(REPLY, REPLY_REWRITE).contains(call.stage)) {
                if (scenario.equals("401")) throw new ModelCallFailed("http_401", "red reply CLI 401 Unauthorized");
                if (scenario.equals("invalid-twice")) return redStage(call).replaceAll("(?m)^可观察量：.*", "");
            }
            return redStage(call);
        };
        startAndRun(id);
        assertEquals(1, captured(id, REPLY).size());
        JSONObject row = redLedger(id, red);
        assertEquals(scenario.equals("withdraw") ? "撤回" : scenario.equals("fact") ? "仍坚持" : "未答复", row.getString("reply"));
        assertEquals(scenario.equals("withdraw") ? "经审查成立" : "最终分歧", targetClass(id, 3, "D1").getString("classification"));
        assertTrue(section(id, "cruxes").isEmpty());
        if (scenario.equals("fact")) {
            assertEquals(1, section(id, "sourceChecks").size());
            assertEquals("红队", section(id, "sourceChecks").getJSONObject(0).getString("source"));
            assertEquals(SHARED, section(id, "sourceChecks").getJSONObject(0).getString("blockName"));
        } else assertTrue(section(id, "sourceChecks").isEmpty());
        if (scenario.equals("invalid-twice")) assertRewrite(id, REPLY, REPLY_REWRITE, 1);
        if (scenario.equals("401")) {
            assertTrue(captured(id, REPLY_REWRITE).isEmpty());
            assertTrue(section(id, "peerReplies").getJSONObject(0).getBooleanValue("failed"));
            assertTrue(section(id, "peerReplies").getJSONObject(0).getString("reason").contains("401"));
        }
        assertConcluded(id);
    }
}
