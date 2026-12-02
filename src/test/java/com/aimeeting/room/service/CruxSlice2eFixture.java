package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingTrackingItem;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** Keeps the experimental blind answers and scripts only the changed probabilities and accepted critiques. */
abstract class CruxSlice2eFixture extends CruxSlice2bFixture {
    static final Set<String> LEGACY_VERDICT_KEYS = Set.of("status", "baseDate", "baseClose", "endDate", "endClose",
            "horizonTradingDays", "returnPct", "observedOptionId", "observedLabel", "source", "priceCaliber",
            "pooled", "uniform", "randomWalk", "members", "judgedAt");

    void historyQuestion() {
        outcome.put("historyBins", JSON.parseObject("{\"E\":0.1,\"C\":0.4,\"A\":0.1,\"D\":0.2,\"B\":0.2}"));
        outcome.put("historySampleCount", 10);
        outcome.put("historyStartDate", "2026-05-20");
        outcome.put("historyEndDate", "2026-12-01");
    }

    void critique(int author, double... delta) {
        String stance = author == 2 ? "部分承认" : "承认";
        String response = "【回应 1】" + stance + "\n理由：F-2只是历史参照，不能代替未来概率。"
                + (author == 2 ? "\n保留：F-1所确定的预测起点仍有效。" : "");
        issues.add(new Issue(author % 3 + 1, author, "O", "事实撑不住结论",
                "F-2的历史分位没有给作者" + author + "的尾部概率提供充分依据。", response, delta));
    }

    long twoAcceptedAndOneFallback() throws Exception {
        long id = meeting(3);
        critique(1, 0, -3, -6, 0, 9);
        critique(2, 0, -3, -2, 0, 5);
        critique(3, 0, 0, 0, 0, 0);
        reply = call -> List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)
                && number(call.meetingId, call.memberId) == 3 ? "结果题缺少五档概率" : peerReply(call);
        startAndRun(id);
        assertConcluded(id);
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 1)), 4, 20, 34, 28, 14);
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 2)), 4, 20, 38, 27, 11);
        assertTrue(authorRecord(id, "peerReestimates", 3).getBooleanValue("fallback"));
        assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
        return id;
    }

    RoundtableV2OutcomeJudge judgeAt(String returnPct) {
        BigDecimal base = outcome.getBigDecimal("baseClose");
        BigDecimal end = base.multiply(BigDecimal.ONE.add(new BigDecimal(returnPct).movePointLeft(2)));
        when(domain.observeOutcome(any(), any())).thenReturn(MeetingDomain.OutcomeObservation.due(
                outcome.getIntValue("horizonTradingDays"), outcome.getString("baseDate"), base,
                "2027-06-10", end, "本地价格夹具", "现货黄金美元/盎司"));
        return new RoundtableV2OutcomeJudge(records, List.of(domain));
    }

    static AiMeetingTrackingItem trackingItem(long id) {
        AiMeetingTrackingItem item = new AiMeetingTrackingItem();
        item.setMeetingId(id);
        item.setItemType(RoundtableV2OutcomeJudge.OUTCOME_EXPIRY);
        return item;
    }

    JSONObject scoreFor(JSONObject verdict, long id, int author) {
        return requiredArray(verdict, "members").stream().map(x -> (JSONObject) x)
                .filter(x -> x.getLongValue("memberId") == member(id, author)).findFirst().orElseThrow();
    }

    static void assertScore(JSONObject score, double rps, double brier) {
        assertNotNull(score);
        assertEquals(rps, score.getDoubleValue("rps"), .0000001, "rps");
        assertEquals(brier, score.getDoubleValue("brier"), .0000001, "brier");
    }

    void assertMember(JSONObject verdict, long id, int author, String source,
                      double rps, double brier, double blindRps, double blindBrier) {
        JSONObject score = scoreFor(verdict, id, author);
        assertEquals(seats(id).get(author - 1).getMemberName(), score.getString("memberName"));
        assertScore(score, rps, brier);
        assertEquals(source, score.getString("finalSource"));
        assertNotNull(score.get("blindRps"));
        assertNotNull(score.get("blindBrier"));
        assertEquals(blindRps, score.getDoubleValue("blindRps"), .0000001);
        assertEquals(blindBrier, score.getDoubleValue("blindBrier"), .0000001);
    }

    static void assertUnchangedBaselines(JSONObject verdict) {
        assertScore(verdict.getJSONObject("uniform"), .3, .8);
        assertScore(verdict.getJSONObject("randomWalk"), .3611, 1.1357);
        JSONArray probabilities = verdict.getJSONObject("randomWalk").getJSONArray("probabilities");
        assertEquals(5, probabilities.size());
        double[] expected = {.0668, .2474, .3715, .2474, .0668};
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], probabilities.getDoubleValue(i), .0000001);
    }
}
