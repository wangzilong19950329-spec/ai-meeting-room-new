package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2PeerReestimateIntegrationTest extends CruxSlice2bFixture {
    @Test
    void malformedFirstEstimateCanBeRewrittenToAValidDistributionAndImpact() throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            return ESTIMATE.equals(call.stage) ? raw.replace("跌超31%：4%", "") : raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE_REWRITE).size());
        JSONObject estimate = authorRecord(id, "peerReestimates", 2);
        assertFalse(estimate.getBooleanValue("failed"));
        assertFalse(estimate.getBooleanValue("fallback"));
        assertEquals(captured(id, ESTIMATE_REWRITE).get(0).raw, estimate.getString("rawText"));
        assertPoints(probabilities(estimate), 4, 25, 42, 24, 5);
        assertEquals(1, requiredArray(estimate, "influences").size());
        assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
    }

    @Test
    void malformedResidualRewriteKeepsFirstValidEstimateAndMarksItsUnexplainedOutcome() throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            if (ESTIMATE.equals(call.stage)) return raw.replace(outcomeLine(4, 25, 42, 24, 5), outcomeLine(10, 25, 36, 24, 5));
            if (ESTIMATE_REWRITE.equals(call.stage)) return raw.replace("跌超31%：4%", "");
            return raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE_REWRITE).size());
        JSONObject estimate = authorRecord(id, "peerReestimates", 2);
        assertFalse(estimate.getBooleanValue("fallback"));
        assertEquals(captured(id, ESTIMATE).get(0).raw, estimate.getString("rawText"));
        assertPoints(probabilities(estimate), 10, 25, 36, 24, 5);
        assertEquals(List.of("OUTCOME"), requiredArray(estimate, "unexplainedOutcome").toJavaList(String.class));
        assertTrue(estimate.toJSONString().contains("未说明理由"));
        JSONArray influences = requiredArray(estimate, "influences");
        assertEquals(1, influences.size());
        JSONObject influence = influences.getJSONObject(0);
        assertTrue(influence.getString("text").contains(changesLine(0, 2, 2, -3, -1)));
        JSONObject changes = influence.getJSONObject("changes");
        double[] expected = {0, 2, 2, -3, -1};
        for (int b = 0; b < BINS.size(); b++) assertEquals(expected[b], changes.getDoubleValue(BINS.get(b)), .000001);
        assertEquals(changes, section(id, "critiqueLedger").getJSONObject(0).getJSONObject("changes"));
        JSONObject result = apiView(id).getJSONObject("result");
        assertEquals(.06, result.getJSONObject("finalOutcome").getJSONArray("options").getJSONObject(0).getDoubleValue("mean"), .000001);
        assertEquals(result.getJSONObject("finalOutcome"), result.getJSONObject("outcome"));
        assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
        assertConcluded(id);
    }

    @Test
    void reestimateIncludesOwnAnswerAllOpinionsResponsesAndExactlyAcceptedImpactBlocks() throws Exception {
        long id = meeting(3);
        mixedIssues();
        startAndRun(id);
        assertEquals(2, captured(id, ESTIMATE).size());
        for (Call call : captured(id, ESTIMATE)) {
            assertTrue(call.prompt.contains(blind(number(id, call.memberId))));
            Call response = captured(id, RESPONSE).stream().filter(c -> c.memberId.equals(call.memberId)).findFirst().orElseThrow();
            assertTrue(call.prompt.contains(response.raw), "the author sees its accepted response text");
            for (Delivery delivery : deliveries.get(call.memberId)) assertTrue(call.prompt.contains(delivery.issue.explanation));
            for (String instruction : List.of("不强制改变概率", "100±1", "完整事实编号", "不要给坚持的意见增加影响块", "变化：",
                    "跌超31%", "跌10–31%", "±10%以内", "涨10–31%", "涨超31%")) assertTrue(call.prompt.contains(instruction), instruction);
            JSONObject estimate = authorRecord(id, "peerReestimates", number(id, call.memberId));
            assertEquals(call.raw, estimate.getString("rawText"));
            assertFalse(estimate.getBooleanValue("fallback"));
            Set<Integer> required = deliveries.get(call.memberId).stream().filter(d -> !"坚持".equals(d.issue.response))
                    .map(d -> d.number).collect(Collectors.toSet());
            JSONArray impacts = requiredArray(estimate, "influences");
            assertEquals(required, impacts.stream().map(x -> ((JSONObject) x).getInteger("number")).collect(Collectors.toSet()));
            assertEquals(required.size(), impacts.size());
            for (Object raw : impacts) {
                JSONObject impact = (JSONObject) raw;
                assertEquals(Set.copyOf(BINS), impact.getJSONObject("changes").keySet());
                assertFalse(impact.getString("text").isBlank());
            }
        }
        assertTrue(captured(id, ESTIMATE_REWRITE).isEmpty());
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 2)), 4, 25, 42, 24, 5);
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 3)), 4, 25, 42, 24, 5);
        JSONObject noItems = authorRecord(id, "peerReestimates", 1);
        assertEquals("无意见，沿用盲答", noItems.getString("reason"));
        assertPoints(probabilities(noItems), 4, 23, 40, 28, 5);
        assertStoredCalls(id);
    }

    @ParameterizedTest(name = "residual rewrite repaired: {0}")
    @ValueSource(booleans = {true, false})
    void residualAtLeastFiveNamesTheBinsOnceAndEitherClearsOrKeepsTheUnexplainedForecast(boolean repaired) throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            if (!List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)) return raw;
            raw = raw.replace(outcomeLine(4, 25, 42, 24, 5), outcomeLine(10, 25, 36, 24, 5));
            if (repaired && ESTIMATE_REWRITE.equals(call.stage)) {
                raw = raw.replace(changesLine(0, 2, 2, -3, -1), changesLine(6, 2, -4, -3, -1));
            }
            return raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE_REWRITE).size());
        String correction = captured(id, ESTIMATE_REWRITE).get(0).prompt.substring(captured(id, ESTIMATE).get(0).prompt.length());
        assertTrue(correction.contains("跌超31%") && correction.contains("±10%以内"), correction);
        assertTrue(correction.contains("6"), "report point residuals rather than a generic format error");
        JSONObject estimate = authorRecord(id, "peerReestimates", 2);
        assertFalse(estimate.getBooleanValue("fallback"));
        assertPoints(probabilities(estimate), 10, 25, 36, 24, 5);
        if (repaired) {
            assertTrue(estimate.getJSONArray("unexplainedOutcome") == null || estimate.getJSONArray("unexplainedOutcome").isEmpty());
            assertEquals(6, requiredArray(estimate, "influences").getJSONObject(0).getJSONObject("changes").getDoubleValue("A"), .000001);
        } else {
            assertEquals(List.of("OUTCOME"), requiredArray(estimate, "unexplainedOutcome").toJavaList(String.class));
            assertTrue(estimate.toJSONString().contains("未说明理由"));
            assertEquals(0, requiredArray(estimate, "influences").getJSONObject(0).getJSONObject("changes").getDoubleValue("A"), .000001);
        }
        assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "per-bin residual {0}")
    @ValueSource(doubles = {4.999, 5.0})
    void residualThresholdIsInclusiveAndMeasuredInPoints(double residual) throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            return List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)
                    ? raw.replace(outcomeLine(4, 25, 42, 24, 5), outcomeLine(4 + residual, 25, 42 - residual, 24, 5)) : raw;
        };
        startAndRun(id);
        assertEquals(residual >= 5 ? 1 : 0, captured(id, ESTIMATE_REWRITE).size());
        JSONObject estimate = authorRecord(id, "peerReestimates", 2);
        assertPoints(probabilities(estimate), 4 + residual, 25, 42 - residual, 24, 5);
        assertEquals(residual >= 5, estimate.getJSONArray("unexplainedOutcome") != null && !estimate.getJSONArray("unexplainedOutcome").isEmpty());
    }

    @Test
    void residualUsesEachBinRatherThanTheOldCumulativeShiftRule() throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            if (!List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)) return raw;
            return raw.replace(outcomeLine(4, 25, 42, 24, 5), outcomeLine(7, 26, 37, 24, 6))
                    .replace(changesLine(0, 2, 2, -3, -1), changesLine(0, 0, 0, 0, 0));
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE).size());
        assertTrue(captured(id, ESTIMATE_REWRITE).isEmpty(), "3+3 cumulative points must not trip the per-bin residual gate");
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 2)), 7, 26, 37, 24, 6);
    }

    @ParameterizedTest(name = "invalid re-estimate: {0}")
    @ValueSource(strings = {"missing-bin", "duplicate-bin", "unknown-bin", "sum-98", "sum-102", "negative", "missing-reason",
            "duplicate-outcome", "missing-impact", "duplicate-impact", "unknown-impact", "missing-changes", "missing-change-bin", "bad-change", "wrong-order"})
    void parseFailureAfterOneRewriteKeepsBlindOutcomeAndPublishesFailure(String defect) throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            if (!List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)) return raw;
            switch (defect) {
                case "missing-bin": return raw.replace("跌超31%：4%", "");
                case "duplicate-bin": return raw.replace("跌超31%：4%", "跌超31%：4% 跌超31%：4%");
                case "unknown-bin": return raw.replace("跌超31%：4%", "未知区间：4%");
                case "sum-98": return raw.replace("跌超31%：4%", "跌超31%：2%");
                case "sum-102": return raw.replace("跌超31%：4%", "跌超31%：6%");
                case "negative": return raw.replace("跌超31%：4%", "跌超31%：-1%").replace("涨超31%：5%", "涨超31%：10%");
                case "missing-reason": return raw.replaceAll("(?m)^理由：[^\\n]*", "");
                case "duplicate-outcome": return raw + block(raw, "结果题");
                case "missing-impact": return raw.substring(0, raw.indexOf("【影响"));
                case "duplicate-impact": return raw + block(raw, "影响 1");
                case "unknown-impact": return raw.replace("【影响 1】", "【影响 99】");
                case "missing-changes": return raw.replaceAll("(?m)^变化：[^\\n]*", "");
                case "missing-change-bin": return raw.replace("涨超31% -1", "");
                case "bad-change": return raw.replace("涨超31% -1", "涨超31% 减少一点");
                case "wrong-order": return raw.replace("跌超31% 0　跌10–31% +2", "跌10–31% +2　跌超31% 0");
                default: throw new AssertionError(defect);
            }
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE_REWRITE).size());
        JSONObject estimate = authorRecord(id, "peerReestimates", 2);
        assertTrue(estimate.getBooleanValue("failed"));
        assertTrue(estimate.getBooleanValue("fallback"));
        assertFalse(estimate.getString("reason").isBlank());
        assertTrue(estimate.toJSONString().contains("【结果题】"));
        assertPoints(probabilities(estimate), 4, 23, 40, 27, 6);
        assertNull(section(id, "critiqueLedger").getJSONObject(0).get("changes"), "discarded impacts cannot reach the ledger");
        assertRewrite(id, ESTIMATE, ESTIMATE_REWRITE, 1);
        assertConcluded(id);
    }

    @Test
    void impactForAnInsistedItemIsRejectedEvenIfItsDeclaredChangesAreZero() throws Exception {
        long id = meeting(3);
        addSyntheticIssue(1, 3, "D3", "有别的解释", 9, 7);
        reply = call -> {
            String raw = peerReply(call);
            return List.of(ESTIMATE, ESTIMATE_REWRITE).contains(call.stage)
                    ? raw + "\n【影响 1】\n" + changesLine(0, 0, 0, 0, 0) + "\nF-11原文未被推翻。\n" : raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE_REWRITE).size());
        assertTrue(authorRecord(id, "peerReestimates", 3).getBooleanValue("fallback"));
        assertNull(section(id, "critiqueLedger").getJSONObject(0).get("changes"));
    }

    @ParameterizedTest(name = "re-estimate sum {0}")
    @ValueSource(ints = {99, 101})
    void reusesBlindProbabilityToleranceAndNormalization(int sum) throws Exception {
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            return ESTIMATE.equals(call.stage) ? raw.replace("跌超31%：4%", "跌超31%：" + (sum - 96) + "%") : raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE).size());
        assertTrue(captured(id, ESTIMATE_REWRITE).isEmpty());
        JSONObject estimate = authorRecord(id, "peerReestimates", 2);
        assertFalse(estimate.getBooleanValue("fallback"));
        JSONObject values = probabilities(estimate);
        assertEquals((sum - 96.0) / sum, values.getDoubleValue("A"), .000001);
        assertEquals(42.0 / sum, values.getDoubleValue("C"), .000001);
        assertEquals(1.0, values.values().stream().mapToDouble(v -> ((Number) v).doubleValue()).sum(), .000001);
    }

    @Test
    void changedOutcomeLabelsAreUsedForBothProbabilitiesAndDeclaredChanges() throws Exception {
        for (Object raw : outcome.getJSONArray("options")) {
            JSONObject bin = (JSONObject) raw;
            bin.put("label", bin.getString("label").replace("31", "22").replace("10", "7"));
        }
        long id = oneIssue();
        reply = call -> {
            String raw = peerReply(call);
            if (BLIND.equals(call.stage)) {
                int line = raw.indexOf('\n');
                return raw.substring(0, line).replace("31", "22").replace("10", "7") + raw.substring(line);
            }
            return raw;
        };
        startAndRun(id);
        assertEquals(1, captured(id, ESTIMATE).size());
        assertTrue(captured(id, ESTIMATE_REWRITE).isEmpty());
        assertTrue(captured(id, ESTIMATE).get(0).prompt.contains("跌超22%"));
        assertTrue(captured(id, ESTIMATE).get(0).raw.contains("变化：跌超22% 0　跌7–22% +2　±7%以内 +2　涨7–22% -3　涨超22% -1"));
        assertPoints(probabilities(authorRecord(id, "peerReestimates", 2)), 4, 25, 42, 24, 5);
    }

    private long oneIssue() throws Exception {
        long id = meeting(3);
        addReplayIssue(1, 2, "D3", 1, 8, 3, new double[]{0, 2, 2, -3, -1});
        return id;
    }
}
