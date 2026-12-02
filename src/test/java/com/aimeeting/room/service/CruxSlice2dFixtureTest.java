package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CruxSlice2dFixtureTest extends CruxSlice2dFixture {
    @Test
    void fixtureReusesBlindPredictionsAndKeepsTwoSameTargetOpinionsDistinct() throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinions();
        assertTrue(blind(1).contains("累计净降息不超过50个基点"));
        assertTrue(blind(3).contains("联邦基金目标区间上限较起点下降不超过50个基点"));
        assertTrue(redRaw(id).contains("涉及：" + target(id, 1, "D1") + "、" + target(id, 3, "D1")));
        assertFalse(redRaw(id).contains("${"));
        List<Issue> author = issues.stream().filter(i -> i.author == 3).collect(Collectors.toList());
        assertEquals(3, author.size());
        StringBuilder prompt = new StringBuilder();
        for (int n = 0; n < author.size(); n++) prompt.append("同事意见 ").append(n + 1).append('（')
                .append(target(id, 3, author.get(n).suffix)).append("）\n").append(author.get(n).explanation).append("\n\n");
        String response = redStage(new Call(id, member(id, 3), RESPONSE, seats(id).get(2).getModelType(), "", prompt.toString()));
        assertTrue(response.contains("【回应 1】承认"));
        assertTrue(response.contains("【回应 2】部分承认\n理由："));
        assertTrue(response.contains("保留："));
        assertTrue(response.contains("【回应 3】坚持"));
        String estimate = redStage(new Call(id, member(id, 3), ESTIMATE, seats(id).get(2).getModelType(), "", ""));
        assertTrue(estimate.contains("【影响 1】"));
        assertTrue(estimate.contains("【影响 2】"));
        assertFalse(estimate.contains("【影响 3】"));
        Issue insisted = author.get(2);
        String reply = redStage(new Call(id, null, REPLY, RED_MODEL, "红队审查员，不是议员",
                "答复 1（" + target(id, 3, "D1") + "）\n你的原质疑：" + insisted.explanation + "\n作者理由：" + insisted.reason));
        assertEquals("【答复 1】" + FORECAST + "\n\n", reply);
        assertTrue(calls.isEmpty(), "fixture self-check never calls a provider");
    }

    @Test
    void ordinaryReviewScriptDoesNotAccidentallyEmitRedTeamCritiques() throws Exception {
        long id = redMeeting(EXTERNAL, EXTERNAL);
        redOpinions();
        Call call = new Call(id, null, REVIEW, EXTERNAL, "独立审查员，不是议员", "审查目标：" + target(id, 3, "O"));
        String raw = redStage(call);
        assertEquals(5, raw.split("结论：没问题", -1).length - 1);
        assertFalse(raw.contains("有问题"));
        assertFalse(raw.contains("共同质疑"));
        assertTrue(calls.isEmpty());
    }
}
