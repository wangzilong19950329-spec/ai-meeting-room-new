package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RoundtableV2PeerReviewIntegrationTest extends CruxSlice2bFixture {
    @Test
    void allSixUnabridgedExperimentReviewsParseWithoutRewriteAndReachTheirAuthors() throws Exception {
        long id = meeting(3);
        addReplayIssue(1, 2, "D3", 1, 8, 3, new double[5]);
        addReplayIssue(3, 2, "D3", 6, 8, 2, new double[5]);
        addReplayIssue(1, 3, "O", 2, 9, 8, new double[5]);
        addReplayIssue(1, 3, "D2", 2, 9, 6, new double[5]);
        addReplayIssue(1, 3, "D3", 2, 9, 3, new double[5]);
        addReplayIssue(2, 3, "O", 4, 9, 2, new double[5]);
        addReplayIssue(2, 3, "D2", 4, 9, 4, new double[5]);
        addReplayIssue(2, 3, "D3", 4, 9, 5, new double[5]);
        addReplayIssue(2, 1, "D1", 3, 7, 6, new double[5]);
        addReplayIssue(2, 1, "D3", 3, 7, 7, new double[5]);
        addReplayIssue(2, 1, "D4", 3, 7, 4, new double[5]);
        addReplayIssue(3, 1, "D1", 5, 7, 2, new double[5]);
        addReplayIssue(3, 1, "D3", 5, 7, 3, new double[5]);
        addReplayIssue(3, 1, "D4", 5, 7, 1, new double[5]);
        reply = call -> {
            if (!REVIEW.equals(call.stage)) return peerReply(call);
            int author = author(call), reviewer = reviewer(call);
            int source = reviewer == 1 ? (author == 2 ? 1 : 2) : reviewer == 2 ? (author == 1 ? 3 : 4) : (author == 1 ? 5 : 6);
            return callResource(source).getString("raw_reply_text").replace("M" + author + "-", "M" + member(id, author) + "-");
        };
        startAndRun(id);
        assertEquals(6, captured(id, REVIEW).size());
        assertTrue(captured(id, REVIEW_REWRITE).isEmpty());
        assertEquals(3, captured(id, RESPONSE).size());
        assertEquals(3, captured(id, ESTIMATE).size());
        assertEquals(14, section(id, "critiqueLedger").size());
        assertStoredCalls(id);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "accepted problem type: {0}")
    @ValueSource(strings = {"事实读错", "事实撑不住结论", "跳步或跨期限", "口径偷换", "有别的解释", "其他"})
    void everyAllowedProblemTypeIsAcceptedAndCleanTargetsNeedNoExplanation(String type) throws Exception {
        long id = meeting(3);
        addReplayIssue(1, 2, "D3", 1, 8, 3, new double[5]);
        Issue original = issues.remove(0);
        issues.add(new Issue(1, 2, "D3", type, original.explanation, block(callResource(8).getString("raw_reply_text"), "回应 3"), new double[5]));
        reply = call -> {
            String raw = peerReply(call);
            return REVIEW.equals(call.stage) ? raw.replace("\n说明：F-1只确定预测起点，未冒充未来观测。", "") : raw;
        };
        startAndRun(id);
        assertEquals(6, captured(id, REVIEW).size());
        assertTrue(captured(id, REVIEW_REWRITE).isEmpty());
        assertEquals(type, section(id, "critiqueLedger").getJSONObject(0).getString("problemType"));
        assertConcluded(id);
    }

    @Test
    void createDefaultsToNoExternalReviewersAndPersistsRequestedModelsWithoutAddingSeats() throws Exception {
        long empty = create("CRUX");
        assertEquals(new JSONArray(), record(empty, MODE, 0).getJSONArray("externalReviewerModelTypes"));
        long id = meeting(3, EXTERNAL, UNAVAILABLE);
        assertEquals(JSON.toJSON(List.of(EXTERNAL, UNAVAILABLE)), record(id, MODE, 0).getJSONArray("externalReviewerModelTypes"));
        assertEquals(3, seats(id).size());
        assertTrue(seats(id).stream().noneMatch(m -> List.of(EXTERNAL, UNAVAILABLE).contains(m.getModelType())));
        assertTrue(calls.isEmpty());
        assertTrue(jobs.isEmpty());
    }

    @ParameterizedTest(name = "review assignment for {0} members")
    @ValueSource(ints = {2, 3, 4, 5})
    void everyAuthorGetsAllPeersOrExactlyTheNextTwoRingReviewersAfterShadowVotes(int count) throws Exception {
        long id = meeting(count);
        onCall = call -> {
            if (REVIEW.equals(call.stage)) for (AiMeetingMember seat : seats(id)) {
                assertNotNull(records.selectOne(id, "ANSWER", seat.getId()));
                assertNotNull(records.selectOne(id, CARD_ANSWER, seat.getId()));
                assertNull(records.selectOne(id, "RESULT", 0L));
            }
        };
        startAndRun(id);
        assertEquals(count * (count <= 3 ? count - 1 : 2), captured(id, REVIEW).size(), "review even unanimous blind answers");
        Set<String> actual = new HashSet<>();
        for (Call call : captured(id, REVIEW)) {
            assertTrue(actual.add(author(call) + "<-" + reviewer(call)), "a pair must not be called twice");
            assertNotEquals(author(call), reviewer(call), "no self-review");
            assertEquals(member(id, reviewer(call)), call.memberId);
        }
        Set<String> expected = new HashSet<>();
        for (int author = 1; author <= count; author++) {
            if (count <= 3) {
                for (int reviewer = 1; reviewer <= count; reviewer++) if (author != reviewer) expected.add(author + "<-" + reviewer);
            } else {
                expected.add(author + "<-" + (author % count + 1));
                expected.add(author + "<-" + ((author + 1) % count + 1));
            }
        }
        assertEquals(expected, actual);
        assertEquals(actual.size(), section(id, "peerReviews").size());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertTrue(captured(id, ESTIMATE).isEmpty());
        assertConcluded(id);
        assertStoredCalls(id);
    }

    @Test
    void reviewUsesWholeAcceptedRawTextAndAuthorsVisibleFactsInsteadOfReviewersPrivateFacts() throws Exception {
        long id = meeting(3, EXTERNAL);
        privateResearch(id, 1, "F-900", "仅作者甲可见的黄金库存资料");
        privateResearch(id, 2, "F-901", "仅审查者乙可见的仓单资料");
        String accepted = "作者独有开场。\r\n" + blind(1).replace("\n", "\r\n");
        reply = call -> BLIND.equals(call.stage) && call.memberId == member(id, 1) ? accepted : peerReply(call);
        startAndRun(id);
        List<Call> reviews = captured(id, REVIEW).stream().filter(c -> author(c) == 1).collect(Collectors.toList());
        assertEquals(3, reviews.size());
        for (Call call : reviews) {
            assertTrue(call.prompt.contains(accepted), "the review must see accepted rawText byte for byte");
            assertTrue(call.prompt.contains("F-900") && call.prompt.contains("仅作者甲可见"));
            assertFalse(call.prompt.contains("F-901") || call.prompt.contains("仅审查者乙可见"));
            assertFalse(call.prompt.contains("影子理由") || call.prompt.contains("影子专用"));
            for (String instruction : List.of("事实是否读对", "事实是否支持结论", "推理是否跳步或跨期限", "口径是否一致",
                    "是否有其他解释", "不要求找出问题", "不因预测方向相同就跳过推理审查", "未交叉核实", "缺口",
                    "不要联网或调用工具", "恰好各出现一次", "没问题", "有问题", "事实读错", "事实撑不住结论",
                    "跳步或跨期限", "口径偷换", "有别的解释", "其他", "说明：")) {
                assertTrue(call.prompt.contains(instruction), "missing experimental instruction " + instruction);
            }
            for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) assertTrue(call.prompt.contains(target(id, 1, suffix)));
        }
        Call independent = reviews.stream().filter(c -> EXTERNAL.equals(c.model)).findFirst().orElseThrow();
        assertTrue(independent.system.contains("独立审查员") && independent.system.contains("不是议员"));
        for (AiMeetingMember seat : seats(id)) assertFalse(independent.system.contains(seat.getPersona()));
        assertStoredCalls(id);
    }

    @Test
    void oldAnswersWithoutRawTextAreRebuiltFromAvailableFieldsWithoutChangingStoredAnswers() throws Exception {
        long id = meeting(3);
        Set<String> facts = visibleFacts().stream().map(x -> ((JSONObject) x).getString("id")).collect(Collectors.toSet());
        for (int n = 1; n <= 3; n++) {
            var parsed = SectionedChineseAnswerParser.blind(blind(n), outcome, facts, member(id, n));
            assertNull(parsed.error);
            JSONObject old = new JSONObject(true);
            old.put("memberId", member(id, n));
            old.put("memberName", seats(id).get(n - 1).getMemberName());
            old.put("skipped", false);
            old.put("answers", parsed.answers);
            old.put("drivers", parsed.drivers);
            if (n == 2) for (Object raw : parsed.drivers) ((JSONObject) raw).remove("basis");
            store(id, "ANSWER", member(id, n), old);
        }
        List<String> before = seats(id).stream().map(m -> records.selectOne(id, "ANSWER", m.getId()).getPayload()).collect(Collectors.toList());
        startAndRun(id);
        assertEquals(6, captured(id, REVIEW).size());
        assertTrue(captured(id, BLIND).isEmpty());
        for (Call call : captured(id, REVIEW)) {
            JSONObject old = record(id, "ANSWER", member(id, author(call)));
            assertTrue(call.prompt.contains("【结果题】") && call.prompt.contains("跌超31%"));
            for (Object raw : old.getJSONArray("drivers")) {
                JSONObject driver = (JSONObject) raw;
                for (String key : List.of("claim", "prediction", "falsifier", "outcomeImpact")) {
                    assertTrue(call.prompt.contains(driver.getString(key)), key);
                }
                if (driver.containsKey("basis")) assertTrue(call.prompt.contains(driver.getString("basis")));
                for (Object fact : driver.getJSONArray("factIds")) assertTrue(call.prompt.contains(fact.toString()));
            }
        }
        assertEquals(before, seats(id).stream().map(m -> records.selectOne(id, "ANSWER", m.getId()).getPayload()).collect(Collectors.toList()));
        assertConcluded(id);
    }

    @Test
    void oneRewriteReportsEveryMissingDuplicateUnknownTargetAndBadConclusionAndType() throws Exception {
        long id = meeting(3);
        reply = call -> {
            if (!REVIEW.equals(call.stage) || author(call) != 2 || reviewer(call) != 1) return peerReply(call);
            String raw = reviewReply(call);
            return raw.replace(block(raw, "审查 " + target(id, 2, "D1")), "")
                    .replace("【审查 " + target(id, 2, "D2") + "】结论：没问题", "【审查 " + target(id, 2, "D2") + "】结论：也许")
                    .replace("【审查 " + target(id, 2, "D3") + "】结论：没问题", "【审查 " + target(id, 2, "D3") + "】结论：有问题\n问题类型：臆测")
                    + block(raw, "审查 " + target(id, 2, "O")) + "\n【审查 M999999-D9】结论：没问题\n";
        };
        startAndRun(id);
        assertEquals(1, captured(id, REVIEW_REWRITE).size());
        String prompt = captured(id, REVIEW_REWRITE).get(0).prompt.substring(captured(id, REVIEW).stream()
                .filter(c -> author(c) == 2 && reviewer(c) == 1).findFirst().orElseThrow().prompt.length());
        for (String token : List.of(target(id, 2, "D1"), target(id, 2, "O"), "M999999-D9", target(id, 2, "D2"),
                target(id, 2, "D3"), "结论", "问题类型")) assertTrue(prompt.contains(token), prompt);
        assertTrue(section(id, "peerReviews").stream().map(x -> (JSONObject) x).noneMatch(x -> x.getBooleanValue("failed")));
        assertRewrite(id, REVIEW, REVIEW_REWRITE, 1);
        assertConcluded(id);
    }

    @ParameterizedTest(name = "failed review: {0}")
    @ValueSource(strings = {"missing-target", "duplicate-target", "unknown-target", "bad-conclusion", "bad-type", "missing-explanation"})
    void invalidReviewAfterOneRewriteIsVisibleSkippedAndCannotClassifyOrEnterTheLedger(String defect) throws Exception {
        long id = meeting(3);
        reply = call -> {
            if (!List.of(REVIEW, REVIEW_REWRITE).contains(call.stage) || author(call) != 2) return peerReply(call);
            String raw = reviewReply(call), heading = "审查 " + target(id, 2, "D1");
            switch (defect) {
                case "missing-target": return raw.replace(block(raw, heading), "");
                case "duplicate-target": return raw + block(raw, heading);
                case "unknown-target": return raw + "【审查 M999999-D9】结论：没问题\n";
                case "bad-conclusion": return raw.replace("结论：没问题", "结论：大概没问题");
                case "bad-type": return raw.replace("结论：没问题", "结论：有问题\n问题类型：未分类");
                case "missing-explanation": return "【审查 " + target(id, 2, "O") + "】结论：有问题\n问题类型：事实读错\n"
                        + raw.substring(raw.indexOf("【审查 " + target(id, 2, "D1")));
                default: throw new AssertionError(defect);
            }
        };
        startAndRun(id);
        assertEquals(2, captured(id, REVIEW_REWRITE).size());
        List<JSONObject> failed = section(id, "peerReviews").stream().map(x -> (JSONObject) x)
                .filter(x -> x.getBooleanValue("failed")).collect(Collectors.toList());
        assertEquals(2, failed.size());
        for (JSONObject failure : failed) {
            assertFalse(failure.getString("reason").isBlank());
            assertTrue(failure.toJSONString().contains("【审查"), "raw failed replies are inspectable");
        }
        for (String suffix : List.of("O", "D1", "D2", "D3", "D4")) assertEquals("未审", targetClass(id, 2, suffix).getString("classification"));
        assertTrue(section(id, "critiqueLedger").isEmpty());
        assertTrue(captured(id, RESPONSE).isEmpty());
        assertRewrite(id, REVIEW, REVIEW_REWRITE, 2);
        assertConcluded(id);
    }

    @Test
    void independentReviewerSuccessAnd401AreStoredWithoutSeatsAnswersVotesOrPause() throws Exception {
        long id = meeting(3, EXTERNAL, UNAVAILABLE);
        addReplayIssue(0, 2, "D3", 1, 8, 3, new double[]{0, 2, 2, -3, -1});
        startAndRun(id);
        assertEquals(12, captured(id, REVIEW).size());
        for (String model : List.of(EXTERNAL, UNAVAILABLE)) {
            List<Call> independent = captured(id, REVIEW).stream().filter(c -> model.equals(c.model)).collect(Collectors.toList());
            assertEquals(3, independent.size());
            assertEquals(Set.of(1, 2, 3), independent.stream().map(this::author).collect(Collectors.toSet()));
        }
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(3, captured(id, SHADOW).size());
        assertEquals(3, seats(id).size());
        assertEquals(1, captured(id, RESPONSE).size(), "external critiques reach the author");
        assertEquals(1, captured(id, ESTIMATE).size());
        List<AiMeetingV2ModelCall> saved = v2.modelCalls(id, null, null);
        assertEquals(calls.size(), saved.size());
        for (AiMeetingV2ModelCall row : saved) {
            if (!List.of(EXTERNAL, UNAVAILABLE).contains(row.getModel())) continue;
            assertNull(row.getMemberId(), "an external reviewer is never attributed to a member");
            assertEquals(REVIEW, row.getStage());
            assertTrue(row.getSystemText().contains("独立审查员") && row.getSystemText().contains("不是议员"));
            if (UNAVAILABLE.equals(row.getModel())) {
                assertEquals("failed", row.getStatus());
                assertTrue(row.getErrorMessage().contains("401"));
            } else assertEquals("ok", row.getStatus());
        }
        List<JSONObject> failures = section(id, "peerReviews").stream().map(x -> (JSONObject) x)
                .filter(x -> x.getBooleanValue("failed")).collect(Collectors.toList());
        assertEquals(3, failures.size());
        assertTrue(failures.stream().allMatch(x -> x.getString("reason").contains("401")));
        JSONObject row = section(id, "critiqueLedger").getJSONObject(0);
        assertEquals(EXTERNAL, row.getString("reviewerModel"));
        assertNull(row.getLong("reviewerMemberId"));
        assertEquals("承认", row.getString("response"));
        verify(workflow, never()).markReviewedEvidenceBlocked(eq(id), anyString());
        assertConcluded(id);
    }

    private void privateResearch(long id, int author, String factId, String text) {
        JSONObject research = JSON.parseObject("{\"rounds\":[],\"facts\":[],\"visibleFactIds\":[]}");
        research.put("memberId", member(id, author));
        research.put("memberName", seats(id).get(author - 1).getMemberName());
        JSONObject fact = new JSONObject(true);
        fact.put("id", factId);
        fact.put("tier", "F");
        fact.put("statement", text);
        research.getJSONArray("facts").add(fact);
        research.getJSONArray("visibleFactIds").add(factId);
        store(id, "RESEARCH", member(id, author), research);
    }
}
