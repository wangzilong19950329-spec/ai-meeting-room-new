package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RoundtableV2RedTeamReviewIntegrationTest extends CruxSlice2dFixture {
    @Test
    void configurationPersistsWithoutAddingASeatOrReplacingAnExternalReviewer() throws Exception {
        long id = redMeeting(EXTERNAL, EXTERNAL);
        assertEquals(EXTERNAL, record(id, MODE, 0).getString("redTeamModelType"));
        assertEquals(List.of(EXTERNAL), record(id, MODE, 0).getJSONArray("externalReviewerModelTypes").toJavaList(String.class));
        assertEquals(3, seats(id).size());
        assertTrue(seats(id).stream().noneMatch(m -> EXTERNAL.equals(m.getModelType())));
        reply = call -> RED.equals(call.stage) ? CLEAN : redStage(call);
        startAndRun(id);
        assertEquals(9, captured(id, REVIEW).size());
        assertEquals(1, captured(id, RED).size());
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(3, captured(id, SHADOW).size());
        assertEquals(EXTERNAL, redView(id).getString("model"));
        assertFalse(redView(id).getBooleanValue("failed"));
        assertConcluded(id);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void omittedOrBlankModelRecordsUnconfiguredAndMakesNoNewCalls(String modelType) throws Exception {
        long id = redMeeting(modelType);
        startAndRun(id);
        assertEquals("", record(id, MODE, 0).getString("redTeamModelType"));
        assertEquals("", redView(id).getString("model"));
        assertEquals("未设红队", redView(id).getString("reason"));
        assertFalse(redView(id).getBooleanValue("failed"));
        assertTrue(requiredArray(redView(id), "blocks").isEmpty());
        assertEquals(6, peerCalls(id).size());
        assertEquals(6, captured(id, REVIEW).size());
        assertTrue(captured(id, RED).isEmpty());
        assertTrue(section(id, "critiqueLedger").isEmpty());
        assertConcluded(id);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "CARD")
    void cardIgnoresConfigurationAndPreservesLegacyPrompts(String mode) throws Exception {
        JSONObject request = request(mode);
        request.put("redTeamModelType", RED_MODEL);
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
        assertTrue(peerCalls(id).isEmpty());
        assertTrue(calls.stream().noneMatch(c -> RED_MODEL.equals(c.model)));
        assertConcluded(id);
    }

    @Test
    void reviewSeesWholeBlindAnswersBlindPoolAndSharedFactsAndChallengesBothDirections() throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinions();
        privateFact(id, 1, "F-900", "只给作者甲的私有研究，不是共同底稿");
        onCall = call -> {
            if (!RED.equals(call.stage)) return;
            assertEquals(3, captured(id, BLIND).size());
            assertEquals(3, captured(id, SHADOW).size());
            assertEquals(6, captured(id, REVIEW).size());
            assertTrue(captured(id, RESPONSE).isEmpty());
            assertTrue(captured(id, ESTIMATE).isEmpty());
        };
        startAndRun(id);
        assertEquals(1, captured(id, RED).size(), "one review of the group, not one call per member");
        Call call = captured(id, RED).get(0);
        assertNull(call.memberId);
        assertEquals(RED_MODEL, call.model);
        assertTrue(call.system.contains("红队审查员"));
        assertTrue(call.system.contains("不是议员"));
        for (String persona : List.of("宏观分析", "需求分析", "交易分析")) assertFalse(call.system.contains(persona));
        for (int a = 1; a <= 3; a++) {
            assertTrue(call.prompt.contains(record(id, "ANSWER", member(id, a)).getString("rawText")));
            for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) assertTrue(call.prompt.contains(target(id, a, suffix)));
        }
        for (Object raw : visibleFacts()) {
            JSONObject fact = (JSONObject) raw;
            assertTrue(call.prompt.contains(fact.getString("id")));
            assertTrue(call.prompt.contains(fact.getString("statement") == null ? fact.getString("question") : fact.getString("statement")));
        }
        assertFalse(call.prompt.contains("F-900"));
        assertFalse(call.prompt.contains("只给作者甲的私有研究"));
        assertTrue(call.prompt.contains("结果题-偏离"));
        assertTrue(call.prompt.contains("结果题-居中"));
        assertTrue(call.prompt.contains("基准") || call.prompt.contains("基率"));
        assertTrue(call.prompt.contains("共同判断"));
        assertTrue(call.prompt.matches("(?s).*(至少两|至少2|两位|两名|两个).*"));
        assertTrue(call.prompt.contains("相同") || call.prompt.contains("同一"));
        assertTrue(call.prompt.contains("推理"));
        assertTrue(call.prompt.contains("事实读错／事实撑不住结论／跳步或跨期限／口径偷换／有别的解释／其他"));
        assertTrue(call.prompt.contains("不要联网") || call.prompt.contains("不得联网"));
        assertEquals(apiView(id).getJSONObject("result").getJSONObject("blindOutcome"), promptPool(call.prompt));
        assertEquals(call.raw, redView(id).getString("rawText"));
        assertRedBlocks(id);
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @Test
    void twoCleanOutcomeBlocksAndNoSharedJudgmentsAreValidWithoutDownstreamCalls() throws Exception {
        long id = redMeeting(RED_MODEL);
        reply = call -> RED.equals(call.stage) ? "核对完成。\r\n" + CLEAN.replace("\n", "\r\n") : redStage(call);
        startAndRun(id);
        assertEquals(1, captured(id, RED).size());
        assertTrue(captured(id, RED_REWRITE).isEmpty());
        assertFalse(redView(id).getBooleanValue("failed"));
        assertEquals(2, requiredArray(redView(id), "blocks").size());
        for (String stage : List.of(RESPONSE, ESTIMATE, REPLY)) assertTrue(captured(id, stage).isEmpty());
        assertTrue(section(id, "critiqueLedger").isEmpty());
        for (Object raw : section(id, "targetClasses")) assertEquals("经审查成立", ((JSONObject) raw).getString("classification"));
        assertConcluded(id);
    }

    @ParameterizedTest(name = "red-team rewrite: {0}")
    @ValueSource(strings = {"missing-center", "duplicate-outcome", "duplicate-shared", "unknown-block", "single-member", "unknown-target",
            "duplicate-target", "bad-conclusion", "bad-type", "missing-explanation"})
    void invalidBlocksAreDiagnosedAndRewrittenOnceWithLinkedStoredAttempts(String defect) throws Exception {
        long id = redMeeting(RED_MODEL);
        redOpinions();
        String valid = redRaw(id), broken = malformed(id, defect);
        reply = call -> RED.equals(call.stage) ? broken : redStage(call);
        startAndRun(id);
        assertEquals(1, captured(id, RED).size());
        assertEquals(1, captured(id, RED_REWRITE).size());
        String rewrite = captured(id, RED_REWRITE).get(0).prompt;
        assertTrue(rewrite.contains(broken), "rewrite keeps the failed raw reply");
        assertTrue(rewriteDiagnostic(rewrite).contains(diagnostic(id, defect)), "diagnostic names the invalid block, target or value");
        assertEquals(broken, redView(id).getString("firstRawReply"));
        assertEquals(valid, redView(id).getString("rewriteRawReply"));
        assertEquals(valid, redView(id).getString("rawText"));
        assertFalse(redView(id).getBooleanValue("failed"));
        assertRedBlocks(id);
        assertEquals(8, section(id, "critiqueLedger").size());
        assertRewrite(id, RED, RED_REWRITE, 1);
        assertConcluded(id);
    }

    @Test
    void rewriteNamesAllProblemsAndTwoInvalidAttemptsAreFailedWithoutSalvagingCritiques() throws Exception {
        long id = redMeeting(RED_MODEL);
        String broken = malformed(id, "missing-center").replace(target(id, 3, "D1"), target(id, 1, "D2"))
                .replace("问题类型：跳步或跨期限", "问题类型：猜测");
        reply = call -> List.of(RED, RED_REWRITE).contains(call.stage) ? broken : redStage(call);
        startAndRun(id);
        assertEquals(1, captured(id, RED_REWRITE).size());
        String diagnostic = rewriteDiagnostic(captured(id, RED_REWRITE).get(0).prompt);
        assertTrue(diagnostic.contains(CENTER));
        assertTrue(diagnostic.contains(SHARED));
        assertTrue(diagnostic.contains("猜测"));
        assertTrue(diagnostic.contains("至少两") || diagnostic.contains("至少2") || diagnostic.contains("不同成员") || diagnostic.contains("不同议员"));
        assertTrue(redView(id).getBooleanValue("failed"));
        assertTrue(redView(id).getString("reason").contains(CENTER));
        assertEquals(broken, redView(id).getString("firstRawReply"));
        assertEquals(broken, redView(id).getString("rewriteRawReply"));
        assertTrue(requiredArray(redView(id), "blocks").isEmpty());
        assertTrue(section(id, "critiqueLedger").isEmpty());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertRewrite(id, RED, RED_REWRITE, 1);
        assertConcluded(id);
    }

    @Test
    void nonMember401IsRecordedAndOrdinaryPeerDeliberationStillFinishes() throws Exception {
        long id = redMeeting(RED_MODEL);
        Issue ordinary = opinion(1, 3, "D3", "部分承认", WITHDRAW);
        reply = call -> {
            if (RED.equals(call.stage)) throw new ModelCallFailed("http_401", "red team CLI 401 Unauthorized");
            return redStage(call);
        };
        startAndRun(id);
        assertEquals(1, captured(id, RED).size());
        assertTrue(captured(id, RED_REWRITE).isEmpty());
        assertTrue(redView(id).getBooleanValue("failed"));
        assertTrue(redView(id).getString("reason").contains("401"));
        assertEquals(1, section(id, "critiqueLedger").size());
        assertEquals("部分承认", ledgerRow(id, ordinary).getString("response"));
        assertEquals(1, captured(id, RESPONSE).size());
        assertEquals(1, captured(id, ESTIMATE).size());
        assertEquals(1, peerCalls(id).stream().filter(c -> RED.equals(c.getStage()) && "failed".equals(c.getStatus())
                && c.getErrorMessage().contains("401") && c.getMemberId() == null).count());
        assertConcluded(id);
    }

    String malformed(long id, String defect) {
        String raw = redRaw(id);
        switch (defect) {
            case "missing-center": return raw.replace(block(raw, "红队 " + CENTER), "");
            case "duplicate-outcome": return raw + "\n" + block(raw, "红队 " + DEVIATION);
            case "duplicate-shared": return raw + "\n" + block(raw, "红队 " + SHARED);
            case "unknown-block": return raw + "\n【红队 未知块】结论：没问题\n";
            case "single-member": return raw.replace(target(id, 3, "D1"), target(id, 1, "D2"));
            case "unknown-target": return raw.replace(target(id, 3, "D1"), target(id, 3, "D99"));
            case "duplicate-target": return raw.replace("涉及：", "涉及：" + target(id, 1, "D1") + "、");
            case "bad-conclusion": return raw.replaceFirst("结论：有问题", "结论：可能有问题");
            case "bad-type": return raw.replace("问题类型：跳步或跨期限", "问题类型：猜测");
            case "missing-explanation": return raw.replaceFirst("(?m)^说明：偏离质疑：.*$", "说明：");
            default: throw new AssertionError(defect);
        }
    }

    String diagnostic(long id, String defect) {
        switch (defect) {
            case "missing-center": return CENTER;
            case "unknown-block": return "未知块";
            case "single-member": return SHARED;
            case "duplicate-shared": return SHARED;
            case "unknown-target": return target(id, 3, "D99");
            case "duplicate-target": return target(id, 1, "D1");
            case "bad-type": return "猜测";
            default: return DEVIATION;
        }
    }

    static JSONObject promptPool(String prompt) {
        int heading = prompt.indexOf("盲答合并分布：");
        assertTrue(heading >= 0, "pooled input is labelled independently from member answers");
        int start = prompt.indexOf('{', heading), depth = 0;
        assertTrue(start >= 0);
        for (int i = start; i < prompt.length(); i++) {
            if (prompt.charAt(i) == '{') depth++;
            if (prompt.charAt(i) == '}' && --depth == 0) return JSON.parseObject(prompt.substring(start, i + 1));
        }
        throw new AssertionError("incomplete pooled distribution");
    }

    static String rewriteDiagnostic(String prompt) {
        int start = prompt.lastIndexOf("【上一版需要重写】"), end = prompt.lastIndexOf("上一版原文：");
        assertTrue(start >= 0 && end > start, "reuse the existing peer-stage correction envelope");
        return prompt.substring(start, end);
    }
}
