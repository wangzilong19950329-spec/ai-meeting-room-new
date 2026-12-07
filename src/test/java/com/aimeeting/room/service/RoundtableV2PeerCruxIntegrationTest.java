package com.aimeeting.room.service;

import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2PeerCruxIntegrationTest extends CruxSlice2cFixture {
    @Test
    void withdrawalsPredictionsFactsAndReasoningHaveDistinctDurableLedgerAndViewConsequences() throws Exception {
        long id = meeting(3, EXTERNAL);
        Issue withdrawn = insist(1, 3, "D3", WITHDRAW);
        Issue forecast = insist(2, 3, "D1", FORECAST);
        Issue factual = insist(1, 2, "D3", FACTUAL);
        Issue reasoning = insist(2, 1, "D1", REASONING);
        String observable = "未来130个交易日现货黄金美元/盎司收益率（F-1同一序列）";
        String prediction = "同一结果题五档概率：跌超31% 0%；跌10–31% 0%；±10%以内 0%；涨10–31% 0%；涨超31% 100%。";
        String data = "现货黄金每日收盘价；发布方：本地价格夹具；可判定日期：2027-07-01。";
        Issue outcomeIssue = insist(0, 3, "O", "仍坚持\n理由：F-1确定同一价格起点；我预测的收益区间与作者互斥。\n分歧类型：预测\n可观察量："
                + observable + "\n我的预测：" + prediction + "\n判定数据：" + data);
        reply = call -> {
            String raw = replyStage(call);
            return BLIND.equals(call.stage) && call.memberId == member(id, 3)
                    ? outcomeLine(0, 0, 100, 0, 0) + raw.substring(raw.indexOf('\n')) : raw;
        };
        // This fixture holds the changed blind outcome steady during the independent re-estimate.
        var baseReply = reply;
        reply = call -> ESTIMATE.equals(call.stage) && call.memberId == member(id, 3)
                ? outcomeLine(0, 0, 100, 0, 0) + "\n理由：F-1仍是同一期初起点，坚持原有区间。" : baseReply.apply(call);
        startAndRun(id);
        assertEquals(5, section(id, "critiqueLedger").size());
        for (Issue issue : issues) {
            JSONObject row = ledgerRow(id, issue);
            assertEquals(issue.type, row.getString("problemType"));
            assertEquals(issue.explanation, row.getString("explanation"));
            assertEquals("坚持", row.getString("response"));
            assertEquals(issue.reason, row.getString("responseReason"));
            assertNull(row.get("changes"));
            assertEquals(issue == withdrawn ? "撤回" : "仍坚持", row.getString("reply"));
            assertNotNull(row.getString("replyReason"));
            assertTrue(row.getString("replyReason").contains("F-"));
            assertEquals(issue == withdrawn ? "经审查成立" : "最终分歧",
                    targetClass(id, issue.author, issue.suffix).getString("classification"));
        }
        JSONObject withdrawal = ledgerRow(id, withdrawn);
        assertEquals(WITHDRAW.substring(WITHDRAW.indexOf("理由：") + 3), withdrawal.getString("replyReason"));
        for (String field : List.of("disputeType", "observable", "reviewerPrediction", "resolvingData")) assertNull(withdrawal.get(field));
        JSONArray cruxes = section(id, "cruxes");
        assertEquals(2, cruxes.size());
        JSONObject driver = rowFor(cruxes, id, forecast);
        String originalPrediction = record(id, "ANSWER", member(id, 3)).getJSONArray("drivers").getJSONObject(0).getString("prediction");
        assertTrue(originalPrediction.contains("不超过50个基点"));
        assertEquals(originalPrediction, driver.getString("authorPrediction"));
        assertEquals(OBSERVABLE, driver.getString("observable"));
        assertEquals(PREDICTION, driver.getString("reviewerPrediction"));
        assertEquals(RESOLVING, driver.getString("resolvingData"));
        assertEquals("预测", ledgerRow(id, forecast).getString("disputeType"));
        for (String field : List.of("observable", "reviewerPrediction", "resolvingData"))
            assertEquals(driver.get(field), ledgerRow(id, forecast).get(field));
        JSONObject outcomeCrux = rowFor(cruxes, id, outcomeIssue);
        assertNull(outcomeCrux.get("reviewerMemberId"));
        assertEquals(EXTERNAL, outcomeCrux.getString("reviewerModel"));
        assertEquals(observable, outcomeCrux.getString("observable"));
        assertEquals(prediction, outcomeCrux.getString("reviewerPrediction"));
        assertEquals(data, outcomeCrux.getString("resolvingData"));
        assertPoints(outcomeCrux.getJSONObject("authorPrediction"), 0, 0, 100, 0, 0);
        JSONArray checks = section(id, "sourceChecks");
        assertEquals(1, checks.size());
        JSONObject check = rowFor(checks, id, factual);
        assertEquals("事实口径", check.getString("disputeType"));
        assertEquals(factual.explanation, check.getString("explanation"));
        assertEquals(ledgerRow(id, factual).get("replyReason"), check.get("replyReason"));
        assertEquals("推理", ledgerRow(id, reasoning).getString("disputeType"));
        assertEquals(Set.of("research_plan", BLIND, SHADOW, REVIEW, RESPONSE, ESTIMATE, REPLY),
                calls.stream().map(c -> c.stage).collect(Collectors.toSet()), "record source checks and cruxes without another model, search or debate");
        assertTrue(apiView(id).getJSONArray("crossExams").isEmpty());
        assertConcluded(id);
        assertStoredCalls(id);

        JSONObject before = apiView(id);
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        int count = calls.size();
        JSONObject cold = (JSONObject) JSON.toJSON(freshService().view(id));
        for (String name : List.of("peerReplies", "cruxes", "sourceChecks", "critiqueLedger", "targetClasses", "result")) {
            assertEquals(before.get(name), cold.get(name), name + " survives loss of call history and a service restart");
            assertEquals(before.get(name), apiView(id).get(name));
        }
        assertEquals(count, calls.size());
    }

    @ParameterizedTest(name = "classification: first reply {0}, other response {1} / reply {2} => {3}")
    @CsvSource({"撤回,坚持,撤回,经审查成立", "撤回,承认,不调用,经审查修正", "撤回,部分承认,撤回,经审查修正",
            "撤回,部分承认,仍坚持,最终分歧",
            "仍坚持,承认,不调用,最终分歧", "撤回,坚持,仍坚持,最终分歧", "未答复,承认,不调用,最终分歧",
            "撤回,坚持,未答复,最终分歧"})
    void classUsesAllActiveCritiquesAndDoesNotLetWithdrawalEraseOtherReviewers(String first, String response, String second, String category) throws Exception {
        long id = meeting(3);
        Issue a = insist(1, 3, "D3", first.equals("撤回") ? WITHDRAW : REASONING);
        Issue b = opinion(2, 3, "D3", response, second.equals("撤回") ? WITHDRAW : REASONING);
        reply = call -> {
            String raw = replyStage(call);
            if (List.of(REPLY, REPLY_REWRITE).contains(call.stage)
                    && (reviewer(call) == 1 && first.equals("未答复") || reviewer(call) == 2 && second.equals("未答复")))
                return raw.replace("分歧类型：推理", "分歧类型：不确定");
            return raw;
        };
        startAndRun(id);
        assertEquals(first, ledgerRow(id, a).getString("reply"));
        assertEquals(response, ledgerRow(id, b).getString("response"));
        assertEquals(second.equals("不调用") ? null : second, ledgerRow(id, b).getString("reply"));
        assertEquals(category, targetClass(id, 3, "D3").getString("classification"));
        assertEquals(2, section(id, "critiqueLedger").size(), "withdrawal preserves historical critique and response");
        assertEquals(1 + (NOT_FULLY_ACCEPTED.contains(response) ? 1 : 0), captured(id, REPLY).size());
        assertTrue(section(id, "cruxes").isEmpty());
        assertTrue(section(id, "sourceChecks").isEmpty());
        assertConcluded(id);
    }

    @Test
    void completedSlice2bMeetingDoesNotInventUnrepliedRowsOrNewSections() throws Exception {
        long id = meeting(3);
        Issue issue = insist(1, 3, "D3", REASONING);
        Set<String> facts = visibleFacts().stream().map(x -> ((JSONObject) x).getString("id")).collect(Collectors.toSet());
        for (int n = 1; n <= 3; n++) {
            var parsed = SectionedChineseAnswerParser.blind(blind(n), outcome, facts, member(id, n));
            assertNull(parsed.error);
            JSONObject answer = new JSONObject(true);
            answer.put("memberId", member(id, n));
            answer.put("answers", parsed.answers);
            answer.put("drivers", parsed.drivers);
            answer.put("rawText", blind(n));
            store(id, "ANSWER", member(id, n), answer);
        }
        JSONObject critique = new JSONObject(true);
        critique.put("targetId", target(id, 3, "D3"));
        critique.put("conclusion", "有问题");
        critique.put("problemType", issue.type);
        critique.put("explanation", issue.explanation);
        JSONObject review = new JSONObject(true);
        review.put("authorId", member(id, 3));
        review.put("reviewerMemberId", member(id, 1));
        review.put("reviewerModel", seats(id).get(0).getModelType());
        review.put("failed", false);
        review.put("items", List.of(critique));
        store(id, "PEER_REVIEW_M0", member(id, 3), review);
        JSONObject opinion = JSON.parseObject(critique.toJSONString());
        opinion.put("number", 1);
        for (String key : List.of("authorId", "reviewerMemberId", "reviewerModel")) opinion.put(key, review.get(key));
        JSONObject response = new JSONObject(true);
        response.put("authorId", member(id, 3));
        response.put("failed", false);
        response.put("opinions", List.of(opinion));
        response.put("items", JSON.parseArray("[{\"number\":1,\"response\":\"坚持\",\"reason\":\"F-1只确定起点。\"}]"));
        store(id, "PEER_RESPONSE", member(id, 3), response);
        store(id, "RESULT", 0L, object("completed-view.json").getJSONObject("result"));
        rooms.updateStatus(id, MeetingStatusEnum.CONCLUDED.getCode());
        int callCount = calls.size();
        JSONObject view = (JSONObject) JSON.toJSON(freshService().view(id));
        assertNoNewSections(view);
        assertEquals("最终分歧", targetClass(id, 3, "D3").getString("classification"));
        assertEquals(1, view.getJSONArray("critiqueLedger").size());
        assertNull(view.getJSONArray("critiqueLedger").getJSONObject(0).get("reply"));
        assertEquals(callCount, calls.size());
    }
}
