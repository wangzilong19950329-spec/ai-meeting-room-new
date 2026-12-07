package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which author responses go back to the reviewer. A response stored before 2026-12-07 has no replyStances and keeps
 * its meaning (only 坚持 was sent), so a meeting like 110 is not shown as if its partial concessions were answered.
 */
class CruxPeerDiscussionReplyStancesTest {
    @Test
    void aNewResponseSendsInsistedAndPartlyAcceptedCritiquesWithTheRetainedPart() {
        JSONArray opinions = CruxPeerDiscussion.replyOpinions(response(true), 7L, "m", null);
        assertEquals(List.of(1, 2), opinionNumbers(opinions));
        assertEquals("部分承认", opinions.getJSONObject(1).getString("response"));
        assertEquals("保留预测方向", opinions.getJSONObject(1).getString("kept"));
    }

    @Test
    void anOldResponseWithoutReplyStancesSendsOnlyInsistedCritiques() {
        assertEquals(List.of(1), opinionNumbers(CruxPeerDiscussion.replyOpinions(response(false), 7L, "m", null)));
    }

    @Test
    void theReplyPromptShowsTheRetainedPartWithTheWordingValidatedOnMeeting108() {
        JSONArray opinions = CruxPeerDiscussion.replyOpinions(response(true), 7L, "m", null);
        JSONObject answer = JSON.parseObject("{\"memberId\":3,\"rawText\":\"作者全文\"}");
        String prompt = CruxPeerDiscussion.replyPrompt(answer, new JSONObject(), opinions, "底稿");
        assertTrue(prompt.startsWith("作者对你的以下质疑没有完全承认（坚持或部分承认）。"), prompt);
        assertTrue(prompt.contains("作者部分承认时，只判断作者保留的部分：保留部分站得住就撤回；"
                + "保留部分仍有你质疑的问题，或带来新的问题，才仍坚持。"), prompt);
        assertTrue(prompt.contains("作者回应：部分承认\n作者理由：接受一半\n作者保留：保留预测方向\n"), prompt);
        assertTrue(prompt.contains("作者回应：坚持\n作者理由：不同意\n\n"), "an insisted item has no 保留 line");
        assertTrue(prompt.contains("待答复的未完全承认项："), prompt);
    }

    private static JSONObject response(boolean withStances) {
        JSONObject response = new JSONObject(true);
        JSONArray opinions = new JSONArray();
        JSONArray items = new JSONArray();
        String[][] rows = {{"坚持", "不同意", null}, {"部分承认", "接受一半", "保留预测方向"}, {"承认", "同意", null}};
        for (int n = 1; n <= rows.length; n++) {
            JSONObject opinion = new JSONObject(true);
            opinion.put("number", n);
            opinion.put("targetId", "M3-D" + n);
            opinion.put("reviewerMemberId", 7L);
            opinion.put("reviewerModel", "m");
            opinion.put("explanation", "质疑" + n);
            opinion.put("problemType", "有别的解释");
            opinions.add(opinion);
            JSONObject item = new JSONObject(true);
            item.put("number", n);
            item.put("response", rows[n - 1][0]);
            item.put("reason", rows[n - 1][1]);
            item.put("kept", rows[n - 1][2]);
            items.add(item);
        }
        response.put("opinions", opinions);
        response.put("items", items);
        if (withStances) response.put("replyStances", List.of("坚持", "部分承认"));
        return response;
    }

    private static List<Integer> opinionNumbers(JSONArray opinions) {
        List<Integer> numbers = new ArrayList<>();
        for (Object raw : opinions) numbers.add(((JSONObject) raw).getIntValue("opinionNumber"));
        return numbers;
    }
}
