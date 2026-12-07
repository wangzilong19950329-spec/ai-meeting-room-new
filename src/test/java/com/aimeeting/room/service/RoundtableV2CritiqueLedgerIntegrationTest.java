package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2CritiqueLedgerIntegrationTest extends CruxSlice2bFixture {
    private static final List<String> NOT_FULLY_ACCEPTED = CruxSlice2cFixture.NOT_FULLY_ACCEPTED;
    @Test
    void ledgerPreservesEachCritiqueAndItsResponseAndCountsOverlappingImpactsOnlyOnce() throws Exception {
        long id = meeting(3);
        mixedIssues();
        startAndRun(id);
        JSONArray ledger = section(id, "critiqueLedger");
        assertEquals(7, ledger.size());
        for (Issue issue : issues) {
            List<JSONObject> rows = ledger.stream().map(x -> (JSONObject) x)
                    .filter(x -> x.getLongValue("authorId") == member(id, issue.author)
                            && x.getLongValue("reviewerMemberId") == member(id, issue.reviewer)
                            && target(id, issue.author, issue.suffix).equals(x.getString("targetId"))).collect(Collectors.toList());
            assertEquals(1, rows.size());
            JSONObject row = rows.get(0);
            assertEquals(issue.type, row.getString("problemType"));
            assertEquals(issue.explanation, row.getString("explanation"));
            assertEquals(issue.response, row.getString("response"));
            assertEquals(issue.kept, row.getString("kept"));
            assertEquals(issue.reason, row.getString("responseReason"));
            if ("坚持".equals(issue.response)) assertNull(row.get("changes"));
            else {
                assertEquals(5, row.getJSONObject("changes").size());
                assertFalse(row.getString("influenceText").isBlank());
            }
        }
        for (int author : List.of(2, 3)) {
            double[] expected = author == 2 ? new double[]{0, 2, 2, -3, -1} : new double[]{0, 1, 3, -4, 0};
            final int owner = author;
            List<JSONObject> changed = ledger.stream().map(x -> (JSONObject) x)
                    .filter(x -> x.getLongValue("authorId") == member(id, owner) && x.getJSONObject("changes") != null).collect(Collectors.toList());
            for (int b = 0; b < 5; b++) {
                String bin = BINS.get(b);
                assertEquals(expected[b], changed.stream().mapToDouble(x -> x.getJSONObject("changes").getDoubleValue(bin)).sum(), .000001);
            }
            JSONObject duplicate = changed.stream().filter(x -> x.getJSONObject("changes").values().stream()
                    .allMatch(v -> ((Number) v).doubleValue() == 0) && x.getString("influenceText").contains("合并"))
                    .findFirst().orElseThrow(() -> new AssertionError("overlapping critique must name the earlier influence"));
            assertTrue(duplicate.getString("influenceText").contains("【影响 "));
        }
        assertEquals(15, section(id, "targetClasses").size());
        // The fixture's reviewers always reply 仍坚持, and since 2026-12-07 a partial concession is replied to as well,
        // so a target with an insisted or partly accepted critique ends disputed; one only conceded was revised.
        for (int author = 1; author <= 3; author++) for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) {
            final int owner = author;
            List<String> stances = issues.stream().filter(i -> i.author == owner && i.suffix.equals(suffix))
                    .map(i -> i.response).collect(Collectors.toList());
            String expected = stances.stream().anyMatch(NOT_FULLY_ACCEPTED::contains) ? "最终分歧"
                    : stances.contains("承认") ? "经审查修正" : "经审查成立";
            assertEquals(expected, targetClass(id, author, suffix).getString("classification"), target(id, author, suffix));
        }
        assertEquals("最终分歧", targetClass(id, 3, "D3").getString("classification"), "the insisted replay critique");
        assertTrue(issues.stream().anyMatch(i -> "部分承认".equals(i.response)), "the replay has a partial concession");
        assertConcluded(id);
    }

    @Test
    void anInsistenceTakesPrecedenceOverAnotherReviewersAcceptedCritiqueOnTheSameTarget() throws Exception {
        long id = meeting(3);
        addSyntheticIssue(1, 3, "D3", "有别的解释", 9, 7);
        addReplayIssue(2, 3, "D3", 4, 9, 5, new double[5]);
        startAndRun(id);
        assertEquals(2, section(id, "critiqueLedger").size());
        assertEquals("最终分歧", targetClass(id, 3, "D3").getString("classification"));
    }

    @Test
    void blindAndFinalPoolsUseEqualMemberWeightsAndRecordLargestPairwiseCumulativeGaps() throws Exception {
        long id = meeting(3);
        mixedIssues();
        startAndRun(id);
        JSONObject result = apiView(id).getJSONObject("result");
        assertPool(result.getJSONObject("blindOutcome"), 3, .04, .2333, .3967, .2767, .0533);
        assertPool(result.getJSONObject("finalOutcome"), 3, .04, .2433, .4133, .2533, .05);
        assertEquals(1, result.getDoubleValue("blindMaxCumulativeGapPp"), .000001);
        assertEquals(4, result.getDoubleValue("finalMaxCumulativeGapPp"), .000001);
        assertEquals(result.getJSONObject("finalOutcome"), result.getJSONObject("outcome"), "existing result consumers see final outcomes");
        assertEquals(result, record(id, "RESULT", 0));
        for (int author = 1; author <= 3; author++) assertPoints(probabilities(record(id, "ANSWER", member(id, author))), blindPoints(author));
    }

    @Test
    void aLargeCumulativeGapIsRecordedWithoutStartingAnyAdditionalStage() throws Exception {
        long id = meeting(2);
        reply = call -> {
            String raw = peerReply(call);
            if (BLIND.equals(call.stage) && call.memberId == member(id, 1)) return outcomeLine(60, 20, 10, 5, 5) + raw.substring(raw.indexOf('\n'));
            return raw;
        };
        startAndRun(id);
        JSONObject result = apiView(id).getJSONObject("result");
        assertPool(result.getJSONObject("blindOutcome"), 2, .32, .215, .25, .16, .055);
        assertEquals(56, result.getDoubleValue("blindMaxCumulativeGapPp"), .000001);
        assertEquals(56, result.getDoubleValue("finalMaxCumulativeGapPp"), .000001);
        assertEquals(2, captured(id, REVIEW).size());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertTrue(captured(id, ESTIMATE).isEmpty());
        assertEquals(List.of("research_plan", BLIND, SHADOW, REVIEW).stream().sorted().collect(Collectors.toList()),
                calls.stream().map(c -> c.stage).distinct().sorted().collect(Collectors.toList()));
        assertConcluded(id);
    }

    @Test
    void failedReestimateContributesItsBlindDistributionToTheFinalPool() throws Exception {
        long id = meeting(3);
        mixedIssues();
        reply = call -> {
            String raw = peerReply(call);
            return List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage) && call.memberId == member(id, 2)
                    ? raw.replace("跌超31%：4%", "") : raw;
        };
        startAndRun(id);
        JSONObject result = apiView(id).getJSONObject("result");
        assertPool(result.getJSONObject("finalOutcome"), 3, .04, .2367, .4067, .2633, .0533);
        assertEquals(4, result.getDoubleValue("finalMaxCumulativeGapPp"), .000001);
        assertTrue(authorRecord(id, "peerReestimates", 2).getBooleanValue("fallback"));
    }

    @Test
    void coldApiViewRetainsReviewsResponsesImpactsLedgerClassesAndBothPoolsWithoutCallHistory() throws Exception {
        long id = meeting(3);
        mixedIssues();
        startAndRun(id);
        JSONObject before = apiView(id);
        for (String section : List.of("peerReviews", "peerResponses", "peerReestimates", "critiqueLedger", "targetClasses")) {
            assertFalse(requiredArray(before, section).isEmpty());
        }
        for (Call call : captured(id, REVIEW)) {
            assertTrue(before.getJSONArray("peerReviews").stream().map(x -> (JSONObject) x)
                    .anyMatch(x -> call.raw.equals(x.getString("rawText"))));
        }
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        int callCount = calls.size();
        JSONObject cold = (JSONObject) JSON.toJSON(freshService().view(id));
        JSONObject api = apiView(id);
        for (String section : List.of("peerReviews", "peerResponses", "peerReestimates", "critiqueLedger", "targetClasses", "result")) {
            assertEquals(before.get(section), cold.get(section), section);
            assertEquals(before.get(section), api.get(section), section);
        }
        assertTrue(cold.toJSONString().contains("变化："));
        assertEquals(callCount, calls.size());
    }

    @Test
    void aPreChangeCompletedCruxMeetingStillViewsWithoutInventingDeliberationSections() throws Exception {
        long id = meeting(3);
        JSONObject old = object("completed-view.json");
        store(id, "RESULT", 0, old.getJSONObject("result"));
        for (int i = 0; i < 3; i++) {
            JSONObject answer = old.getJSONArray("answers").getJSONObject(i);
            answer.put("memberId", member(id, i + 1));
            store(id, "ANSWER", member(id, i + 1), answer);
        }
        rooms.updateStatus(id, MeetingStatusEnum.CONCLUDED.getCode());
        JSONObject view = apiView(id);
        assertEquals(3, view.getJSONArray("answers").size());
        assertEquals(old.getJSONObject("result"), view.getJSONObject("result"));
        for (String section : List.of("peerReviews", "peerResponses", "peerReestimates", "critiqueLedger", "targetClasses")) {
            assertTrue(view.getJSONArray(section) == null || view.getJSONArray(section).isEmpty(), section);
        }
        assertFalse(view.getJSONObject("result").containsKey("blindOutcome"));
        assertFalse(view.getJSONObject("result").containsKey("finalOutcome"));
        assertTrue(calls.isEmpty());
    }

    @ParameterizedTest(name = "CARD compatibility with reviewer field: {0}")
    @NullSource
    @ValueSource(strings = "CARD")
    void cardMeetingsIgnoreExternalReviewerOptionsAndRetainTheirExactPrompts(String mode) throws Exception {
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
        assertTrue(calls.stream().noneMatch(c -> c.stage.startsWith("crux-peer-") || EXTERNAL.equals(c.model)));
        assertNull(records.selectOne(id, MODE, 0L));
        assertConcluded(id);
    }

    @ParameterizedTest(name = "cold resume at {0}, provider failure={1}")
    @CsvSource({"crux-peer-review,false", "crux-peer-response,false", "crux-peer-reestimate,false",
            "crux-peer-review,true", "crux-peer-response,true", "crux-peer-reestimate,true"})
    void coldResumeNeverRepeatsSuccessfulCallsAndMatchesUninterruptedShuffleAndLedger(String stage, boolean outage) throws Exception {
        long id = meeting(3);
        mixedIssues();
        List<AiMeetingV2Record> initial = new ArrayList<>(records.selectByMeetingId(id));
        startAndRun(id);
        List<JSONObject> expectedLedger = ledgerValues(section(id, "critiqueLedger"));
        List<String> expectedCalls = successfulSignatures(v2.modelCalls(id, null, null));
        JSONObject expectedResult = apiView(id).getJSONObject("result");
        Map<Long, String> expectedPrompts = captured(id, RESPONSE).stream().collect(Collectors.toMap(c -> c.memberId, c -> c.prompt));

        // Restore only this H2 meeting's initial checkpoints, preserving its ID and member IDs for the seed.
        records.deleteByMeetingId(id);
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        for (AiMeetingV2Record row : initial) store(id, row.getKind(), row.getMemberId(), JSON.parse(row.getPayload()));
        rooms.updateStatus(id, MeetingStatusEnum.CREATED.getCode());
        calls.clear();
        deliveries.clear();
        AtomicBoolean interrupted = new AtomicBoolean();
        onCall = call -> {
            if (call.stage.equals(stage) && captured(id, stage).size() == (outage ? 2 : 1) && interrupted.compareAndSet(false, true)) {
                if (outage) throw new ModelCallFailed("http_401", "member provider fixture unavailable");
                rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
            }
        };
        startAndRun(id);
        assertTrue(interrupted.get());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        assertNull(records.selectOne(id, "RESULT", 0L));
        List<AiMeetingV2ModelCall> before = v2.modelCalls(id, null, null);
        assertEquals(1, before.stream().filter(c -> stage.equals(c.getStage()) && "ok".equals(c.getStatus())).count());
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
        assertEquals(expectedCalls, successfulSignatures(after), "no successful call is lost, repeated, or given a different input");
        for (Call call : captured(id, RESPONSE)) assertEquals(expectedPrompts.get(call.memberId), call.prompt, "shuffle survives a cold restart");
        assertEquals(expectedLedger, ledgerValues(section(id, "critiqueLedger")));
        assertEquals(expectedResult, apiView(id).getJSONObject("result"));
        assertConcluded(id);
        fresh.run(id, rooms.selectById(id).getRunEpoch());
        assertEquals(after, fresh.modelCalls(id, null, null), "re-running a finished checkpoint is idempotent");
    }

    private static void assertPool(JSONObject pool, int members, double... expected) {
        assertNotNull(pool, "both pooled distributions must be stored");
        assertEquals(members, pool.getIntValue("total"));
        JSONArray options = requiredArray(pool, "options");
        assertEquals(5, options.size());
        for (int b = 0; b < 5; b++) {
            assertEquals(BINS.get(b), options.getJSONObject(b).getString("id"));
            assertEquals(expected[b], options.getJSONObject(b).getDoubleValue("mean"), .000051, BINS.get(b));
        }
    }

    private static List<String> successfulSignatures(List<AiMeetingV2ModelCall> calls) {
        return calls.stream().filter(c -> "ok".equals(c.getStatus())).map(c -> c.getStage() + "\n" + c.getMemberId() + "\n"
                + c.getModel() + "\n" + c.getSystemText() + "\n" + c.getPromptText() + "\n" + c.getRawReply()).collect(Collectors.toList());
    }

    private static List<JSONObject> ledgerValues(JSONArray ledger) {
        return ledger.stream().map(x -> {
            JSONObject row = (JSONObject) x, value = new JSONObject(true);
            for (String field : List.of("reviewerMemberId", "reviewerModel", "authorId", "targetId", "problemType", "explanation",
                    "response", "kept", "responseReason", "changes", "influenceText")) value.put(field, row.get(field));
            return value;
        }).sorted(Comparator.comparing((JSONObject value) -> value.toJSONString())).collect(Collectors.toList());
    }
}
