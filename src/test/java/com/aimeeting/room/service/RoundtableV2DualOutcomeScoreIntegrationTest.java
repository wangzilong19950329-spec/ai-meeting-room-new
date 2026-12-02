package com.aimeeting.room.service;

import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class RoundtableV2DualOutcomeScoreIntegrationTest extends CruxSlice2eFixture {
    @Test
    void scoresBothPoolsAndEachFinalMemberAnswerAgainstTheTailObservation() throws Exception {
        historyQuestion();
        long id = twoAcceptedAndOneFallback();
        JSONObject result = record(id, "RESULT", 0);
        assertEquals(result.getJSONObject("finalOutcome"), result.getJSONObject("outcome"));
        RoundtableV2OutcomeJudge judge = judgeAt("50");
        clearInvocations(domain);
        JSONObject verdict = judge.judge(id);
        verify(domain, never()).evidence(any());

        assertEquals("JUDGED", verdict.getString("status"));
        assertEquals("E", verdict.getString("observedOptionId"));
        assertEquals(50, verdict.getDoubleValue("returnPct"), .0000001);
        assertAll(
                () -> assertScore(verdict.getJSONObject("pooled"), .3161, 1.0706),
                () -> assertScore(verdict.getJSONObject("blindPooled"), .3554, 1.1862),
                () -> assertScore(verdict.getJSONObject("history"), .35, 1.06),
                () -> assertEquals(-.0393, verdict.getDoubleValue("deliberationEffect"), .0000001),
                () -> assertMember(verdict, id, 1, "再估", .2838, .9752, .3565, 1.1954),
                () -> assertMember(verdict, id, 2, "再估", .3089, 1.051, .3518, 1.171),
                () -> assertMember(verdict, id, 3, "盲答", .3579, 1.1922, .3579, 1.1922));
        assertEquals(3, verdict.getJSONArray("members").size());
        assertFalse(verdict.containsKey("historyUnavailable"));
        assertUnchangedBaselines(verdict);
        assertEquals(verdict, record(id, "OUTCOME_JUDGEMENT", 0));
        assertEquals(verdict, apiView(id).getJSONObject("outcomeJudgement"));
        clearInvocations(domain);
        assertEquals(verdict, new RoundtableV2OutcomeJudge(records, List.of(domain)).judge(id));
        verify(domain, never()).observeOutcome(any(), any());
    }

    @Test
    void expiryNoteNamesBlindFinalDifferenceAndHistoryWithLowerIsBetter() throws Exception {
        historyQuestion();
        long id = twoAcceptedAndOneFallback();
        ProgramTrackingHandler.Check check = judgeAt("50").refresh(trackingItem(id));

        assertEquals("success", check.status);
        for (String fragment : List.of("盲答", "最终", "差", "历史", "RPS", "越低越好",
                "0.3554", "0.3161", "-0.0393", "0.35", "均匀猜测基准")) {
            assertTrue(check.note.contains(fragment), fragment + ": " + check.note);
        }
    }

    @Test
    void aWorseFinalForecastHasAPositiveDeliberationEffect() throws Exception {
        historyQuestion();
        long id = twoAcceptedAndOneFallback();
        JSONObject verdict = judgeAt("-50").judge(id);

        assertEquals("A", verdict.getString("observedOptionId"));
        assertScore(verdict.getJSONObject("pooled"), .4078, 1.1906);
        assertScore(verdict.getJSONObject("blindPooled"), .3904, 1.2128);
        assertEquals(.0174, verdict.getDoubleValue("deliberationEffect"), .0000001);
        assertMember(verdict, id, 1, "再估", .4238, 1.1752, .3915, 1.2154);
    }

    @Test
    void effectRoundsTheScoreDifferenceOnceInsteadOfSubtractingRoundedScores() throws Exception {
        long id = meeting(3);
        critique(1, 0, -1, 0, 0, 1);
        startAndRun(id);
        JSONObject verdict = judgeAt("50").judge(id);

        assertEquals(.3522, verdict.getJSONObject("pooled").getDoubleValue("rps"), .0000001);
        assertNotNull(verdict.getJSONObject("blindPooled"));
        assertEquals(.3554, verdict.getJSONObject("blindPooled").getDoubleValue("rps"), .0000001);
        // Unrounded scores on the stored pooled vectors: .3522481125 - .355358445 = -.0031103325.
        assertEquals(-.0031, verdict.getDoubleValue("deliberationEffect"), .0000001);
    }

    @Test
    void noCritiquesMeansEqualBlindAndFinalScoresWithBlindSource() throws Exception {
        historyQuestion();
        long id = meeting(3);
        startAndRun(id);
        assertTrue(captured(id, ESTIMATE).isEmpty());
        for (int author = 1; author <= 3; author++) {
            assertEquals("无意见，沿用盲答", authorRecord(id, "peerReestimates", author).getString("reason"));
        }
        JSONObject verdict = judgeAt("50").judge(id);

        assertEquals(verdict.getJSONObject("pooled"), verdict.getJSONObject("blindPooled"));
        assertTrue(verdict.containsKey("deliberationEffect"));
        assertEquals(0, verdict.getDoubleValue("deliberationEffect"), .0000001);
        assertMember(verdict, id, 1, "盲答", .3565, 1.1954, .3565, 1.1954);
        assertMember(verdict, id, 2, "盲答", .3518, 1.171, .3518, 1.171);
        assertMember(verdict, id, 3, "盲答", .3579, 1.1922, .3579, 1.1922);
    }

    @Test
    void anAcceptedButUnexplainedReestimateIsStillTheFinalForecast() throws Exception {
        long id = meeting(3);
        critique(1, 0, -3, -6, 0, 9);
        reply = call -> {
            String raw = peerReply(call);
            return List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)
                    ? raw.replace(outcomeLine(4, 20, 34, 28, 14), outcomeLine(10, 20, 28, 28, 14)) : raw;
        };
        startAndRun(id);
        JSONObject estimate = authorRecord(id, "peerReestimates", 1);
        assertFalse(estimate.getBooleanValue("fallback"));
        assertTrue(estimate.getJSONArray("unexplainedOutcome").contains("OUTCOME"));
        assertTrue(estimate.toJSONString().contains("未说明理由"));

        JSONObject verdict = judgeAt("50").judge(id);
        assertMember(verdict, id, 1, "再估", .294, .9464, .3565, 1.1954);
    }

    @Test
    void missingHistoricalFrequenciesDoNotInventABaselineOrSuppressDualScores() throws Exception {
        long id = meeting(3);
        startAndRun(id);
        JSONObject verdict = judgeAt("50").judge(id);

        assertFalse(verdict.containsKey("history"));
        assertHistoryUnavailable(verdict);
        assertScore(verdict.getJSONObject("blindPooled"), .3554, 1.1862);
        assertUnchangedBaselines(verdict);
        assertEquals(0, verdict.getDoubleValue("deliberationEffect"), .0000001);
    }

    @ParameterizedTest(name = "legacy verdict {0}, history {1}")
    @CsvSource({"CARD,true", "CARD,false", "CRUX,true", "CRUX,false"})
    void cardAndOldCruxKeepTheirExactVerdictShapeApartFromHistory(String mode, boolean history) throws Exception {
        if (history) historyQuestion();
        long id = legacyMeeting(mode);
        JSONObject verdict = judgeAt("50").judge(id);

        Set<String> expectedKeys = new HashSet<>(LEGACY_VERDICT_KEYS);
        expectedKeys.add(history ? "history" : "historyUnavailable");
        assertEquals(expectedKeys, verdict.keySet());
        assertScore(verdict.getJSONObject("pooled"), .3500, 1.1618);
        assertUnchangedBaselines(verdict);
        assertEquals(3, verdict.getJSONArray("members").size());
        for (int author = 1; author <= 3; author++) {
            JSONObject member = scoreFor(verdict, id, author);
            assertEquals(seats(id).get(author - 1).getMemberName(), member.getString("memberName"));
            assertEquals(Set.of("memberId", "memberName", "rps", "brier"), member.keySet());
            assertScore(member, .3500, 1.1618);
        }
        if (history) assertScore(verdict.getJSONObject("history"), .35, 1.06);
        else assertHistoryUnavailable(verdict);
        String note = new RoundtableV2OutcomeJudge(records, List.of(domain)).refresh(trackingItem(id)).note;
        assertFalse(note.contains("盲答"), note);
        assertFalse(note.contains("最终"), note);
        assertTrue(note.contains("合议 RPS") && note.contains("越低越好"), note);
    }

    @Test
    void anAlreadyStoredLegacyVerdictIsReadWithoutBackfillingOrReobserving() throws Exception {
        long id = legacyMeeting("CRUX");
        JSONObject old = JSON.parseObject("{\"status\":\"JUDGED\",\"returnPct\":50,\"baseDate\":\"2026-12-01\","
                + "\"baseClose\":3606.57,\"endDate\":\"2027-06-10\",\"endClose\":5409.855,\"source\":\"本地价格夹具\","
                + "\"priceCaliber\":\"现货黄金美元/盎司\",\"observedLabel\":\"涨超31%\","
                + "\"pooled\":{\"rps\":0.35},\"uniform\":{\"rps\":0.3},\"members\":[]}");
        store(id, "OUTCOME_JUDGEMENT", 0, old);
        clearInvocations(domain);
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(domain));

        assertEquals(old, judge.judge(id));
        assertEquals(old, apiView(id).getJSONObject("outcomeJudgement"));
        assertEquals("success", judge.refresh(trackingItem(id)).status);
        verify(domain, never()).observeOutcome(any(), any());
    }

    private long legacyMeeting(String mode) throws Exception {
        long id = create(mode);
        seedInputs(id, visibleFacts());
        JSONObject pooled = JSON.parseObject("{\"options\":[{\"id\":\"E\",\"mean\":0.06},{\"id\":\"C\",\"mean\":0.38},"
                + "{\"id\":\"A\",\"mean\":0.05},{\"id\":\"D\",\"mean\":0.28},{\"id\":\"B\",\"mean\":0.23}]}");
        JSONObject result = new JSONObject(true);
        result.put("outcome", pooled);
        store(id, "RESULT", 0, result);
        for (int author = 1; author <= 3; author++) {
            JSONObject answer = JSON.parseObject(legacyAnswer());
            answer.put("memberId", member(id, author));
            answer.put("memberName", seats(id).get(author - 1).getMemberName());
            if ("CRUX".equals(mode)) {
                store(id, "ANSWER", member(id, author), answer);
                continue;
            }
            store(id, "FINAL_ANSWER_2", member(id, author), answer);
            JSONObject blind = JSON.parseObject(answer.toJSONString());
            JSONArray answers = blind.getJSONArray("answers");
            answers.getJSONObject(answers.size() - 1).put("probabilities",
                    JSON.parseObject("{\"A\":0.2,\"B\":0.2,\"C\":0.2,\"D\":0.2,\"E\":0.2}"));
            store(id, "ANSWER", member(id, author), blind);
            store(id, "FINAL_ANSWER", member(id, author), blind);
        }
        rooms.updateStatus(id, MeetingStatusEnum.CONCLUDED.getCode());
        return id;
    }

    private static void assertHistoryUnavailable(JSONObject verdict) {
        String reason = verdict.getString("historyUnavailable");
        assertNotNull(reason, "legacy question must explain why its historical baseline is unavailable");
        assertTrue(verdict.get("historyUnavailable") instanceof String);
        assertTrue(reason.contains("历史") && !reason.isBlank(), reason);
    }
}
