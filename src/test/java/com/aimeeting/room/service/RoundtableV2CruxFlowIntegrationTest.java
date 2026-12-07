package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Slice 1 stops after private shadow votes, even when every blind forecast agrees. */
class RoundtableV2CruxFlowIntegrationTest extends CruxSlice1Fixture {
    @Test
    void replayRawTextsAreByteExactCopies() throws Exception {
        for (Object raw : JSON.parseArray(resource("replay-sha256.json"))) {
            JSONObject entry = (JSONObject) raw;
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(resource(entry.getString("file")).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) hex.append(String.format("%02x", b & 255));
            assertEquals(entry.getString("sha256"), hex.toString(), entry.getString("file"));
        }
    }

    @ParameterizedTest(name = "real replay: {0}, member {1}")
    @CsvSource({"part1, 1", "part1, 2", "part1, 3", "part1b, 1", "part1b, 2", "part1b, 3"})
    void everyRealReplayParsesFirstTryWithoutLosingOutcomeOrDriverFields(String part, int number) throws Exception {
        long id = seededCrux();
        String raw = resource(part + "/blind-M" + number + "-attempt1.txt");
        reply = call -> isBlind(call) ? raw : defaultReply(call);

        startAndRun(id);

        JSONObject expected = JSON.parseArray(resource(part + "/expected.json")).getJSONObject(number - 1);
        Set<String> ids = new HashSet<>();
        for (AiMeetingMember member : seats(id)) {
            JSONObject answer = record(id, "ANSWER", member.getId());
            assertFalse(answer.getBooleanValue("skipped"), answer.toJSONString());
            assertNull(answer.get("rewriteReason"), "real replay replies must parse on the first attempt");
            assertEquals(1, answer.getJSONArray("answers").size(), "blind answers contain only OUTCOME");
            JSONObject distribution = answer.getJSONArray("answers").getJSONObject(0);
            assertEquals("OUTCOME", distribution.getString("questionId"));
            assertEquals(Set.of("A", "B", "C", "D", "E"), distribution.getJSONObject("probabilities").keySet());
            for (String key : List.of("A", "B", "C", "D", "E")) {
                assertEquals(expected.getJSONObject("outcome").getDoubleValue(key) / 100,
                        distribution.getJSONObject("probabilities").getDoubleValue(key), 0.000001);
            }
            assertTrue(distribution.getJSONArray("reasons").toJSONString().contains(expected.getString("reason")));
            assertFalse(distribution.getString("falsifier").isBlank(), "the existing OUTCOME contract needs a falsifier");
            JSONArray drivers = answer.getJSONArray("drivers");
            assertNotNull(drivers);
            assertEquals(expected.getJSONArray("drivers").size(), drivers.size());
            for (int i = 0; i < drivers.size(); i++) {
                JSONObject driver = drivers.getJSONObject(i);
                JSONObject original = expected.getJSONArray("drivers").getJSONObject(i);
                assertEquals(member.getId() + "-D" + (i + 1), driver.getString("id"));
                assertTrue(ids.add(driver.getString("id")), "driver IDs cannot collide across members");
                assertEquals(original.getString("claim"), driver.getString("claim"));
                assertEquals(original.getJSONArray("fact_ids"), driver.getJSONArray("factIds"));
                assertEquals(original.getString("prediction"), driver.getString("prediction"));
                assertEquals(original.getString("falsification"), driver.getString("falsifier"));
                assertEquals(original.getString("outcome_impact"), driver.getString("outcomeImpact"));
                assertEquals(original.getInteger("importance"), driver.getInteger("importance"));
            }
        }
        assertEquals(3, captured(id, BLIND).size());
        assertTrue(captured(id, REWRITE).isEmpty());
        assertStoredCalls(id);
    }

    @ParameterizedTest(name = "valid format variation: {0}")
    @ValueSource(strings = {"preamble", "three-drivers", "five-drivers", "sum-99", "sum-101", "ascii-colon"})
    void acceptsPreambleDriverBoundsAndProbabilityTolerance(String variation) throws Exception {
        long id = seededCrux();
        String raw = validVariation(variation);
        reply = call -> isBlind(call) ? raw : defaultReply(call);
        startAndRun(id);
        for (AiMeetingMember member : seats(id)) {
            JSONObject answer = record(id, "ANSWER", member.getId());
            assertFalse(answer.getBooleanValue("skipped"), answer.toJSONString());
            assertNull(answer.get("rewriteReason"));
            assertEquals(variation.equals("three-drivers") ? 3 : variation.equals("five-drivers") ? 5 : 4,
                    answer.getJSONArray("drivers").size());
            JSONObject probabilities = answer.getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities");
            double sum = probabilities.values().stream().mapToDouble(v -> ((Number) v).doubleValue()).sum();
            assertEquals(1.0, sum, 0.0001, "accepted tolerance must be normalized for OUTCOME scoring");
        }
        assertEquals(3, captured(id, BLIND).size());
        assertTrue(captured(id, REWRITE).isEmpty());
    }

    @ParameterizedTest(name = "missing driver field: {0}")
    @ValueSource(strings = {"依据", "我的预测", "什么情况说明我错了", "对结果题的影响", "重要性"})
    void oneRewriteNamesTheMissingDriverFieldAndKeepsBothRawReplies(String field) throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = raw().replaceFirst("(?m)^" + field + "：[^\\n]*(?:\\n|$)", "");
        reply = call -> Long.valueOf(target).equals(call.memberId) && isFirstBlind(call)
                ? invalid : defaultReply(call);
        startAndRun(id);
        JSONObject answer = record(id, "ANSWER", target);
        assertFalse(answer.getBooleanValue("skipped"), answer.toJSONString());
        assertNotNull(answer.getString("rewriteReason"));
        assertTrue(answer.getString("rewriteReason").contains(field), answer.toJSONString());
        assertTrue(answer.getString("rewriteReason").matches("(?s).*驱动\\s*1.*"), answer.toJSONString());
        assertEquals(1, captured(id, REWRITE).size());
        assertTrue(captured(id, REWRITE).get(0).prompt.contains(answer.getString("rewriteReason")));
        assertRewriteChain(id, target, invalid);
    }

    @ParameterizedTest(name = "blank driver field: {0}")
    @ValueSource(strings = {"依据", "我的预测", "什么情况说明我错了", "对结果题的影响", "重要性"})
    void blankDriverFieldsCannotPassAsPresent(String field) throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = raw().replaceFirst("(?m)^" + field + "：[^\\n]*", field + "：   ");
        reply = call -> Long.valueOf(target).equals(call.memberId) && isBlind(call)
                ? invalid : defaultReply(call);
        startAndRun(id);
        assertPausedOnBlindFormat(id, target, field);
        assertEquals(1, captured(id, REWRITE).size());
        assertRewriteChain(id, target, invalid);
    }

    /** User decision 2026-12-07: a blind answer still malformed after its rewrite pauses the meeting, never voids. */
    @ParameterizedTest(name = "invalid Chinese reply: {0}")
    @CsvSource({"no-outcome,结果题", "duplicate-outcome,结果题", "missing-bin,跌超31%",
            "sum-low,100", "sum-high,100", "negative,0", "over-100,100", "no-reason,理由",
            "two-drivers,3", "six-drivers,5", "no-claim,主张", "duplicate-driver,编号",
            "importance-zero,重要性", "importance-six,重要性", "importance-fraction,重要性",
            "no-fact-id,事实", "unknown-fact,F-99999", "unknown-fact-in-prediction,F-99999",
            "unknown-fact-in-outcome,F-99999"})
    void secondInvalidReplyPausesTheMeetingWithThatMembersReason(String defect, String errorToken) throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = invalidReply(defect);
        reply = call -> Long.valueOf(target).equals(call.memberId) && isBlind(call)
                ? invalid : defaultReply(call);
        startAndRun(id);
        assertPausedOnBlindFormat(id, target, errorToken);
        assertEquals(1, captured(id, REWRITE).size(), "only one format rewrite, never an extraction model");
        assertEquals(1, captured(id, BLIND).size(), "later members wait until the format is fixed");
        assertRewriteChain(id, target, invalid);
    }

    @Test
    void everyBlindPromptAsksToCopyTheMarkersVerbatim() throws Exception {
        long id = seededCrux();
        startAndRun(id);
        assertEquals(3, captured(id, BLIND).size());
        for (Call call : captured(id, BLIND)) {
            String requirement = call.prompt.substring(call.prompt.indexOf("\n【作答要求】") + 1).split("\n")[0];
            assertTrue(requirement.endsWith(COPY_MARKERS), requirement);
        }
    }

    /**
     * Meeting 110 paused after seat 乙's rewrite still had its 理由 under "## 理由". Resuming continues from that
     * stored rewrite instead of asking for a new first answer, even though the answer requirements gained a sentence
     * since: only the model, the system prompt and the card and facts the member saw must be the same.
     */
    @Test
    void resumeRewritesTheLatestStoredReplyUnderTheCurrentPrompt() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String first = markdownReply(false);
        String second = markdownReply(true);
        reply = call -> !Long.valueOf(target).equals(call.memberId) ? defaultReply(call)
                : BLIND.equals(call.stage) ? first
                : REWRITE.equals(call.stage) ? (ofMember(captured(id, REWRITE), target).size() == 1 ? second : raw())
                : defaultReply(call);
        startAndRun(id);
        assertPausedOnBlindFormat(id, target, "理由");
        assertEquals(1, jdbc.update("UPDATE ai_meeting_v2_model_call SET prompt_text = REPLACE(prompt_text, ?, '') "
                + "WHERE meeting_id = ? AND member_id = ? AND stage = ?", COPY_MARKERS, id, target, BLIND));
        assertEquals(1, jdbc.update("UPDATE ai_meeting_v2_model_call SET prompt_text = REPLACE(prompt_text, ?, '') "
                + "WHERE meeting_id = ? AND member_id = ? AND stage = ?", COPY_MARKERS, id, target, REWRITE));

        startAndRun(id);

        assertEquals(1, ofMember(captured(id, BLIND), target).size(), "no new first answer");
        List<Call> rewrites = ofMember(captured(id, REWRITE), target);
        assertEquals(2, rewrites.size());
        String error = SectionedChineseAnswerParser.blind(second, outcome, cruxFactIds(id, target), target).error;
        assertTrue(error.contains(SectionedChineseAnswerParser.UNREAD_INTRO) && error.contains("## 理由"), error);
        assertEquals(ofMember(captured(id, BLIND), target).get(0).prompt + KEEP_AND_FIX.apply(second, error),
                rewrites.get(1).prompt);
        List<AiMeetingV2ModelCall> rows = v2.modelCalls(id, target, REWRITE);
        assertEquals(rows.get(0).getId(), rows.get(1).getParentCallId());
        JSONObject answer = record(id, "ANSWER", target);
        assertFalse(answer.getBooleanValue("skipped"), answer.toJSONString());
        assertEquals(raw(), answer.getString("rawText"));
        assertEquals(error, answer.getString("rewriteReason"));
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
    }

    @Test
    void aStoredReplyAskedOnOtherFactsIsNotContinued() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String first = markdownReply(false);
        reply = call -> !Long.valueOf(target).equals(call.memberId) ? defaultReply(call)
                : BLIND.equals(call.stage) ? first
                : REWRITE.equals(call.stage) ? (ofMember(captured(id, REWRITE), target).size() == 1 ? first : raw())
                : defaultReply(call);
        startAndRun(id);
        assertPausedOnBlindFormat(id, target, "结果题");
        assertEquals(2, jdbc.update("UPDATE ai_meeting_v2_model_call SET prompt_text = REPLACE(prompt_text, ?, ?) "
                + "WHERE meeting_id = ? AND member_id = ? AND stage IN (?, ?)",
                "\n【作答要求】", "\n另一条事实\n【作答要求】", id, target, BLIND, REWRITE));

        startAndRun(id);

        assertEquals(2, ofMember(captured(id, BLIND), target).size(), "facts differ, so the member answers again");
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
    }

    @Test
    void currentOutcomeBinsAreUsedInsteadOfHardcodingReplayThresholds() throws Exception {
        for (Object raw : outcome.getJSONArray("options")) {
            JSONObject bin = (JSONObject) raw;
            bin.put("label", bin.getString("label").replace("31", "22").replace("10", "7"));
            for (String bound : List.of("lowerPct", "upperPct")) {
                if (bin.containsKey(bound)) {
                    int value = bin.getIntValue(bound);
                    bin.put(bound, Integer.signum(value) * (Math.abs(value) == 31 ? 22 : 7));
                }
            }
        }
        long id = seededCrux();
        String raw = raw();
        int newline = raw.indexOf('\n');
        String adjusted = raw.substring(0, newline).replace("31", "22").replace("10", "7") + raw.substring(newline);
        reply = call -> isBlind(call) ? adjusted : defaultReply(call);
        startAndRun(id);
        assertEquals(3, captured(id, BLIND).size());
        assertTrue(captured(id, REWRITE).isEmpty());
        assertTrue(captured(id, BLIND).stream().allMatch(c -> c.prompt.contains("跌超22%") && c.prompt.contains("±7%以内")));
        JSONObject answer = record(id, "ANSWER", seats(id).get(0).getId());
        assertFalse(answer.getBooleanValue("skipped"));
        assertEquals(.38, answer.getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities").getDoubleValue("C"), .000001);
    }

    @Test
    void rewriteListsAllMissingFieldsInsteadOfDiscoveringOnePerAttempt() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = raw().replaceFirst("(?m)^我的预测：[^\\n]*\\n", "")
                .replaceFirst("(?m)^重要性：[^\\n]*\\n", "");
        reply = call -> Long.valueOf(target).equals(call.memberId) && isFirstBlind(call)
                ? invalid : defaultReply(call);
        startAndRun(id);
        JSONObject answer = record(id, "ANSWER", target);
        assertFalse(answer.getBooleanValue("skipped"));
        String error = answer.getString("rewriteReason");
        assertNotNull(error);
        assertTrue(error.contains("我的预测") && error.contains("重要性"), error);
        assertFalse(error.contains("缺少依据") || error.contains("缺少对结果题的影响"), error);
        assertEquals(1, captured(id, REWRITE).size());
        assertRewriteChain(id, target, invalid);
    }

    @Test
    void blindRewriteShowsTheFirstReplyAndAsksToKeepItsJudgementsAndNumbers() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = raw().replaceFirst("(?m)^重要性：[^\\n]*\\n", "");
        reply = call -> Long.valueOf(target).equals(call.memberId) && isFirstBlind(call)
                ? invalid : defaultReply(call);
        startAndRun(id);
        JSONObject answer = record(id, "ANSWER", target);
        assertFalse(answer.getBooleanValue("skipped"), answer.toJSONString());
        Call first = captured(id, BLIND).stream().filter(c -> Long.valueOf(target).equals(c.memberId))
                .findFirst().orElseThrow();
        assertEquals(1, captured(id, REWRITE).size());
        assertEquals(first.prompt + KEEP_AND_FIX.apply(invalid, answer.getString("rewriteReason")),
                captured(id, REWRITE).get(0).prompt);
        assertRewriteChain(id, target, invalid);
    }

    @Test
    void malformedShadowVoteIsRewrittenOnceWithTheFirstReplyAndSaved() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = shadow(target).substring(0, shadow(target).indexOf("【Q2】"));
        reply = call -> Long.valueOf(target).equals(call.memberId) && SHADOW.equals(call.stage) ? invalid
                : SHADOW_REWRITE.equals(call.stage) ? shadow(call.memberId) : defaultReply(call);
        startAndRun(id);
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        List<Call> rewrites = captured(id, SHADOW_REWRITE);
        assertEquals(1, rewrites.size());
        assertEquals(Long.valueOf(target), rewrites.get(0).memberId);
        Call first = captured(id, SHADOW).stream().filter(c -> Long.valueOf(target).equals(c.memberId))
                .findFirst().orElseThrow();
        JSONObject vote = record(id, CARD_ANSWER, target);
        assertEquals(2, vote.getJSONArray("answers").size());
        String reason = vote.getString("rewriteReason");
        assertNotNull(reason, vote.toJSONString());
        assertTrue(reason.contains("Q2"), reason);
        assertEquals(first.system, rewrites.get(0).system);
        assertEquals(first.prompt + KEEP_AND_FIX.apply(invalid, reason), rewrites.get(0).prompt);
        List<AiMeetingV2ModelCall> saved = v2.modelCalls(id, target, null);
        AiMeetingV2ModelCall firstRow = saved.stream().filter(c -> SHADOW.equals(c.getStage())).findFirst().orElseThrow();
        AiMeetingV2ModelCall rewriteRow = saved.stream().filter(c -> SHADOW_REWRITE.equals(c.getStage())).findFirst().orElseThrow();
        assertEquals(firstRow.getId(), rewriteRow.getParentCallId());
        assertStoredCalls(id);
    }

    @Test
    void shadowVoteStillPausesTheMeetingWhenTheRewriteIsAlsoMalformed() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String invalid = shadow(target).substring(0, shadow(target).indexOf("【Q2】"));
        reply = call -> Long.valueOf(target).equals(call.memberId)
                && (SHADOW.equals(call.stage) || SHADOW_REWRITE.equals(call.stage)) ? invalid : defaultReply(call);
        startAndRun(id);
        assertEquals(1, captured(id, SHADOW_REWRITE).size(), "one rewrite, then pause");
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        assertNull(records.selectOne(id, CARD_ANSWER, target));
        assertNull(records.selectOne(id, "RESULT", 0L));
        verify(workflow).markReviewedEvidenceBlocked(eq(id), contains("影子投票格式不合格"));
    }

    /** The rewrite wording tested on 17 malformed Sonnet answers (experiments/sonnet-rewrite-108). */
    private static final java.util.function.BinaryOperator<String> KEEP_AND_FIX = (previous, error) ->
            "\n\n【你的上一版作答】\n" + previous + "\n\n【上一版作答不合格】" + error
                    + "。请保留上一版的判断和数字，只按要求修正格式，重写完整的分节中文作答。";

    @Test
    void aMalformedBlindAnswerPausesAtThatMemberWithoutInventingAResult() throws Exception {
        long id = seededCrux();
        long valid = seats(id).get(2).getId();
        reply = call -> !Long.valueOf(valid).equals(call.memberId) && isBlind(call)
                ? "【结果题】我无法按规定作答" : defaultReply(call);
        startAndRun(id);
        assertEquals(1, captured(id, BLIND).size());
        assertEquals(1, captured(id, REWRITE).size());
        assertPausedOnBlindFormat(id, seats(id).get(0).getId(), "结果题");
        assertTrue(captured(id, SHADOW).isEmpty());
    }

    /** The sentence added to 【作答要求】 after 2026-12-07 experiment 2 (Sonnet format 10/10 with it, 0/13 without). */
    private static final String COPY_MARKERS =
            "下面带【】的标题和“字段名：”是程序读取用的标记，请逐字照抄，不要改写，也不要用 Markdown 标题或加粗代替。";

    @org.springframework.beans.factory.annotation.Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private void assertPausedOnBlindFormat(long id, long member, String errorToken) {
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        assertNull(records.selectOne(id, "ANSWER", member), "nothing stored, so a resume continues from the calls");
        assertNull(records.selectOne(id, "RESULT", 0L));
        String name = members.selectById(member).getMemberName();
        verify(workflow).markReviewedEvidenceBlocked(eq(id),
                argThat(reason -> reason.contains("「" + name + "」盲答") && reason.contains(errorToken)));
    }

    /** Seat 乙's two replies in meeting 110: headings written as Markdown, the rewrite fixing only 【结果题】. */
    private static String markdownReply(boolean outcomeTagFixed) {
        String raw = raw();
        String outcomeLine = raw.substring(0, raw.indexOf('\n'));
        String reason = raw.substring(raw.indexOf("理由：") + 3, raw.indexOf("\n", raw.indexOf("理由：")));
        String drivers = raw.substring(raw.indexOf("【驱动 1】"));
        String head = outcomeTagFixed ? outcomeLine
                : "## 结果题概率\n\n" + outcomeLine.substring("【结果题】".length());
        return head + "\n\n## 理由\n\n" + reason + "\n\n## 驱动\n\n" + drivers;
    }

    private static List<Call> ofMember(List<Call> calls, long member) {
        return calls.stream().filter(c -> Long.valueOf(member).equals(c.memberId)).collect(Collectors.toList());
    }

    private Set<String> cruxFactIds(long id, long member) {
        Set<String> ids = new java.util.LinkedHashSet<>();
        for (Object raw : JSON.parseArray(records.selectOne(id, "CRUX_FACTS", member).getPayload())) {
            ids.add(((JSONObject) raw).getString("id"));
        }
        return ids;
    }

    @Test
    void researchAndBlindPromptsHideSubquestionsOtherViewsAndPrivateFacts() throws Exception {
        long id = seededCrux();
        List<AiMeetingMember> seats = seats(id);
        seedPrivateResearch(id, seats.get(0).getId(), "F-900", "甲私有事实：黄金库存正在调整");
        reply = call -> isBlind(call) ? raw().replace("【驱动 1】", "【驱动 1】私人主张-" + call.memberId + "：")
                : defaultReply(call);
        startAndRun(id);
        assertEquals(3, captured(id, BLIND).size());
        assertEquals(2, captured(id, "research_plan").size());
        for (Call call : calls) {
            if (!List.of(BLIND, "research_plan").contains(call.stage)) continue;
            for (String hidden : List.of("Q1", "Q2", "子问题", "影子专用", "影子增持", "影子流入")) {
                assertFalse(call.prompt.contains(hidden), call.stage + " leaks " + hidden);
            }
            for (String shown : List.of(card.getString("topic"), card.getString("horizon"),
                    outcome.getString("title"), "跌超31%", "跌10–31%", "±10%以内", "涨10–31%", "涨超31%",
                    "F-1", "3606.57")) assertTrue(call.prompt.contains(shown), call.stage + " lacks " + shown);
            for (AiMeetingMember other : seats) {
                assertFalse(call.prompt.contains("私人主张-" + other.getId()), "blind calls cannot see any answer");
            }
            if (!seats.get(0).getId().equals(call.memberId)) {
                assertFalse(call.prompt.contains("F-900"));
                assertFalse(call.prompt.contains("甲私有事实"));
            } else assertTrue(call.prompt.contains("F-900"));
            if (BLIND.equals(call.stage)) {
                assertFalse((call.system + call.prompt).contains("只输出 JSON"));
                for (String field : List.of("【结果题】", "【驱动", "依据：", "我的预测：",
                        "什么情况说明我错了：", "对结果题的影响：", "重要性：")) {
                    assertTrue(call.prompt.contains(field), "missing format instruction " + field);
                }
            }
        }
    }

    @Test
    void existingButInvisibleFactIsRejectedWhileItsOwnerMayCiteIt() throws Exception {
        long id = seededCrux();
        long owner = seats(id).get(0).getId();
        long outsider = seats(id).get(1).getId();
        seedPrivateResearch(id, owner, "F-900", "甲私有事实：黄金库存正在调整");
        String citesPrivate = raw().replaceFirst("依据：", "依据：F-900，");
        reply = call -> (Long.valueOf(owner).equals(call.memberId) || Long.valueOf(outsider).equals(call.memberId))
                && isBlind(call) ? citesPrivate : defaultReply(call);
        startAndRun(id);
        assertFalse(record(id, "ANSWER", owner).getBooleanValue("skipped"));
        assertTrue(record(id, "ANSWER", owner).getJSONArray("drivers").getJSONObject(0)
                .getJSONArray("factIds").contains("F-900"));
        assertPausedOnBlindFormat(id, outsider, "F-900");
        assertEquals(1, captured(id, REWRITE).size());
    }

    @Test
    void shadowVotesWaitForAllBlindAnswersStayPrivateAndCannotCreateDisputes() throws Exception {
        long id = seededCrux();
        List<AiMeetingMember> seats = seats(id);
        onCall = call -> {
            if (SHADOW.equals(call.stage)) {
                for (AiMeetingMember member : seats) assertNotNull(records.selectOne(id, "ANSWER", member.getId()));
                assertNull(records.selectOne(id, "RESULT", 0L), "finish only after all shadow votes");
            }
        };
        reply = call -> SHADOW.equals(call.stage)
                ? shadow(call.memberId).replace("【Q1】选 B", seats.get(0).getId().equals(call.memberId) ? "【Q1】选 A" : "【Q1】选 B")
                : defaultReply(call);
        startAndRun(id);
        assertEquals(3, captured(id, SHADOW).size());
        assertEquals(seats.stream().map(AiMeetingMember::getId).collect(Collectors.toSet()),
                captured(id, SHADOW).stream().map(c -> c.memberId).collect(Collectors.toSet()));
        for (Call call : captured(id, SHADOW)) {
            assertTrue(call.prompt.contains("Q1") && call.prompt.contains("Q2"));
            assertTrue(call.prompt.contains("影子专用：央行购金持续性"));
            assertTrue(call.prompt.contains("【Q1】"), "shadow vote must ask for sectioned Chinese");
            assertFalse((call.system + call.prompt).contains("只输出 JSON"));
            for (AiMeetingMember other : seats) {
                if (!other.getId().equals(call.memberId)) {
                    assertFalse(call.prompt.contains("影子理由甲-" + other.getId()));
                    assertFalse(call.prompt.contains("影子理由乙-" + other.getId()));
                }
            }
            JSONObject vote = record(id, CARD_ANSWER, call.memberId);
            JSONArray choices = vote.getJSONArray("answers");
            assertEquals(2, choices.size());
            JSONObject q1 = choices.stream().map(x -> (JSONObject) x)
                    .filter(x -> "Q1".equals(x.getString("questionId"))).findFirst().orElseThrow();
            assertEquals(seats.get(0).getId().equals(call.memberId) ? "A" : "B", q1.getString("optionId"));
            JSONObject q2 = choices.stream().map(x -> (JSONObject) x)
                    .filter(x -> "Q2".equals(x.getString("questionId"))).findFirst().orElseThrow();
            assertEquals("A", q2.getString("optionId"));
            assertTrue(vote.toJSONString().contains("影子理由甲-" + call.memberId));
            assertTrue(vote.toJSONString().contains("影子理由乙-" + call.memberId));
            assertEquals(1, record(id, "ANSWER", call.memberId).getJSONArray("answers").size());
        }
        JSONObject result = v2.view(id).getResult();
        assertNotNull(result);
        assertTrue(result.getJSONArray("conclusions").isEmpty());
        assertTrue(result.getJSONArray("disputes").isEmpty(), "2:1 shadow votes are not meeting disputes");
        assertEquals(3, result.getJSONArray("shadowVotes").size());
        for (Object raw : result.getJSONArray("shadowVotes")) {
            JSONObject vote = (JSONObject) raw;
            assertEquals(record(id, CARD_ANSWER, vote.getLongValue("memberId")), vote);
        }
        assertEquals(Set.of("research_plan", BLIND, SHADOW, "crux-peer-review"), calls.stream().map(c -> c.stage).collect(Collectors.toSet()));
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        assertStoredCalls(id);
    }

    @Test
    void nearIdenticalReplayFinishesWithoutCruxesAndKeepsPooledOutcomePageAndScoringContracts() throws Exception {
        long id = seededCrux();
        List<AiMeetingMember> seats = seats(id);
        reply = call -> {
            if (!isBlind(call)) return defaultReply(call);
            int index = seats.stream().map(AiMeetingMember::getId).collect(Collectors.toList()).indexOf(call.memberId);
            return resource("part1b/blind-M" + (index + 1) + "-attempt1.txt");
        };
        startAndRun(id);
        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        JSONObject view = apiView(id);
        JSONObject result = view.getJSONObject("result");
        assertNotNull(result);
        assertEquals(3, view.getJSONArray("answers").size());
        assertTrue(view.getJSONArray("crossExams").isEmpty());
        assertTrue(view.getJSONArray("finalAnswers").isEmpty());
        assertEquals(3, result.getIntValue("answeredCount"));
        assertEquals(0, result.getIntValue("skippedCount"));
        assertTrue(result.getJSONArray("conclusions").isEmpty());
        assertTrue(result.getJSONArray("disputes").isEmpty());
        JSONObject pooled = result.getJSONObject("outcome");
        assertEquals(3, pooled.getIntValue("total"));
        assertEquals("C", pooled.getString("aggregateMode"));
        assertTrue(pooled.getJSONArray("minority").isEmpty());
        double[][] expected = {{.0433, .04, .05}, {.2367, .23, .25}, {.39, .38, .40}, {.27, .26, .28}, {.06, .06, .06}};
        for (int i = 0; i < 5; i++) {
            JSONObject bin = pooled.getJSONArray("options").getJSONObject(i);
            assertEquals(String.valueOf((char) ('A' + i)), bin.getString("id"));
            assertEquals(expected[i][0], bin.getDoubleValue("mean"), 0.000001);
            assertEquals(expected[i][1], bin.getDoubleValue("min"), 0.000001);
            assertEquals(expected[i][2], bin.getDoubleValue("max"), 0.000001);
        }
        assertEquals(12, result.getJSONArray("drivers").size(), "flat result drivers retain ownership");
        for (AiMeetingMember member : seats) {
            for (Object raw : record(id, "ANSWER", member.getId()).getJSONArray("drivers")) {
                JSONObject driver = (JSONObject) raw;
                JSONObject saved = result.getJSONArray("drivers").stream().map(x -> (JSONObject) x)
                        .filter(x -> driver.getString("id").equals(x.getString("id"))).findFirst().orElseThrow();
                assertEquals(member.getId(), saved.getLong("memberId"));
                assertEquals(member.getMemberName(), saved.getString("memberName"));
                for (String key : driver.keySet()) assertEquals(driver.get(key), saved.get(key), key);
            }
        }
        assertEquals(3, result.getJSONArray("shadowVotes").size());
        assertNotNull(rooms.selectById(id).getFinalConclusion());
        assertTrue(rooms.selectById(id).getFinalConclusion().contains("±10%以内"));
        when(domain.observeOutcome(any(), any())).thenReturn(MeetingDomain.OutcomeObservation.due(130,
                "2026-12-01", new BigDecimal("3606.57"), "2027-06-01", new BigDecimal("3786.8985"),
                "本地价格夹具", "现货黄金美元/盎司"));
        JSONObject judged = new RoundtableV2OutcomeJudge(records, List.of(domain)).judge(id);
        assertEquals("JUDGED", judged.getString("status"));
        assertEquals("C", judged.getString("observedOptionId"));
        assertEquals(3, judged.getJSONArray("members").size());
        assertEquals(.0482, judged.getJSONObject("pooled").getDoubleValue("rps"), .000001);
        assertEquals(.5065, judged.getJSONObject("pooled").getDoubleValue("brier"), .000001);
        double[][] scores = {{.05, .5218}, {.0467, .491}, {.0479, .5074}};
        for (int i = 0; i < seats.size(); i++) {
            long memberId = seats.get(i).getId();
            JSONObject score = judged.getJSONArray("members").stream().map(x -> (JSONObject) x)
                    .filter(x -> memberId == x.getLongValue("memberId")).findFirst().orElseThrow();
            assertEquals(scores[i][0], score.getDoubleValue("rps"), .000001);
            assertEquals(scores[i][1], score.getDoubleValue("brier"), .000001);
        }
        assertEquals(Set.of("research_plan", BLIND, SHADOW, "crux-peer-review"), calls.stream().map(c -> c.stage).collect(Collectors.toSet()));
        assertStoredCalls(id);
    }

    private void assertRewriteChain(long id, long member, String firstRaw) {
        List<AiMeetingV2ModelCall> saved = v2.modelCalls(id, member, null);
        AiMeetingV2ModelCall first = saved.stream().filter(c -> BLIND.equals(c.getStage())).findFirst().orElseThrow();
        AiMeetingV2ModelCall second = saved.stream().filter(c -> REWRITE.equals(c.getStage())).findFirst().orElseThrow();
        assertEquals(firstRaw, first.getRawReply());
        assertEquals(first.getId(), second.getParentCallId());
        assertEquals(1, first.getAttempt());
        assertEquals(2, second.getAttempt());
        assertStoredCalls(id);
    }

    private void seedPrivateResearch(long id, long member, String factId, String statement) {
        JSONObject research = JSON.parseObject("{\"rounds\":[],\"facts\":[],\"visibleFactIds\":[]}");
        research.put("memberId", member);
        research.put("memberName", members.selectById(member).getMemberName());
        JSONObject fact = new JSONObject(true);
        fact.put("id", factId);
        fact.put("tier", "F");
        fact.put("statement", statement);
        research.getJSONArray("facts").add(fact);
        research.getJSONArray("visibleFactIds").add(factId);
        store(id, "RESEARCH", member, research);
    }

    private static boolean isFirstBlind(Call call) {
        return BLIND.equals(call.stage) || "divergence".equals(call.stage);
    }

    private static boolean isBlind(Call call) {
        return isFirstBlind(call) || REWRITE.equals(call.stage) || "divergence_rewrite".equals(call.stage);
    }

    private static String raw() { return resource("part1b/blind-M1-attempt1.txt"); }

    private static String validVariation(String variation) {
        String raw = raw();
        switch (variation) {
            case "preamble": return "我先说明预测范围，以下是我的独立判断。\n\n" + raw;
            case "three-drivers": return raw.substring(0, raw.indexOf("【驱动 4】"));
            case "five-drivers": return raw + "\n\n" + raw.substring(raw.indexOf("【驱动 4】")).replace("【驱动 4】", "【驱动 5】");
            case "sum-99": return raw.replace("跌超31%：5%", "跌超31%：4%");
            case "sum-101": return raw.replace("跌超31%：5%", "跌超31%：6%");
            case "ascii-colon": return raw.replace('：', ':');
            default: throw new AssertionError(variation);
        }
    }

    private static String invalidReply(String defect) {
        String raw = raw();
        switch (defect) {
            case "no-outcome": return raw.substring(raw.indexOf("【驱动 1】"));
            case "duplicate-outcome": return raw.substring(0, raw.indexOf("【驱动 1】")) + raw;
            case "missing-bin": return raw.replace("跌超31%：5%", "");
            case "sum-low": return raw.replace("跌超31%：5%", "跌超31%：3.9%");
            case "sum-high": return raw.replace("跌超31%：5%", "跌超31%：6.1%");
            case "negative": return raw.replace("跌超31%：5%", "跌超31%：-5%").replace("涨超31%：6%", "涨超31%：16%");
            case "over-100": return raw.replace("跌超31%：5%", "跌超31%：105%").replace("涨超31%：6%", "涨超31%：-94%");
            case "no-reason": return raw.replaceFirst("(?m)^理由：[^\\n]*\\n", "");
            case "two-drivers": return raw.substring(0, raw.indexOf("【驱动 3】"));
            case "six-drivers": return validVariation("five-drivers") + "\n\n"
                    + raw.substring(raw.indexOf("【驱动 4】")).replace("【驱动 4】", "【驱动 6】");
            case "no-claim": return raw.replaceFirst("【驱动 1】[^\\n]*", "【驱动 1】");
            case "duplicate-driver": return raw.replace("【驱动 2】", "【驱动 1】");
            case "importance-zero": return raw.replaceFirst("重要性：5", "重要性：0");
            case "importance-six": return raw.replaceFirst("重要性：5", "重要性：6");
            case "importance-fraction": return raw.replaceFirst("重要性：5", "重要性：2.5");
            case "no-fact-id": return raw.replaceFirst("(?m)^依据：[^\\n]*", "依据：我凭个人经验作出判断。");
            case "unknown-fact": return raw.replaceFirst("依据：", "依据：F-99999，");
            case "unknown-fact-in-prediction": return raw.replaceFirst("我的预测：", "我的预测：F-99999，");
            case "unknown-fact-in-outcome": return raw.replaceFirst("理由：", "理由：F-99999，");
            default: throw new AssertionError(defect);
        }
    }
}
