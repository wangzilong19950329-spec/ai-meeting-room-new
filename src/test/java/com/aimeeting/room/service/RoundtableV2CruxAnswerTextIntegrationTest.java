package com.aimeeting.room.service;

import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

class RoundtableV2CruxAnswerTextIntegrationTest extends CruxSlice1Fixture {
    @Test
    void storedDriversKeepEveryBasisBesideExistingFieldsAndOutcomeReason() throws Exception {
        long id = seededCrux();
        reply = call -> BLIND.equals(call.stage)
                ? CruxSlice2aTextFixture.reply("议员" + call.memberId) : defaultReply(call);

        startAndRun(id);

        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        assertEquals(3, captured(id, BLIND).size());
        assertTrue(captured(id, REWRITE).isEmpty());
        JSONObject view = apiView(id);
        for (AiMeetingMember member : seats(id)) {
            String author = "议员" + member.getId();
            JSONObject saved = record(id, "ANSWER", member.getId());
            assertFalse(saved.getBooleanValue("skipped"));
            assertEquals(CruxSlice2aTextFixture.reason(author), saved.getJSONArray("answers")
                    .getJSONObject(0).getJSONArray("reasons").getJSONObject(0).getString("text"));
            assertBases(saved, author, "\n");
            assertJsonEquals(saved, memberAnswer(view.getJSONArray("answers"), member.getId()), "API answer");
            for (Object raw : saved.getJSONArray("drivers")) {
                JSONObject driver = (JSONObject) raw;
                JSONObject resultDriver = view.getJSONObject("result").getJSONArray("drivers").stream()
                        .map(item -> (JSONObject) item)
                        .filter(item -> driver.getString("id").equals(item.getString("id"))).findFirst().orElseThrow();
                assertEquals(member.getId(), resultDriver.getLong("memberId"));
                for (String key : driver.keySet()) assertJsonEquals(driver.get(key), resultDriver.get(key), key);
            }
        }
    }

    @Test
    void acceptedRawTextSurvivesStorageAndColdViewWithoutModelCallHistory() throws Exception {
        long id = seededCrux();
        reply = call -> BLIND.equals(call.stage)
                ? CruxSlice2aTextFixture.reply("议员" + call.memberId).replace("\n", "\r\n") : defaultReply(call);
        startAndRun(id);
        assertEquals(3, captured(id, BLIND).size());
        assertTrue(captured(id, REWRITE).isEmpty());
        assertStoredCalls(id);
        context.getBean(RoundtableV2ModelCallService.class).deleteByMeetingId(id);
        RoundtableV2Service fresh = freshService();
        assertTrue(fresh.modelCalls(id, null, null).isEmpty());
        JSONArray coldAnswers = fresh.view(id).getAnswers();
        JSONArray apiAnswers = apiView(id).getJSONArray("answers");

        for (Call call : captured(id, BLIND)) {
            JSONObject saved = record(id, "ANSWER", call.memberId);
            assertAll(
                    () -> assertEquals(call.raw, saved.getString("rawText"), "persisted ANSWER"),
                    () -> assertEquals(call.raw, memberAnswer(coldAnswers, call.memberId).getString("rawText"), "cold view"),
                    () -> assertEquals(call.raw, memberAnswer(apiAnswers, call.memberId).getString("rawText"), "API view"));
        }
    }

    @Test
    void rewriteStoresAcceptedRawTextAndBasisInsteadOfRejectedReply() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String rejected = CruxSlice2aTextFixture.reply("首轮未采纳").replace("重要性：3\n", "");
        String accepted = CruxSlice2aTextFixture.reply("重写已采纳").replace("\n", "\r\n");
        reply = call -> {
            if (Long.valueOf(target).equals(call.memberId)) {
                if (BLIND.equals(call.stage)) return rejected;
                if (REWRITE.equals(call.stage)) return accepted;
            }
            return defaultReply(call);
        };

        startAndRun(id);

        assertEquals(1, captured(id, REWRITE).size());
        assertStoredCalls(id);
        JSONObject saved = record(id, "ANSWER", target);
        assertFalse(saved.getBooleanValue("skipped"));
        assertEquals("驱动 1 缺少重要性；驱动 1 重要性必须为 1–5 的整数；" + SectionedChineseAnswerParser.UNREAD_INTRO
                + "\n这是首轮未采纳的完整回复，包含开场说明。\n", saved.getString("rewriteReason"),
                "the defects and the opening line the parser did not read");
        assertEquals(CruxSlice2aTextFixture.reason("重写已采纳").replace("\n", "\r\n"), saved.getJSONArray("answers")
                .getJSONObject(0).getJSONArray("reasons").getJSONObject(0).getString("text"));
        JSONObject shown = memberAnswer(apiView(id).getJSONArray("answers"), target);
        assertAll(
                () -> assertEquals(accepted, saved.getString("rawText"), "accepted rewrite, including surrounding whitespace"),
                () -> assertEquals(accepted, shown.getString("rawText"), "API returns the accepted rewrite"),
                () -> assertBases(saved, "重写已采纳", "\r\n"));
    }

    @Test
    void invalidRewritePausesWithoutPublishingEitherReply() throws Exception {
        long id = seededCrux();
        long target = seats(id).get(0).getId();
        String first = CruxSlice2aTextFixture.reply("首轮无效").replace("重要性：3\n", "");
        String second = CruxSlice2aTextFixture.reply("重写仍无效").replace("重要性：3\n", "");
        reply = call -> {
            if (Long.valueOf(target).equals(call.memberId)) {
                if (BLIND.equals(call.stage)) return first;
                if (REWRITE.equals(call.stage)) return second;
            }
            return defaultReply(call);
        };

        startAndRun(id);

        assertNull(records.selectOne(id, "ANSWER", target), "neither failed attempt is an accepted reply");
        assertNull(records.selectOne(id, "RESULT", 0L));
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        verify(workflow).markReviewedEvidenceBlocked(eq(id), contains("缺少重要性"));
        assertEquals(1, captured(id, REWRITE).size());
        assertEquals(first, v2.modelCalls(id, target, BLIND).get(0).getRawReply(), "kept for the resume");
        assertEquals(second, v2.modelCalls(id, target, REWRITE).get(0).getRawReply(), "kept for the resume");
    }

    @Test
    void oldAnswersResumeAndViewWithMissingBasisReportedAbsentNotInvented() throws Exception {
        long id = seededCrux();
        JSONArray oldAnswers = object("completed-view.json").getJSONArray("answers");
        List<AiMeetingMember> seats = seats(id);
        for (int i = 0; i < seats.size(); i++) {
            AiMeetingMember member = seats.get(i);
            JSONObject old = oldAnswers.getJSONObject(i);
            old.put("memberId", member.getId());
            old.put("memberName", member.getMemberName());
            for (int d = 0; d < old.getJSONArray("drivers").size(); d++) {
                old.getJSONArray("drivers").getJSONObject(d).put("id", member.getId() + "-D" + (d + 1));
            }
            store(id, "ANSWER", member.getId(), old);
        }
        assertTrue(v2.modelCalls(id, null, null).isEmpty());
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        assertEquals(1, jobs.size());
        jobs.removeFirst();
        RoundtableV2Service fresh = freshService();

        assertDoesNotThrow(() -> fresh.run(id, rooms.selectById(id).getRunEpoch()));

        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        assertTrue(captured(id, BLIND).isEmpty());
        assertTrue(captured(id, REWRITE).isEmpty());
        assertEquals(3, captured(id, SHADOW).size());
        JSONArray loaded = fresh.view(id).getAnswers();
        JSONObject view = apiView(id);
        assertEquals(3, loaded.size());
        assertEquals(3, view.getJSONObject("result").getJSONObject("outcome").getIntValue("total"));
        for (Object raw : oldAnswers) {
            JSONObject old = (JSONObject) raw;
            long member = old.getLongValue("memberId");
            assertJsonEquals(old, record(id, "ANSWER", member), "resume preserves the old payload");
            for (JSONObject answer : List.of(memberAnswer(loaded, member), memberAnswer(view.getJSONArray("answers"), member))) {
                assertJsonEquals(old, answer, "loaded answer");
                assertFalse(answer.containsKey("rawText"));
                assertNull(answer.getString("rawText"));
                for (Object driver : answer.getJSONArray("drivers")) assertBasisAbsent((JSONObject) driver);
            }
        }
        for (Object driver : view.getJSONObject("result").getJSONArray("drivers")) assertBasisAbsent((JSONObject) driver);
    }

    @ParameterizedTest(name = "unchanged CARD answer payload: {0}")
    @NullSource
    @ValueSource(strings = "CARD")
    void cardAnswersKeepTheirExistingStoredAndViewedPayload(String mode) throws Exception {
        long id = create(mode);
        seedInputs(id, JSON.parseArray("[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"公开资料支持判断\"}]"));

        startAndRun(id);

        assertEquals(MeetingStatusEnum.CONCLUDED.getCode(), rooms.selectById(id).getStatus());
        assertEquals(3, captured(id, "divergence").size());
        assertTrue(captured(id, BLIND).isEmpty());
        assertTrue(captured(id, REWRITE).isEmpty());
        assertTrue(captured(id, SHADOW).isEmpty());
        JSONArray shown = apiView(id).getJSONArray("answers");
        for (AiMeetingMember member : seats(id)) {
            JSONObject expected = JSON.parseObject(legacyAnswer());
            expected.put("memberId", member.getId());
            expected.put("memberName", member.getMemberName());
            expected.put("skipped", false);
            assertJsonEquals(expected, record(id, "ANSWER", member.getId()), "stored CARD answer");
            assertJsonEquals(expected, memberAnswer(shown, member.getId()), "viewed CARD answer");
        }
    }

    private static void assertJsonEquals(Object expected, Object actual, String message) {
        assertEquals(JSON.parse(JSON.toJSONString(expected)), JSON.parse(JSON.toJSONString(actual)), message);
    }

    private static void assertBases(JSONObject answer, String author, String newline) {
        JSONArray drivers = answer.getJSONArray("drivers");
        assertNotNull(drivers);
        assertEquals(3, drivers.size());
        for (int i = 0; i < drivers.size(); i++) {
            assertEquals(CruxSlice2aTextFixture.bases(author).get(i).replace("\n", newline),
                    drivers.getJSONObject(i).getString("basis"), "driver " + (i + 1));
        }
    }

    private static void assertBasisAbsent(JSONObject driver) {
        assertFalse(driver.containsKey("basis"), "citations and claims cannot reconstruct missing reasoning");
        assertNull(driver.getString("basis"), "missing basis must remain absent");
    }

    private static JSONObject memberAnswer(JSONArray answers, long member) {
        return answers.stream().map(item -> (JSONObject) item)
                .filter(answer -> answer.getLongValue("memberId") == member).findFirst().orElseThrow();
    }
}
