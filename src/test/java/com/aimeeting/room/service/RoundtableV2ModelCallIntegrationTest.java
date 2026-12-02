package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.dto.RoundtableV2ViewVO;
import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingRoom;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Slice 0 contract: append calls to ai_meeting_v2_model_call, separate from checkpoint records.
 * modelCalls(Long meetingId, Long memberId, String stage) returns ordered call DTOs; null filters mean all.
 * A row represents one provider attempt. Rewrites/retries carry parentCallId and attempt = parent.attempt + 1.
 * stage preserves the supplied string (including existing _rewrite stages); status is ok or failed.
 * Reflection only bridges the not-yet-existing public reader/initializer so this tests-only phase compiles.
 */
@SpringBootTest(classes = RoundtableV2ModelCallIntegrationTest.PersistenceOnly.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.datasource.url=jdbc:h2:mem:v2-model-calls;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "AI_MEETING_SOURCE_CHECK_MODEL=source-finder", "AI_MEETING_SOURCE_READ_MODEL=source-reader"})
@ActiveProfiles("smoketest")
class RoundtableV2ModelCallIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    @Import({RoundtableV2Service.class, CodexSourceVerifier.class, MeetingCallLogService.class})
    @ComponentScan(basePackages = "com.aimeeting.room", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern =
                    "com\\.aimeeting\\.room\\.(service\\.RoundtableV2ModelCallService|config\\.RoundtableV2ModelCallSchemaInitializer)"))
    static class PersistenceOnly {
        @Bean AiModelProperties aiModelProperties() { return new AiModelProperties(); }
    }

    private static final String TABLE = "ai_meeting_v2_model_call";
    private static final String FUTURE_STAGE = "crux_bidirectional_closing_statement_future_stage";
    private static final String INVALID_RAW = " \r\n这不是 JSON。<原文>&\"引号\"\t ";
    private static final String SOURCE = "http://127.0.0.1/source-document";
    private static final String CARD = "{\"topic\":\"需求与盈利\",\"asOf\":\"2026-10-01\",\"horizon\":\"三个月\","
            + "\"subQuestions\":[{\"id\":\"Q1\",\"title\":\"盈利\",\"options\":[{\"id\":\"A\",\"label\":\"改善\"},"
            + "{\"id\":\"B\",\"label\":\"下降\"}]},{\"id\":\"Q2\",\"title\":\"需求\",\"options\":["
            + "{\"id\":\"A\",\"label\":\"偏强\"},{\"id\":\"B\",\"label\":\"偏弱\"}]}],\"evidenceQuestions\":[]}";
    private static final String FACTS = "[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"营收改善\"},"
            + "{\"id\":\"F-2\",\"tier\":\"F\",\"statement\":\"订单增长放缓\"}]";

    @Autowired private ApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AiMeetingV2RecordMapper records;
    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingMemberMapper members;
    @Autowired private RoundtableV2Service service;
    @Autowired private CodexSourceVerifier sourceVerifier;
    @Autowired private MeetingCallLogService usage;
    @MockBean private MeetingOrchestratorService model;
    @MockBean private MeetingReviewedEvidenceService evidence;
    @MockBean private MeetingReviewedSearchLedgerService ledger;
    @MockBean private MeetingReviewedFinalizationWriter finalizer;
    @MockBean private MeetingWorkflowService workflow;
    @MockBean private ModelRegistryStore registry;
    @MockBean private SourceDocumentFetcher fetcher;

    private final List<Long> created = new ArrayList<>();
    private final List<AiMeetingMember> seats = new ArrayList<>();
    private final List<CapturedCall> calls = new ArrayList<>();
    private Consumer<CapturedCall> onCall = call -> { };
    private String invalidStage;
    private String failureKind;
    private boolean recoverRetry;
    private boolean challengeSource;
    private boolean malformedSource;
    private int sourceSearches;
    private int failures;
    private long meetingId;

    @BeforeEach
    void setUp() {
        meetingId = createRoom();
        for (String name : List.of("甲", "乙", "丙")) {
            AiMeetingMember member = new AiMeetingMember();
            member.setMeetingId(meetingId);
            member.setMemberName(name);
            member.setModelType("model-" + name);
            member.setPersona(name + "的分析视角");
            member.setRole(0);
            member.setTotalScore(0);
            members.insert(member);
            seats.add(member);
        }
        store("FACT_BASE", 0L, JSON.parseArray(FACTS));
        when(model.resolveMeetingModelType(anyLong())).thenReturn("moderator-model");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class)))
                .thenAnswer(invocation -> {
                    MeetingCallContext.Frame frame = MeetingCallContext.current();
                    assertNotNull(frame, "roundtable calls need meeting attribution");
                    CapturedCall call = new CapturedCall(frame.meetingId, epoch(), frame.memberId, frame.stage,
                            invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
                    calls.add(call);
                    long start = System.nanoTime();
                    try {
                        onCall.accept(call);
                        if (failureKind != null && MeetingCallContext.DIVERGENCE.equals(call.stage)
                                && seats.get(0).getId().equals(call.memberId) && (!recoverRetry || failures == 0)) {
                            failures++;
                            call.error = "测试调用失败：" + failureKind;
                            if ("exception".equals(failureKind)) throw new IllegalStateException(call.error);
                            throw new ModelCallFailed(failureKind, call.error);
                        }
                        call.rawReply = rawReply(call);
                        return call.rawReply;
                    } finally {
                        call.elapsedMs = (System.nanoTime() - start) / 1_000_000;
                    }
                });
        // All HTTP is answered in-process, including the verifier path that bypasses strictCall.
        ReflectionTestUtils.setField(sourceVerifier, "client", new OkHttpClient.Builder().addInterceptor(chain -> {
            assertEquals("127.0.0.1", chain.request().url().host());
            JSONObject body = EvidenceHttpFixture.body(chain.request());
            boolean search = chain.request().url().encodedPath().equals("/v1/responses");
            assertTrue(search || chain.request().url().encodedPath().equals("/v1/chat/completions"));
            String system = search ? body.getString("instructions")
                    : body.getJSONArray("messages").getJSONObject(0).getString("content");
            String prompt = search ? body.getString("input")
                    : body.getJSONArray("messages").getJSONObject(1).getString("content");
            CapturedCall call = new CapturedCall(meetingId, epoch(), null, MeetingCallContext.SOURCE_CHECK,
                    body.getString("model"), system, prompt);
            call.rawReply = padded(search ? sourceReply() : "{\"verdict\":\"SUPPORTED\",\"quote\":\"营收改善\",\"explanation\":\"原文一致\"}");
            calls.add(call);
            JSONObject envelope = new JSONObject(true);
            if (search) {
                envelope.put("output", List.of(java.util.Map.of("type", "message", "content",
                        List.of(java.util.Map.of("type", "output_text", "text", call.rawReply)))));
            } else {
                envelope.put("choices", List.of(java.util.Map.of("message", java.util.Map.of("content", call.rawReply))));
            }
            return EvidenceHttpFixture.reply(chain.request(), 200, "application/json", envelope.toJSONString());
        }).build());
        configureService(service);
    }

    @AfterEach
    void cleanup() {
        for (Long id : created) {
            if (tableExists()) jdbc.update("DELETE FROM " + TABLE + " WHERE meeting_id = ?", id);
            usage.deleteByMeetingId(id);
            records.deleteByMeetingId(id);
            members.deleteByMeetingId(id);
            rooms.deleteById(id);
        }
        assertNull(MeetingCallContext.current(), "call attribution must not leak into the next request");
    }

    @Test
    void everyDirectStageStoresExactTextsAttributionOutcomeDurationAndSequence() {
        service.intervene(meetingId, JSON.parseObject("{\"type\":\"ASK\",\"targetMemberId\":"
                + seats.get(0).getId() + ",\"content\":\"需求转弱时如何判断？\"}"));
        onCall = call -> {
            if (MeetingCallContext.ISSUE_CARD.equals(call.stage)) {
                try { Thread.sleep(25); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
            }
        };
        service.run(meetingId, epoch());
        assertNotNull(service.view(meetingId).getResult(), "fixture must reach the end of the meeting");
        service.solo(meetingId);
        assertEquals(Set.of("issue_card", "research_plan", "divergence", "cross_exam", "red_team",
                "reestimate", "classify", "human_reply", "solo"), stages());
        assertEquals(16, calls.size());
        assertEquals(2, captured("cross_exam", null).size(), "both the question and reply must be exercised");

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        assertTrue(saved.get(0).getLongValue("durationMs") >= calls.get(0).elapsedMs,
                "duration must measure the actual provider call, not be a constant zero");
        assertReaderMatches(saved, readCalls(meetingId, null, null));
    }

    @Test
    void successfulRewriteKeepsBothRepliesAndLinksTheSecondCall() {
        invalidStage = MeetingCallContext.DIVERGENCE;
        service.run(meetingId, epoch());
        JSONObject answer = JSON.parseObject(records.selectOne(meetingId, "ANSWER", seats.get(0).getId()).getPayload());
        assertFalse(answer.getBooleanValue("skipped"), "the rewrite succeeds, so raw text cannot rely on the failure record");
        assertEquals(2, calls.stream().filter(c -> seats.get(0).getId().equals(c.memberId)
                && c.stage.startsWith("divergence")).count());

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        JSONObject first = select(saved, "divergence", seats.get(0).getId()).get(0);
        JSONObject rewrite = select(saved, "divergence_rewrite", seats.get(0).getId()).get(0);
        assertEquals(INVALID_RAW, first.getString("rawReply"));
        assertEquals("ok", first.getString("status"), "a parse rejection is distinct from a provider failure");
        assertLinked(first, rewrite);
        assertTrue(rewrite.getString("promptText").contains("上一版作答不合格"));
    }

    @Test
    void issueCardRewriteIsLinkedEvenWhenBothCallsHaveTheSameStage() {
        invalidStage = MeetingCallContext.ISSUE_CARD;
        service.run(meetingId, epoch());
        assertNotNull(service.view(meetingId).getResult());
        assertEquals(2, captured("issue_card", null).size());

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        List<JSONObject> cards = select(saved, "issue_card", null);
        assertEquals(2, cards.size());
        assertNull(cards.get(0).get("memberId"));
        assertNull(cards.get(1).get("memberId"));
        assertLinked(cards.get(0), cards.get(1));
    }

    @ParameterizedTest(name = "provider failure: {0}")
    @ValueSource(strings = {"exception", "timeout_idle", "http_503"})
    void failuresKeepPromptsErrorsAndEveryExhaustedRetry(String kind) {
        failureKind = kind;
        service.run(meetingId, epoch());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(meetingId).getStatus());
        assertNull(records.selectOne(meetingId, "ANSWER", seats.get(0).getId()));
        int expectedAttempts = "exception".equals(kind) ? 1 : 2;
        assertEquals(expectedAttempts, failures, "exercise the real strictCall retry policy");

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        List<JSONObject> failed = select(saved, "divergence", seats.get(0).getId());
        assertEquals(expectedAttempts, failed.size());
        for (JSONObject row : failed) {
            assertEquals("failed", row.getString("status"));
            assertNull(row.get("rawReply"), "a missing reply must not be fabricated");
            assertTrue(row.getString("errorMessage").contains("测试调用失败：" + kind));
        }
        if (expectedAttempts == 2) {
            assertLinked(failed.get(0), failed.get(1));
            assertEquals(failed.get(0).getString("promptText"), failed.get(1).getString("promptText"));
        }
    }

    @Test
    void transientFailureFollowedBySuccessKeepsBothAttempts() {
        failureKind = "http_503";
        recoverRetry = true;
        service.run(meetingId, epoch());
        assertNotNull(service.view(meetingId).getResult());
        assertEquals(1, failures);
        assertEquals(2, captured("divergence", seats.get(0).getId()).size());

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        List<JSONObject> attempts = select(saved, "divergence", seats.get(0).getId());
        assertEquals(List.of("failed", "ok"), attempts.stream().map(c -> c.getString("status")).collect(Collectors.toList()));
        assertLinked(attempts.get(0), attempts.get(1));
    }

    @Test
    void resumePreservesStoredCallsAndContinuesSequenceAcrossEpochs() {
        long firstEpoch = epoch();
        onCall = call -> {
            if ("reestimate".equals(call.stage) && seats.get(0).getId().equals(call.memberId)) {
                rooms.updateStatus(meetingId, MeetingStatusEnum.PAUSED.getCode());
            }
        };
        service.run(meetingId, firstEpoch);
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(meetingId).getStatus());
        assertNotNull(records.selectOne(meetingId, "FINAL_ANSWER", seats.get(0).getId()));
        List<JSONObject> before = storedCalls(meetingId);
        assertCaptured(before);
        onCall = call -> { };
        resume();
        assertNotNull(service.view(meetingId).getResult());
        assertEquals(1, captured("reestimate", seats.get(0).getId()).size());

        List<JSONObject> after = storedCalls(meetingId);
        assertCaptured(after);
        assertEquals(before, after.subList(0, before.size()), "old ids, texts, epochs and sequence numbers are immutable");
        assertTrue(after.size() > before.size());
        for (JSONObject row : after.subList(before.size(), after.size())) assertEquals(firstEpoch + 1, row.getLong("runEpoch"));
        assertReaderMatches(after, readCalls(meetingId, null, null));
        int count = calls.size();
        service.run(meetingId, epoch());
        assertEquals(count, calls.size(), "replaying checkpoints must not issue another provider call");
        assertEquals(after, storedCalls(meetingId));
    }

    @Test
    void failedCallSurvivesResumeAlongsideTheLaterSuccessfulCall() {
        failureKind = "exception";
        service.run(meetingId, epoch());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(meetingId).getStatus());
        List<JSONObject> before = storedCalls(meetingId);
        failureKind = null;
        resume();
        assertNotNull(service.view(meetingId).getResult());

        List<JSONObject> after = storedCalls(meetingId);
        assertCaptured(after);
        assertEquals(before, after.subList(0, before.size()));
        List<JSONObject> attempts = select(after, "divergence", seats.get(0).getId());
        assertEquals(2, attempts.size());
        assertEquals("failed", attempts.get(0).getString("status"));
        assertEquals("ok", attempts.get(1).getString("status"));
        // Pausing on the failure and resuming each bump the run epoch, so the later attempt belongs to a later run.
        assertTrue(attempts.get(1).getLongValue("runEpoch") > attempts.get(0).getLongValue("runEpoch"),
                "the successful attempt after resume must carry a later run epoch than the failed one");
    }

    @Test
    void secondRoundCallsDoNotOverwriteOrBecomeRewritesOfTheFirstRound() {
        store("TOP_UP", 0L, JSON.parseObject("{\"added\":[{\"id\":\"F-3\",\"tier\":\"F\","
                + "\"statement\":\"补证表明订单恢复\"}],\"byQuestion\":{\"Q2\":[\"F-3\"]},\"overBudget\":[]}"));
        service.run(meetingId, epoch());
        assertEquals(2, service.view(meetingId).getResult().getIntValue("loops"));
        assertEquals(6, captured("reestimate", null).size());

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        for (AiMeetingMember member : seats) {
            List<JSONObject> rounds = select(saved, "reestimate", member.getId());
            assertEquals(2, rounds.size());
            assertNotEquals(rounds.get(0).getLong("id"), rounds.get(1).getLong("id"));
            for (JSONObject row : rounds) {
                assertEquals(1, row.getIntValue("attempt"));
                assertNull(row.get("parentCallId"), "a new deliberation round is not a rewrite");
            }
        }
    }

    @Test
    void reviewInformedCallsAreRecordedAsWellAsBlindAnswers() {
        store("ISSUE_CARD", 0L, JSON.parseObject(CARD));
        store("REVIEW_SOURCE", 0L, JSON.parseObject("{\"parentAsOf\":\"2026-09-01\",\"parentAnswers\":[]}"));
        service.run(meetingId, epoch());
        assertEquals(3, service.view(meetingId).getInformedAnswers().size());
        assertEquals(3, captured("review_informed", null).size());
        assertCaptured(storedCalls(meetingId));
    }

    @ParameterizedTest(name = "source finder rewrite: {0}")
    @ValueSource(booleans = {false, true})
    void sourceFinderReaderAppealsAndRechecksAreIncludedDespiteBypassingStrictCall(boolean rewrite) {
        enableSourceModels();
        challengeSource = true;
        malformedSource = rewrite;
        service.run(meetingId, epoch());
        assertNotNull(service.view(meetingId).getResult());
        JSONObject check = service.view(meetingId).getSourceCheck().getJSONArray("checks").getJSONObject(0);
        assertEquals("UPHELD", check.getJSONObject("appeal").getString("outcome"));
        assertEquals(rewrite ? 5 : 4, captured("source_check", null).size(), "finder and reader run for check and recheck");
        assertEquals(3, captured("source_appeal", null).size());

        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        List<JSONObject> checks = select(saved, "source_check", null);
        assertEquals(rewrite ? 5 : 4, checks.size());
        for (JSONObject row : checks) assertNull(row.get("memberId"));
        if (rewrite) assertLinked(checks.get(0), checks.get(1));
    }

    @Test
    void userFactChallengeKeepsAttributionOutsideTheRunScope() {
        enableSourceModels();
        store("ISSUE_CARD", 0L, JSON.parseObject(CARD));
        assertNull(MeetingCallContext.current());
        JSONObject queued = service.intervene(meetingId, JSON.parseObject(
                "{\"type\":\"CHALLENGE_FACT\",\"factId\":\"F-1\",\"content\":\"请重新核实原文\"}"));
        JSONObject handled = JSON.parseObject(records.selectOne(meetingId, queued.getString("kind"), 0L).getPayload());
        assertEquals("APPLIED", handled.getString("status"));
        assertEquals(2, calls.size());
        assertCaptured(storedCalls(meetingId));
    }

    @Test
    void readerOrdersBySequenceAndFiltersMeetingMemberAndArbitraryStage() {
        assertTableExists();
        long other = createRoom();
        fixtureCall(meetingId, 30, seats.get(0).getId(), FUTURE_STAGE, "第三条", "回复三");
        fixtureCall(meetingId, 10, null, "issue_card", "会议级", "回复一");
        fixtureCall(meetingId, 20, seats.get(1).getId(), FUTURE_STAGE, "另一位议员", "回复二");
        fixtureCall(meetingId, 40, seats.get(0).getId(), "divergence", "其他阶段", "回复四");
        fixtureCall(other, 10, seats.get(0).getId(), FUTURE_STAGE, "另一场会议", "别场回复");

        assertEquals(List.of(10L, 20L, 30L, 40L), sequences(readCalls(meetingId, null, null)));
        assertEquals(List.of(30L, 40L), sequences(readCalls(meetingId, seats.get(0).getId(), null)));
        assertEquals(List.of(20L, 30L), sequences(readCalls(meetingId, null, FUTURE_STAGE)));
        assertEquals(List.of(30L), sequences(readCalls(meetingId, seats.get(0).getId(), FUTURE_STAGE)));
        assertEquals("另一场会议", readCalls(other, seats.get(0).getId(), FUTURE_STAGE).get(0).getString("promptText"));
        assertTrue(readCalls(meetingId, Long.MAX_VALUE, null).isEmpty());
        assertTrue(readCalls(meetingId, null, "not-yet-used-stage").isEmpty());
        assertReaderMatches(storedCalls(meetingId), readCalls(meetingId, null, null));
        verifyNoInteractions(model);
    }

    @Test
    void oldMeetingViewRetainsItsExistingShapeAndContents() {
        store("ISSUE_CARD", 0L, JSON.parseObject(CARD));
        JSONObject answer = JSON.parseObject(answer("A"));
        answer.put("memberId", seats.get(0).getId());
        store("ANSWER", seats.get(0).getId(), answer);
        JSONObject result = JSON.parseObject("{\"conclusions\":[],\"disputes\":[],\"answeredCount\":1}");
        store("RESULT", 0L, result);
        RoundtableV2ViewVO expected = new RoundtableV2ViewVO();
        expected.setIssueCard(JSON.parseObject(CARD));
        expected.setFacts(JSON.parseArray(FACTS));
        expected.getAnswers().add(answer);
        expected.setResult(result);

        assertEquals(JSON.parseObject(JSON.toJSONString(expected)),
                JSON.parseObject(JSON.toJSONString(service.view(meetingId))));
        verifyNoInteractions(model);
    }

    @Test
    void oldMeetingHasNoInventedCallTexts() {
        store("ISSUE_CARD", 0L, JSON.parseObject(CARD));
        store("ANSWER", seats.get(0).getId(), JSON.parseObject(answer("A")));
        String before = JSON.toJSONString(service.view(meetingId));
        List<AiMeetingV2Record> checkpoints = records.selectByMeetingId(meetingId);

        assertTrue(readCalls(meetingId, null, null).isEmpty());
        assertTrue(readCalls(meetingId, seats.get(0).getId(), "divergence").isEmpty());
        assertEquals(before, JSON.toJSONString(service.view(meetingId)));
        assertEquals(checkpoints, records.selectByMeetingId(meetingId));
        verifyNoInteractions(model);
    }

    @Test
    void sixtyLargeCallsStayOutOfThePollingViewAndAreReadWithoutTruncation() {
        assertTableExists();
        store("ISSUE_CARD", 0L, JSON.parseObject(CARD));
        String before = JSON.toJSONString(service.view(meetingId));
        String prompt = "仅按需读取的提示\r\n" + "中".repeat(16384) + "\t ";
        String reply = " \r\n```原文\n" + "答".repeat(16384) + "\n```\t ";
        for (int sequence = 1; sequence <= 60; sequence++) {
            fixtureCall(meetingId, sequence, seats.get(0).getId(), FUTURE_STAGE, prompt, reply);
        }

        assertEquals(before, JSON.toJSONString(service.view(meetingId)), "polling must not embed call text or metadata");
        List<JSONObject> read = readCalls(meetingId, seats.get(0).getId(), FUTURE_STAGE);
        assertEquals(60, read.size());
        for (JSONObject row : read) {
            assertEquals(prompt, row.getString("promptText"));
            assertEquals(reply, row.getString("rawReply"));
        }
        assertReaderMatches(storedCalls(meetingId), read);
    }

    @Test
    void storageAllowsRepeatedMemberStagesButRejectsDuplicateMeetingSequence() {
        assertTableExists();
        fixtureCall(meetingId, 1, seats.get(0).getId(), FUTURE_STAGE, "首轮", "首轮回复");
        fixtureCall(meetingId, 2, seats.get(0).getId(), FUTURE_STAGE, "次轮", "次轮回复");
        fixtureCall(meetingId, 3, null, FUTURE_STAGE, "会议级", "会议级回复");
        assertThrows(DataIntegrityViolationException.class,
                () -> fixtureCall(meetingId, 1, seats.get(1).getId(), "other_stage", "重复序号", "不可写入"));
        long other = createRoom();
        fixtureCall(other, 1, null, FUTURE_STAGE, "别场", "允许同序号");
        assertEquals(3, storedCalls(meetingId).size());
        assertEquals(1, storedCalls(other).size());
    }

    @Test
    void schemaInitializerIsAvailableAndIdempotentWithExistingCalls() throws Exception {
        Class<?> type;
        try { type = Class.forName("com.aimeeting.room.config.RoundtableV2ModelCallSchemaInitializer"); }
        catch (ClassNotFoundException missing) { fail("Missing additive RoundtableV2ModelCallSchemaInitializer", missing); return; }
        Object initializer = context.getBean(type);
        type.getMethod("ensureSchema").invoke(initializer);
        type.getMethod("requireReady").invoke(initializer);
        assertTableExists();
        fixtureCall(meetingId, 1, null, FUTURE_STAGE, "已有提示", "已有回复");
        List<JSONObject> before = storedCalls(meetingId);
        type.getMethod("ensureSchema").invoke(initializer);
        type.getMethod("requireReady").invoke(initializer);
        assertEquals(before, storedCalls(meetingId), "additive initialization must not recreate or clear call history");
    }

    @Test
    void evidenceSearchAuditPacketsAreExcludedFromConversationStorage() {
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, seats.get(0).getId(),
                MeetingCallContext.EVIDENCE_SEARCH)) {
            usage.recordApiCall("evidence-model", 12L, "ok", JSON.parseObject(
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"搜索内部审计提示\"}]}"),
                    "{\"choices\":[{\"message\":{\"content\":\"搜索内部审计回复\"}}]}");
        }
        assertEquals(1, usage.usage(meetingId).getTotal().getCalls(), "search accounting remains independent");
        service.run(meetingId, epoch());
        assertNotNull(service.view(meetingId).getResult());
        List<JSONObject> saved = storedCalls(meetingId);
        assertCaptured(saved);
        assertTrue(select(saved, "evidence_search", null).isEmpty());
        assertFalse(JSON.toJSONString(readCalls(meetingId, null, null)).contains("搜索内部审计"));
    }

    private String rawReply(CapturedCall call) {
        if (call.stage.equals(invalidStage) && ("issue_card".equals(call.stage)
                ? captured("issue_card", null).size() == 1 : seats.get(0).getId().equals(call.memberId))) return INVALID_RAW;
        switch (call.stage) {
            case "issue_card": return padded(CARD);
            case "research_plan": return padded("{\"questions\":[]}");
            case "divergence":
            case "divergence_rewrite":
            case "reestimate":
            case "review_informed":
            case "solo": return padded(answer(seats.get(1).getId().equals(call.memberId) ? "B" : "A"));
            case "cross_exam": return padded(call.prompt.contains("请正面回应") ? "【反驳】订单增长放缓，维持判断。"
                    : "订单增长放缓，为何仍看好需求？" + (challengeSource ? "\n【事实质疑】F-1：营收是否改善？" : ""));
            case "red_team": return padded("若需求转弱，盈利改善的共识可能失效。");
            case "human_reply": return padded("资料支持需求判断，仍需继续核实。");
            case "classify": return padded("{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"INTERPRETATION\","
                    + "\"crux\":\"若订单恢复则偏强，否则偏弱\"}]}");
            case "source_appeal": return padded(seats.get(0).getId().equals(call.memberId)
                    ? "{\"appeals\":[{\"factId\":\"F-1\",\"basis\":\"页面不对\",\"reason\":\"请核对原公告\",\"settle\":\"检查公告\"}]}"
                    : "{\"appeals\":[]}");
            default: throw new AssertionError("Unexpected model stage: " + call.stage);
        }
    }

    private String sourceReply() {
        if (++sourceSearches == 1 && malformedSource) return INVALID_RAW;
        return "{\"status\":\"VERIFIED\",\"statement\":\"营收改善\",\"quote\":\"营收改善\",\"sourceUrl\":\""
                + SOURCE + "\",\"publishedAt\":\"2026-09-01\"}";
    }

    private void enableSourceModels() {
        for (String name : List.of("source-finder", "source-reader")) {
            ModelEntry entry = new ModelEntry();
            entry.setId(name);
            entry.setModelId(name);
            entry.setEnabled(true);
            entry.setApiUrl("http://127.0.0.1/v1/chat/completions");
            when(registry.getByModelId(name)).thenReturn(entry);
        }
        when(fetcher.fetchText(SOURCE)).thenReturn("营收改善。订单增长放缓。");
    }

    private void configureService(RoundtableV2Service target) {
        ReflectionTestUtils.setField(target, "modelRetryWaitMs", 0L);
        ReflectionTestUtils.setField(target, "evidenceRetryWaitsMs", new long[0]);
        ReflectionTestUtils.setField(target, "challengeExecutor", (Executor) Runnable::run);
    }

    private void resume() {
        long before = epoch();
        assertEquals(1, rooms.claimReviewedRun(meetingId, MeetingStatusEnum.PAUSED.getCode(), before,
                MeetingStatusEnum.IN_PROGRESS.getCode()));
        assertEquals(before + 1, epoch());
        service = context.getAutowireCapableBeanFactory().createBean(RoundtableV2Service.class);
        configureService(service);
        service.run(meetingId, epoch());
    }

    private long createRoom() {
        AiMeetingRoom room = new AiMeetingRoom();
        room.setTitle("原文对话存储测试");
        room.setCreatorId(1L);
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        room.setMaxRounds(2);
        room.setCurrentRound(0);
        rooms.insert(room);
        created.add(room.getId());
        return room.getId();
    }

    private long epoch() { return rooms.selectById(meetingId).getRunEpoch(); }

    private void store(String kind, long memberId, Object payload) {
        AiMeetingV2Record row = new AiMeetingV2Record();
        row.setMeetingId(meetingId);
        row.setKind(kind);
        row.setMemberId(memberId);
        row.setPayload(JSON.toJSONString(payload));
        row.setRunEpoch(epoch());
        records.insert(row);
    }

    private boolean tableExists() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_NAME) = ?",
                Integer.class, TABLE) == 1;
    }

    private void assertTableExists() {
        assertTrue(tableExists(), "Missing ai_meeting_v2_model_call: every provider attempt needs durable text storage");
    }

    private void fixtureCall(long id, long sequence, Long memberId, String stage, String prompt, String rawReply) {
        jdbc.update("INSERT INTO " + TABLE + " (meeting_id, run_epoch, sequence_number, stage, member_id, model, "
                        + "system_text, prompt_text, raw_reply, status, error_message, duration_ms, attempt, parent_call_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, rooms.selectById(id).getRunEpoch(), sequence, stage, memberId, "fixture-model", "原样系统文本\r\n ",
                prompt, rawReply, "ok", null, 17L, 1, null);
    }

    private List<JSONObject> storedCalls(long id) {
        assertTableExists();
        return jdbc.query("SELECT * FROM " + TABLE + " WHERE meeting_id = ? ORDER BY sequence_number", (rs, n) -> {
            JSONObject row = new JSONObject(true);
            for (String name : List.of("id", "meeting_id", "run_epoch", "sequence_number", "member_id", "duration_ms", "parent_call_id")) {
                row.put(camel(name), rs.getObject(name) == null ? null : rs.getLong(name));
            }
            for (String name : List.of("stage", "model", "system_text", "prompt_text", "raw_reply", "status", "error_message")) {
                row.put(camel(name), rs.getString(name));
            }
            row.put("attempt", rs.getInt("attempt"));
            return row;
        }, id);
    }

    private List<JSONObject> readCalls(long id, Long memberId, String stage) {
        Method method;
        try { method = RoundtableV2Service.class.getMethod("modelCalls", Long.class, Long.class, String.class); }
        catch (NoSuchMethodException missing) {
            fail("Missing public modelCalls(Long meetingId, Long memberId, String stage) for separate text reads", missing);
            return List.of();
        }
        try {
            Object value = method.invoke(service, id, memberId, stage);
            assertTrue(value instanceof List, "modelCalls returns an ordered list of call DTOs");
            return JSON.parseArray(JSON.toJSONString(value)).toJavaList(JSONObject.class);
        } catch (InvocationTargetException failure) {
            throw new AssertionError("modelCalls failed", failure.getCause());
        } catch (IllegalAccessException failure) {
            throw new AssertionError(failure);
        }
    }

    private void assertCaptured(List<JSONObject> saved) {
        assertEquals(calls.size(), saved.size(), "one durable row per actual provider invocation, including retries");
        Set<Long> ids = new HashSet<>();
        long previousSequence = 0;
        for (int i = 0; i < calls.size(); i++) {
            CapturedCall expected = calls.get(i);
            JSONObject actual = saved.get(i);
            assertNotNull(actual.getLong("id"));
            assertTrue(ids.add(actual.getLong("id")), "calls must have distinct persistent identities");
            assertTrue(actual.getLongValue("sequenceNumber") > previousSequence, "sequence orders the actual calls");
            previousSequence = actual.getLongValue("sequenceNumber");
            assertEquals(expected.meetingId, actual.getLong("meetingId"));
            assertEquals(expected.epoch, actual.getLong("runEpoch"));
            assertEquals(expected.memberId, actual.getLong("memberId"));
            assertEquals(expected.stage, actual.getString("stage"));
            assertEquals(expected.model, actual.getString("model"));
            assertEquals(expected.system, actual.getString("systemText"));
            assertEquals(expected.prompt, actual.getString("promptText"));
            assertEquals(expected.rawReply, actual.getString("rawReply"));
            assertEquals(expected.error == null ? "ok" : "failed", actual.getString("status"));
            if (expected.error == null) assertNull(actual.get("errorMessage"));
            else assertTrue(actual.getString("errorMessage").contains(expected.error));
            assertNotNull(actual.getLong("durationMs"));
            assertTrue(actual.getLongValue("durationMs") >= 0);
            assertTrue(actual.getIntValue("attempt") >= 1);
        }
    }

    private static void assertReaderMatches(List<JSONObject> stored, List<JSONObject> read) {
        assertEquals(stored.size(), read.size());
        for (int i = 0; i < stored.size(); i++) {
            for (String key : stored.get(i).keySet()) {
                // Normalize numeric JSON values while preserving null versus a real string.
                assertEquals(JSON.toJSONString(stored.get(i).get(key)), JSON.toJSONString(read.get(i).get(key)), key);
            }
        }
    }

    private static void assertLinked(JSONObject first, JSONObject second) {
        assertNotEquals(first.getLong("id"), second.getLong("id"));
        assertEquals(first.getLong("id"), second.getLong("parentCallId"));
        assertEquals(1, first.getIntValue("attempt"));
        assertEquals(2, second.getIntValue("attempt"));
        assertTrue(second.getLongValue("sequenceNumber") > first.getLongValue("sequenceNumber"));
    }

    private List<CapturedCall> captured(String stage, Long memberId) {
        return calls.stream().filter(c -> stage.equals(c.stage) && (memberId == null || memberId.equals(c.memberId)))
                .collect(Collectors.toList());
    }

    private Set<String> stages() { return calls.stream().map(c -> c.stage).collect(Collectors.toSet()); }

    private static List<JSONObject> select(List<JSONObject> rows, String stage, Long memberId) {
        return rows.stream().filter(c -> stage.equals(c.getString("stage"))
                && (memberId == null || Objects.equals(memberId, c.getLong("memberId")))).collect(Collectors.toList());
    }

    private static List<Long> sequences(List<JSONObject> rows) {
        return rows.stream().map(c -> c.getLong("sequenceNumber")).collect(Collectors.toList());
    }

    private static String camel(String name) {
        StringBuilder result = new StringBuilder();
        boolean upper = false;
        for (char c : name.toCharArray()) {
            if (c == '_') upper = true;
            else { result.append(upper ? Character.toUpperCase(c) : c); upper = false; }
        }
        return result.toString();
    }

    private static String padded(String text) { return " \r\n" + text + "\n\t "; }

    private static String answer(String demand) {
        return "{\"answers\":[{\"questionId\":\"Q1\",\"optionId\":\"A\",\"reasons\":[{\"text\":\"营收改善\","
                + "\"factIds\":[\"F-1\"],\"use\":\"依据\"}],\"falsifier\":\"若盈利下滑\"},"
                + "{\"questionId\":\"Q2\",\"optionId\":\"" + demand + "\",\"reasons\":[{\"text\":\"订单增长放缓\","
                + "\"factIds\":[\"F-2\"],\"use\":\"依据\"}],\"falsifier\":\"若订单变化\"}]}";
    }

    private static final class CapturedCall {
        final Long meetingId;
        final Long epoch;
        final Long memberId;
        final String stage;
        final String model;
        final String system;
        final String prompt;
        String rawReply;
        String error;
        long elapsedMs;

        CapturedCall(Long meetingId, Long epoch, Long memberId, String stage, String model, String system, String prompt) {
            this.meetingId = meetingId;
            this.epoch = epoch;
            this.memberId = memberId;
            this.stage = stage;
            this.model = model;
            this.system = system;
            this.prompt = prompt;
        }
    }
}
