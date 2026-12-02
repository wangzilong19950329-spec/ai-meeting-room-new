package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class RoundtableV2HistoryQuestionIntegrationTest extends CruxSlice2eFixture {
    @ParameterizedTest(name = "question-time history persisted in {0}")
    @ValueSource(strings = {"CARD", "CRUX"})
    void domainHistorySurvivesQuestionStorageAndAColdView(String mode) throws Exception {
        List<Map<String, Object>> bars = PriceHistorySlice2eFixture.longHorizonSample();
        MeetingDomain.DomainEvidence generated = PriceHistorySlice2eFixture.domain("gold", bars)
                .evidence(PriceHistorySlice2eFixture.card("gold", 130));
        outcome = generated.outcomeQuestion;
        JSONArray facts = visibleFacts();
        for (int i = 0; i < generated.facts.size(); i++) {
            JSONObject fact = JSON.parseObject(generated.facts.get(i).toJSONString());
            fact.put("id", "F-" + (i + 1));
            facts.set(i, fact);
        }
        when(domain.evidence(any())).thenReturn(new MeetingDomain.DomainEvidence(facts.toJavaList(JSONObject.class), outcome));
        reply = call -> {
            if (List.of(BLIND, REWRITE).contains(call.stage)) {
                int author = number(call.meetingId, call.memberId);
                String original = blind(author);
                return outcomeLine(blindPoints(author)) + original.substring(original.indexOf('\n'));
            }
            return peerReply(call);
        };
        long id = create(mode);
        store(id, "ISSUE_CARD", 0, card);
        startAndRun(id);
        assertConcluded(id);

        JSONObject saved = record(id, "OUTCOME_Q", 0);
        PriceSeriesHistoryBinsTest.assertHistory(saved, bars, 271, 0, 0, 270, 0, 1);
        assertEquals(saved, JSON.parseObject(JSON.toJSONString(freshService().view(id))).getJSONObject("outcomeQuestion"));
        assertStoredCalls(id);
    }

    @ParameterizedTest(name = "history metadata leaves {0} prompts unchanged")
    @ValueSource(strings = {"CARD", "CRUX"})
    void addingHistoryDataDoesNotChangeAnyModelPrompt(String mode) throws Exception {
        long id = create(mode);
        seedInputs(id, visibleFacts());
        startAndRun(id);
        assertConcluded(id);
        List<String> before = promptSnapshots(id);
        assertFalse(before.isEmpty());

        historyQuestion();
        long withHistory = create(mode);
        seedInputs(withHistory, visibleFacts());
        startAndRun(withHistory);
        assertConcluded(withHistory);

        assertEquals(before, promptSnapshots(withHistory), "question metadata is scoring data; only generated target IDs may differ");
        assertEquals(outcome.getJSONObject("historyBins"), record(withHistory, "OUTCOME_Q", 0).getJSONObject("historyBins"));
        if ("CARD".equals(mode)) assertTrue(captured(withHistory, REVIEW).isEmpty());
        assertStoredCalls(id);
        assertStoredCalls(withHistory);
    }

    private List<String> promptSnapshots(long id) {
        return calls.stream().filter(c -> c.meetingId == id).map(c -> {
            String text = c.stage + "\n" + c.model + "\n" + c.system + "\n" + c.prompt;
            for (int author = 1; author <= 3; author++) text = text.replace("M" + member(id, author) + "-", "Mseat" + author + "-");
            return text;
        }).collect(Collectors.toList());
    }
}
