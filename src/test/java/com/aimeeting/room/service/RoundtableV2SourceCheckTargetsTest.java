package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which facts the source check opens, and why each one. */
class RoundtableV2SourceCheckTargetsTest {

    private static final Map<String, JSONObject> FACTS = new LinkedHashMap<>();

    static {
        fact("F-1", "F", "2025年营收：100亿元");
        fact("F-2", "F", "距近60个交易日最高价回撤（截至 2026-10-17，程序计算）：-19.49%");
        fact("L-1", "L", "待核验的订单规模80亿");
        fact("G-1", "G", null);
    }

    private static void fact(String id, String tier, String statement) {
        JSONObject fact = new JSONObject(true);
        fact.put("id", id);
        fact.put("tier", tier);
        if (statement != null) fact.put("statement", statement);
        FACTS.put(id, fact);
    }

    @Test
    void citedLowConfidenceFactsAndGapsComeFirstThenEveryChallengedFactWhateverItsTier() {
        JSONObject targets = RoundtableV2Service.sourceCheckTargets(answersCiting("F-1", "L-1", "G-1"), FACTS,
                exams(challenge("F-1", "甲", "增减方向读反了"), challenge("L-1", "乙", "数量级可疑")));

        assertEquals(List.of("L-1", "G-1", "F-1"), targets.getJSONArray("targets").toJavaList(String.class));
        JSONObject triggers = targets.getJSONObject("triggers");
        assertEquals(List.of("被引用", "乙质疑：数量级可疑"), triggers.getJSONArray("L-1").toJavaList(String.class));
        assertEquals(List.of("被引用"), triggers.getJSONArray("G-1").toJavaList(String.class));
        assertEquals(List.of("甲质疑：增减方向读反了"), triggers.getJSONArray("F-1").toJavaList(String.class));
    }

    @Test
    void aChallengedProgramComputedStatisticIsRecordedAsNotCheckedAndAnUnknownIdIsIgnored() {
        JSONObject targets = RoundtableV2Service.sourceCheckTargets(answersCiting("F-1"), FACTS,
                exams(challenge("F-2", "丙", "回撤口径可疑"), challenge("F-99", "丙", "不存在")));

        assertEquals(List.of(), targets.getJSONArray("targets").toJavaList(String.class));
        JSONObject skipped = targets.getJSONArray("notChecked").getJSONObject(0);
        assertEquals("F-2", skipped.getString("factId"));
        assertEquals("丙质疑：回撤口径可疑", skipped.getString("trigger"));
        assertEquals("程序根据行情数据计算的统计，没有原文可核对", skipped.getString("why"));
        assertEquals(1, targets.getJSONArray("notChecked").size());
    }

    private static JSONArray answersCiting(String... factIds) {
        JSONObject reason = new JSONObject(true);
        reason.put("text", "理由");
        reason.put("factIds", List.of(factIds));
        JSONObject item = new JSONObject(true);
        item.put("questionId", "Q1");
        item.put("optionId", "A");
        item.put("reasons", List.of(reason));
        JSONObject answer = new JSONObject(true);
        answer.put("memberName", "甲");
        answer.put("answers", List.of(item));
        return JSON.parseArray(JSON.toJSONString(List.of(answer)));
    }

    private static JSONObject challenge(String factId, String by, String reason) {
        JSONObject challenge = new JSONObject(true);
        challenge.put("factId", factId);
        challenge.put("by", by);
        challenge.put("reason", reason);
        return challenge;
    }

    private static JSONArray exams(JSONObject... challenges) {
        JSONObject exam = new JSONObject(true);
        exam.put("questionId", "Q1");
        exam.put("factChallenges", List.of(challenges));
        return JSON.parseArray(JSON.toJSONString(List.of(exam)));
    }
}
