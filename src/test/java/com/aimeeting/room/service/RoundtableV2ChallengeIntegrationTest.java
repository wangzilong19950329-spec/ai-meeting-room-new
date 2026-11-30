package com.aimeeting.room.service;

import com.aimeeting.room.common.ApiResponse;
import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.controller.MeetingController;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingRoom;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Challenges use real H2 records and service lifecycles; model and source I/O stay mocked. */
@SpringBootTest(classes = RoundtableV2ChallengeIntegrationTest.PersistenceOnly.class,
        properties = "spring.main.web-application-type=none")
@ActiveProfiles("smoketest")
class RoundtableV2ChallengeIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    static class PersistenceOnly { }

    private static final long EPOCH = 4L;
    private static final String AS_OF = "2026-10-01";
    private static final String REASON = "这里把框架协议当成了已签订单，请回原文核对";
    private static final String QUOTE = "已签订单足以支撑需求走强";
    private static final String REPLY = "修正：框架协议不能代表已签订单，依据 F-1 保留谨慎判断。";
    private final long meetingId = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
    @Autowired private ApplicationContext persistence;
    @Autowired private AiMeetingV2RecordMapper records;
    private final List<Fixture> fixtures = new ArrayList<>();
    private final AiMeetingRoom room = new AiMeetingRoom();
    private final List<AiMeetingMember> seats = new ArrayList<>();
    private final List<Call> calls = new ArrayList<>();
    private final CodexSourceVerifier verifier = mock(CodexSourceVerifier.class);
    private final MeetingOrchestratorService model = mock(MeetingOrchestratorService.class);
    private Consumer<Call> onCall = call -> { };
    private final ArrayDeque<String> humanReplies = new ArrayDeque<>();

    @BeforeEach
    void seedMeeting() {
        room.setId(meetingId);
        room.setTitle("订单与需求");
        room.setRunEpoch(EPOCH);
        room.setStatus(MeetingStatusEnum.PAUSED.getCode());
        room.setCurrentRound(0);
        for (int i = 0; i < 3; i++) {
            AiMeetingMember seat = new AiMeetingMember();
            seat.setId(21L + i);
            seat.setMeetingId(meetingId);
            seat.setMemberName(List.of("甲", "乙", "丙").get(i));
            seat.setPersona("依据事实研判");
            seat.setModelType("test-model");
            seats.add(seat);
        }
        store("ISSUE_CARD", 0L, JSON.parseObject("{\"topic\":\"订单与需求\",\"asOf\":\"" + AS_OF
                + "\",\"subQuestions\":[{\"id\":\"Q1\",\"title\":\"需求\",\"options\":["
                + "{\"id\":\"A\",\"label\":\"偏强\"},{\"id\":\"B\",\"label\":\"偏弱\"}]}],\"evidenceQuestions\":[]}"));
        store("FACT_BASE", 0L, JSON.parseArray("[{\"id\":\"F-1\",\"tier\":\"F\",\"question\":\"营收\","
                + "\"statement\":\"营收100亿元\",\"source\":\"https://example.org/revenue\"},"
                + "{\"id\":\"L-1\",\"tier\":\"L\",\"question\":\"订单\",\"statement\":\"已签订单80亿元\","
                + "\"source\":\"https://example.org/orders\",\"limitation\":\"待回原文核对\"}]"));
        when(model.resolveMeetingModelType(meetingId)).thenReturn("test-model");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class))).thenAnswer(invocation -> {
            MeetingCallContext.Frame frame = MeetingCallContext.current();
            Call call = new Call(frame.stage, frame.memberId, invocation.getArgument(2));
            calls.add(call);
            onCall.accept(call);
            switch (frame.stage.replace("_rewrite", "")) {
                case MeetingCallContext.RESEARCH_PLAN: return "{\"questions\":[]}";
                case MeetingCallContext.DIVERGENCE:
                case MeetingCallContext.REESTIMATE: return answer().toJSONString();
                case MeetingCallContext.HUMAN_REPLY: return humanReplies.isEmpty() ? REPLY : humanReplies.removeFirst();
                case MeetingCallContext.RED_TEAM: return "若需求转弱，原判断失效。";
                case MeetingCallContext.SOURCE_APPEAL: return "{\"appeals\":[]}";
                default: throw new AssertionError("Unexpected model stage: " + frame.stage);
            }
        });
        when(verifier.check(anyString(), any(JSONObject.class))).thenAnswer(invocation ->
                verdict(invocation.<JSONObject>getArgument(1).getString("id"), "VERIFIED"));
        when(verifier.recheck(anyString(), any(JSONObject.class), any(JSONObject.class), anyString()))
                .thenReturn(verdict("L-1", "CONTRADICTED"));
    }

    @AfterEach
    void cleanup() {
        for (Fixture fixture : fixtures) fixture.context.close();
        records.deleteByMeetingId(meetingId);
    }

    @Test
    void pausedFactChallengeReturnsQueuedThenRechecksOnceAndUpdatesView() {
        JSONObject previous = priorCheck();
        Fixture f = new Fixture(true);
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        assertEquals("QUEUED", queued.getString("status"));
        assertEquals("QUEUED", intervention(f, queued).getString("status"));
        assertNotNull(queued.getJSONObject("submittedAtBoundary"), "the submission keeps its live-event position");
        assertEquals("base", queued.getJSONObject("submittedAtBoundary").getString("phase"));
        verifyNoInteractions(verifier);
        assertTrue(f.background.pending() > 0, "the request must enqueue a background check");

        f.background.runAll();

        JSONObject applied = intervention(f, queued);
        assertApplied(applied, "CONTRADICTED");
        verify(verifier, times(1)).recheck(eq(AS_OF), argThat(x -> "L-1".equals(x.getString("id"))), eq(previous), eq(REASON));
        verify(verifier, never()).check(anyString(), any(JSONObject.class));
        JSONObject fact = fact(f, "L-1");
        assertEquals("CONTRADICTED", fact.getJSONObject("sourceCheck").getString("status"));
        assertTrue(fact.getJSONObject("sourceCheck").getBooleanValue("userChallenge"));
        assertEquals(REASON, fact.getJSONObject("sourceCheck").getString("challengeReason"));
        assertEquals("已签订单80亿元", fact.getString("statement"), "the rejected claim stays visible");
        assertEquals("F", fact(f, "L-1R").getString("tier"));
        assertEquals("框架协议60亿元，尚未签约", fact(f, "L-1R").getString("statement"));
        f.service.view(meetingId);
        f.service.run(meetingId, EPOCH);
        f.background.runAll();
        verifyNoMoreInteractions(verifier);
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), room.getStatus());
    }

    @Test
    void uncheckedFactUsesCheckAndPromotesTheFactByTheStageCheckRules() {
        Fixture f = new Fixture(true);
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        verifyNoInteractions(verifier);
        f.background.runAll();
        assertApplied(intervention(f, queued), "VERIFIED");
        verify(verifier, times(1)).check(eq(AS_OF), argThat(x -> "L-1".equals(x.getString("id"))));
        verify(verifier, never()).recheck(anyString(), any(JSONObject.class), any(JSONObject.class), anyString());
        assertEquals("F", fact(f, "L-1").getString("tier"));
        assertEquals("https://example.org/original", fact(f, "L-1").getString("source"));
        assertFalse(fact(f, "L-1").containsKey("limitation"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"singleModel", "heldForReview"})
    void verifiedChallengeKeepsRestrictedFactsAtTheirOriginalTier(String restriction) {
        AiMeetingV2Record base = records.selectOne(meetingId, "FACT_BASE", 0L);
        JSONArray facts = JSON.parseArray(base.getPayload());
        facts.getJSONObject(1).put(restriction, true);
        records.updatePayload(base.getId(), facts.toJSONString());
        Fixture f = new Fixture(true);
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        f.background.runAll();
        assertApplied(intervention(f, queued), "VERIFIED");
        assertEquals("L", fact(f, "L-1").getString("tier"));
        assertTrue(fact(f, "L-1").getBooleanValue(restriction));
        assertEquals("待回原文核对", fact(f, "L-1").getString("limitation"));
    }

    @Test
    void aLaterChallengeUsesTheNewestVerdictAndRemovesTheSupersededCorrection() {
        priorCheck();
        when(verifier.recheck(anyString(), any(JSONObject.class), any(JSONObject.class), anyString()))
                .thenReturn(verdict("L-1", "CONTRADICTED"), verdict("L-1", "VERIFIED"));
        Fixture f = new Fixture(true);
        JSONObject first = f.submit(factChallenge("L-1", REASON));
        f.background.runAll();
        assertApplied(intervention(f, first), "CONTRADICTED");
        JSONObject second = f.submit(factChallenge("L-1", REASON));
        assertNotEquals(first.getString("kind"), second.getString("kind"));
        f.background.runAll();
        assertApplied(intervention(f, second), "VERIFIED");
        assertApplied(intervention(f, first), "CONTRADICTED");
        assertEquals("VERIFIED", fact(f, "L-1").getJSONObject("sourceCheck").getString("status"));
        assertEquals("F", fact(f, "L-1").getString("tier"));
        assertTrue(f.service.view(meetingId).getFacts().stream().map(JSONObject.class::cast)
                .noneMatch(item -> "L-1R".equals(item.getString("id"))));
        verify(verifier, times(1)).recheck(eq(AS_OF), any(JSONObject.class),
                argThat(check -> "CONTRADICTED".equals(check.getString("status"))), eq(REASON));
        verify(verifier, times(2)).recheck(anyString(), any(JSONObject.class), any(JSONObject.class), eq(REASON));
    }

    @Test
    void runningMembersSeeTheChallengeVerdictInEverySubsequentPrompt() {
        priorCheck();
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        Fixture f = new Fixture(true);
        List<Call> afterVerdict = new ArrayList<>();
        onCall = call -> {
            if (calls.size() == 1) {
                JSONObject queued = f.submit(factChallenge("L-1", REASON));
                f.background.runAll();
                assertApplied(intervention(f, queued), "CONTRADICTED");
            } else if (call.memberId != null) {
                afterVerdict.add(call);
            }
        };
        f.service.run(meetingId, EPOCH);
        assertTrue(afterVerdict.stream().anyMatch(c -> c.stage.equals(MeetingCallContext.REESTIMATE)), "run reaches re-estimation");
        for (Call call : afterVerdict) {
            assertTrue(call.prompt.contains("L-1"), call.stage);
            assertTrue(call.prompt.contains("你质疑后原文复核"), call.stage + ": " + call.prompt);
            assertTrue(call.prompt.contains(REASON), call.stage);
            assertTrue(call.prompt.contains("框架协议不是已签订单"), call.stage);
        }
        verify(verifier, times(1)).recheck(anyString(), any(JSONObject.class), any(JSONObject.class), eq(REASON));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailableCheckPreservesTheFactAndSaysItWasNotChecked(boolean checkedBefore) {
        if (checkedBefore) priorCheck();
        when(verifier.check(anyString(), any(JSONObject.class))).thenReturn(verdict("L-1", "UNAVAILABLE"));
        when(verifier.recheck(anyString(), any(JSONObject.class), any(JSONObject.class), anyString()))
                .thenReturn(verdict("L-1", "UNAVAILABLE"));
        Fixture f = new Fixture(true);
        JSONObject before = fact(f, "L-1");
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        f.background.runAll();
        JSONObject applied = intervention(f, queued);
        assertApplied(applied, "UNAVAILABLE");
        assertTrue(applied.getString("note").matches(".*(?:未能|没能|未进行|没有).*核[对验查].*"), applied.toJSONString());
        for (String key : List.of("tier", "statement", "source", "limitation")) assertEquals(before.get(key), fact(f, "L-1").get(key), key);
    }

    @Test
    void missingVerifierStillStoresAnUnavailableChallenge() {
        Fixture f = new Fixture(false);
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        f.background.runAll();
        JSONObject applied = intervention(f, queued);
        assertApplied(applied, "UNAVAILABLE");
        assertTrue(applied.getString("note").contains("未配置") || applied.getString("note").contains("没有配置"), applied.toJSONString());
        assertEquals("L", fact(f, "L-1").getString("tier"));
        assertEquals("已签订单80亿元", fact(f, "L-1").getString("statement"));
        verifyNoInteractions(verifier);
    }

    @Test
    void thrownVerifierCallEndsFailedWithoutRetryingOrChangingTheFact() {
        priorCheck();
        when(verifier.recheck(anyString(), any(JSONObject.class), any(JSONObject.class), anyString()))
                .thenThrow(new IllegalStateException("测试核对失败"));
        Fixture f = new Fixture(true);
        JSONObject before = fact(f, "L-1");
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        f.background.runAll();
        JSONObject failed = intervention(f, queued);
        assertEquals("FAILED", failed.getString("status"));
        assertEquals(REASON, failed.getString("content"));
        assertNotNull(failed.getString("appliedAt"));
        assertTrue(failed.getString("note").contains("失败"));
        assertEquals(before, fact(f, "L-1"));
        Fixture restarted = new Fixture(true);
        restarted.background.runAll();
        verify(verifier, times(1)).recheck(anyString(), any(JSONObject.class), any(JSONObject.class), eq(REASON));
    }

    @Test
    void unknownFactIsRefusedWithAChineseFactMessageAndNothingIsQueued() {
        Fixture f = new Fixture(true);
        ApiResponse<JSONObject> response = f.controller.interveneRoundtableV2(meetingId, factChallenge("L-999", REASON));
        assertNotEquals(200, response.getCode());
        assertTrue(response.getMsg().contains("事实") && response.getMsg().contains("不存在"), response.getMsg());
        assertTrue(f.service.view(meetingId).getInterventions().isEmpty());
        f.background.runAll();
        verifyNoInteractions(verifier);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  \n\t"})
    void emptyFactChallengeReasonIsRefusedWithoutWritingARecord(String reason) {
        Fixture f = new Fixture(true);
        ApiResponse<JSONObject> response = f.controller.interveneRoundtableV2(meetingId, factChallenge("L-1", reason));
        assertNotEquals(200, response.getCode());
        assertTrue(response.getMsg().matches(".*(?:理由|内容).*不能为空.*"), response.getMsg());
        assertTrue(f.service.view(meetingId).getInterventions().isEmpty());
        f.background.runAll();
        verifyNoInteractions(verifier);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 7})
    void factChallengesAlsoWorkAfterMeetingEnd(int status) {
        room.setStatus(status);
        Fixture f = new Fixture(true);
        JSONObject queued = f.submit(factChallenge("L-1", REASON));
        f.background.runAll();
        assertApplied(intervention(f, queued), "VERIFIED");
        assertEquals(status, room.getStatus());
    }

    @Test
    void queuedChallengeIsRecoveredOnNewServiceStartupOnlyOnce() {
        priorCheck();
        JSONObject queued = factChallenge("L-1", REASON);
        queued.put("kind", "HUMAN_recover");
        queued.put("status", "QUEUED");
        queued.put("createdAt", "2026-10-01T01:00:00Z");
        store(queued.getString("kind"), 0L, queued);
        Fixture first = new Fixture(true);
        assertTrue(first.background.pending() > 0, "startup must recover persisted QUEUED challenges even while paused");
        first.background.runAll();
        assertApplied(intervention(first, queued), "CONTRADICTED");
        first.context.close();

        Fixture restarted = new Fixture(true);
        restarted.service.view(meetingId);
        restarted.service.run(meetingId, EPOCH);
        restarted.background.runAll();
        assertApplied(intervention(restarted, queued), "CONTRADICTED");
        assertEquals(1, restarted.service.view(meetingId).getInterventions().size());
        verify(verifier, times(1)).recheck(anyString(), any(JSONObject.class), any(JSONObject.class), eq(REASON));
        verify(verifier, never()).check(anyString(), any(JSONObject.class));
    }

    @Test
    void existingAskExercisesTheSameFixtureThroughEveryReestimate() {
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        store("ANSWER", 21L, memberAnswer());
        Fixture f = new Fixture(false);
        JSONObject request = reasonChallenge();
        request.put("type", "ASK");
        request.remove("target");
        JSONObject queued = f.submit(request);
        f.service.run(meetingId, EPOCH);
        assertEquals("APPLIED", intervention(f, queued).getString("status"));
        assertEquals(REPLY, intervention(f, queued).getString("reply"));
        assertEquals(1, callsAt(MeetingCallContext.HUMAN_REPLY).size());
        assertEquals(3, callsAt(MeetingCallContext.REESTIMATE).size());
        for (Call call : callsAt(MeetingCallContext.REESTIMATE)) assertTrue(call.prompt.contains(REPLY));
    }

    @Test
    void reasonChallengeWaitsForEveryBlindAnswerThenRepliesOnceAndReachesEveryReestimate() {
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        store("ANSWER", 21L, memberAnswer());
        Fixture f = new Fixture(false);
        JSONObject queued = f.submit(reasonChallenge());
        assertNotNull(queued.getJSONObject("submittedAtBoundary"), "the submission keeps its live-event position");
        assertEquals("blind", queued.getJSONObject("submittedAtBoundary").getString("phase"));
        assertEquals(21L, queued.getJSONObject("submittedAtBoundary").getLong("memberId"));
        f.background.runAll();
        assertEquals("QUEUED", intervention(f, queued).getString("status"));
        assertTrue(calls.isEmpty(), "reason challenges cannot run in the fact-check executor");
        onCall = call -> {
            if (call.stage.equals(MeetingCallContext.DIVERGENCE)) {
                assertEquals("QUEUED", intervention(f, queued).getString("status"));
                assertTrue(calls.stream().noneMatch(c -> c.stage.equals(MeetingCallContext.HUMAN_REPLY)));
                assertFalse(call.prompt.contains(REASON), "the challenge must not leak into blind answers");
            }
            if (call.stage.equals(MeetingCallContext.HUMAN_REPLY)) {
                assertEquals(3, f.service.view(meetingId).getAnswers().size());
            }
        };
        f.service.run(meetingId, EPOCH);
        JSONObject applied = intervention(f, queued);
        assertEquals("APPLIED", applied.getString("status"));
        assertEquals(reasonChallenge().getJSONObject("target"), applied.getJSONObject("target"));
        assertEquals(REPLY, applied.getString("reply"));
        assertEquals(List.of(21L, 22L, 23L), applied.getJSONObject("appliedAtBoundary")
                .getJSONArray("answeredMemberIds").toJavaList(Long.class));
        assertEquals("blind", applied.getJSONObject("appliedAtBoundary").getString("phase"));
        List<Call> replies = callsAt(MeetingCallContext.HUMAN_REPLY);
        assertEquals(1, replies.size());
        assertEquals(21L, replies.get(0).memberId);
        for (String text : List.of(QUOTE, REASON, "Q1", "承认、修正或反驳", "说明依据", "数字只能来自事实底稿")) {
            assertTrue(replies.get(0).prompt.contains(text), text);
        }
        assertEquals(3, callsAt(MeetingCallContext.REESTIMATE).size());
        for (Call call : callsAt(MeetingCallContext.REESTIMATE)) {
            assertTrue(call.prompt.contains(REASON) && call.prompt.contains(REPLY), call.prompt);
        }
        f.service.run(meetingId, EPOCH);
        assertEquals(1, callsAt(MeetingCallContext.HUMAN_REPLY).size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reasonReplyUsesTheAskRewriteGateAndNeverSharesUnsupportedNumbers(boolean validRewrite) {
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        store("ANSWER", 21L, memberAnswer());
        humanReplies.add("新增订单987654亿元，足以支持原判。");
        humanReplies.add(validRewrite ? REPLY : "新增订单987654亿元，仍然支持原判。");
        Fixture f = new Fixture(false);
        JSONObject queued = f.submit(reasonChallenge());
        f.service.run(meetingId, EPOCH);
        JSONObject applied = intervention(f, queued);
        assertEquals(1, callsAt(MeetingCallContext.HUMAN_REPLY).size());
        assertEquals(1, callsAt(MeetingCallContext.HUMAN_REPLY_REWRITE).size());
        assertTrue(callsAt(MeetingCallContext.HUMAN_REPLY_REWRITE).get(0).prompt.contains("上一版不合格"));
        if (validRewrite) assertEquals(REPLY, applied.getString("reply"));
        else {
            assertNull(applied.getString("reply"));
            assertTrue(applied.getString("note").contains("重写后仍不合格"));
        }
        assertEquals(3, callsAt(MeetingCallContext.REESTIMATE).size());
        for (Call call : callsAt(MeetingCallContext.REESTIMATE)) assertFalse(call.prompt.contains("987654"));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 7})
    void reasonChallengeIsRefusedAfterMeetingEnd(int status) {
        room.setStatus(status);
        Fixture f = new Fixture(false);
        ApiResponse<JSONObject> response = f.controller.interveneRoundtableV2(meetingId, reasonChallenge());
        assertNotEquals(200, response.getCode());
        assertTrue(response.getMsg().contains("已结束") || response.getMsg().contains("已取消"), response.getMsg());
        assertTrue(f.service.view(meetingId).getInterventions().isEmpty());
        assertTrue(calls.isEmpty());
    }

    private List<Call> callsAt(String stage) {
        List<Call> found = new ArrayList<>();
        for (Call call : calls) if (stage.equals(call.stage)) found.add(call);
        return found;
    }

    private JSONObject priorCheck() {
        JSONObject check = verdict("L-1", "VERIFIED");
        store("SOURCE_CHECK", 0L, Map.of("done", true, "appealsDone", true, "targets", List.of("L-1"), "checks", List.of(check)));
        return check;
    }

    private static JSONObject verdict(String id, String status) {
        JSONObject check = new JSONObject(true);
        check.put("factId", id);
        check.put("status", status);
        if ("UNAVAILABLE".equals(status)) check.put("reason", "SOURCE_FETCH_FAILED");
        else {
            check.put("statement", "CONTRADICTED".equals(status) ? "框架协议60亿元，尚未签约" : "已签订单80亿元");
            check.put("quote", check.getString("statement"));
            check.put("explanation", "CONTRADICTED".equals(status) ? "框架协议不是已签订单" : "原文支持订单说法");
            check.put("sourceUrl", "https://example.org/original");
            check.put("publishedAt", AS_OF);
        }
        return check;
    }

    // content remains the user's reason; target identifies the quoted stage and question.
    private static JSONObject factChallenge(String id, String reason) {
        return JSON.parseObject(JSON.toJSONString(Map.of("type", "CHALLENGE_FACT", "factId", id, "content", reason)));
    }

    private static JSONObject reasonChallenge() {
        JSONObject request = JSON.parseObject(JSON.toJSONString(Map.of("type", "CHALLENGE", "targetMemberId", 21L, "content", REASON)));
        request.put("target", new JSONObject(Map.of("stage", "blind", "questionId", "Q1", "quote", QUOTE)));
        return request;
    }

    private static JSONObject answer() {
        return JSON.parseObject("{\"answers\":[{\"questionId\":\"Q1\",\"optionId\":\"A\",\"reasons\":[{\"text\":\""
                + QUOTE + "\",\"factIds\":[\"F-1\"]}],\"falsifier\":\"若需求转弱则判断失效\"}]}");
    }

    private static JSONObject memberAnswer() {
        JSONObject answer = answer();
        answer.put("memberId", 21L);
        answer.put("memberName", "甲");
        answer.put("skipped", false);
        return answer;
    }

    private void store(String kind, Long memberId, Object payload) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(kind);
        record.setMemberId(memberId);
        record.setRunEpoch(EPOCH);
        record.setPayload(JSON.toJSONString(payload));
        records.insert(record);
    }

    private JSONObject fact(Fixture f, String id) {
        return f.service.view(meetingId).getFacts().stream().map(JSONObject.class::cast)
                .filter(item -> id.equals(item.getString("id"))).findFirst().orElseThrow(() -> new AssertionError("Missing fact " + id));
    }

    private JSONObject intervention(Fixture f, JSONObject queued) {
        return f.service.view(meetingId).getInterventions().stream().map(JSONObject.class::cast)
                .filter(item -> queued.getString("kind").equals(item.getString("kind"))).findFirst().orElseThrow();
    }

    private static void assertApplied(JSONObject applied, String verdict) {
        assertEquals("APPLIED", applied.getString("status"), applied.toJSONString());
        assertEquals(REASON, applied.getString("content"));
        assertNotNull(applied.getJSONObject("sourceCheck"), applied.toJSONString());
        assertEquals(verdict, applied.getJSONObject("sourceCheck").getString("status"));
        assertDoesNotThrow(() -> Instant.parse(applied.getString("createdAt")));
        assertDoesNotThrow(() -> Instant.parse(applied.getString("appliedAt")));
    }

    private static final class Call {
        final String stage;
        final Long memberId;
        final String prompt;
        Call(String stage, Long memberId, String prompt) {
            this.stage = stage;
            this.memberId = memberId;
            this.prompt = prompt;
        }
    }

    /** No threads or sleeps: submission and startup enqueue work, then the test advances it. */
    private static final class ManualExecutor implements Executor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable command) { tasks.addLast(command); }
        int pending() { return tasks.size(); }
        void runAll() {
            int count = 0;
            while (!tasks.isEmpty()) {
                assertTrue(++count < 100, "background work must terminate");
                tasks.removeFirst().run();
            }
        }
    }

    private final class Fixture {
        final ManualExecutor background = new ManualExecutor();
        final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        final RoundtableV2Service service;
        final MeetingController controller = new MeetingController();
        Fixture(boolean withVerifier) {
            AiMeetingRoomMapper rooms = mock(AiMeetingRoomMapper.class);
            AiMeetingMemberMapper members = mock(AiMeetingMemberMapper.class);
            when(rooms.selectById(meetingId)).thenReturn(room);
            when(members.selectByMeetingId(meetingId)).thenReturn(seats);
            for (AiMeetingMember seat : seats) when(members.selectById(seat.getId())).thenReturn(seat);
            when(rooms.updateStatusIfCurrentAndEpoch(eq(meetingId), anyInt(), eq(EPOCH), anyInt())).thenAnswer(invocation -> {
                room.setStatus(invocation.getArgument(3));
                return 1;
            });
            context.setParent(persistence);
            context.getBeanFactory().registerSingleton("aiMeetingRoomMapper", rooms);
            context.getBeanFactory().registerSingleton("aiMeetingMemberMapper", members);
            context.getBeanFactory().registerSingleton("meetingOrchestratorService", model);
            context.getBeanFactory().registerSingleton("reviewedEvidenceService", mock(MeetingReviewedEvidenceService.class));
            context.getBeanFactory().registerSingleton("reviewedSearchLedgerService", mock(MeetingReviewedSearchLedgerService.class));
            context.getBeanFactory().registerSingleton("reviewedFinalizationWriter", mock(MeetingReviewedFinalizationWriter.class));
            context.getBeanFactory().registerSingleton("workflowService", mock(MeetingWorkflowService.class));
            context.getBeanFactory().registerSingleton("aiModelProperties", new AiModelProperties());
            if (withVerifier) context.getBeanFactory().registerSingleton("sourceVerifier", verifier);
            // The async seam is a normal injected Executor, shared by submission and startup recovery.
            context.registerBean("challengeExecutor", Executor.class, () -> background);
            context.registerBean(RoundtableV2Service.class, () -> {
                RoundtableV2Service instance = new RoundtableV2Service();
                ReflectionTestUtils.setField(instance, "modelRetryWaitMs", 0L);
                ReflectionTestUtils.setField(instance, "evidenceRetryWaitsMs", new long[]{0L});
                return instance;
            });
            context.refresh();
            service = context.getBean(RoundtableV2Service.class);
            ReflectionTestUtils.setField(controller, "roundtableV2Service", service);
            fixtures.add(this);
        }

        JSONObject submit(JSONObject request) {
            ApiResponse<JSONObject> response = assertTimeoutPreemptively(Duration.ofSeconds(2),
                    () -> controller.interveneRoundtableV2(meetingId, request));
            assertEquals(200, response.getCode(), response.getMsg());
            assertNotNull(response.getData());
            return response.getData();
        }
    }
}
