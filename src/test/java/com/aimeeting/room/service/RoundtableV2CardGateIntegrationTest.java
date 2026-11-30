package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.config.MeetingReviewedSearchLedgerSchemaInitializer;
import com.aimeeting.room.controller.MeetingController;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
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
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real H2 checkpoints and start/resume; model, search and unrelated workflow services are isolated. */
@SpringBootTest(classes = RoundtableV2CardGateIntegrationTest.PersistenceOnly.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "AI_MEETING_REVIEWED_SEARCH_ENABLED=true")
@ActiveProfiles("smoketest")
class RoundtableV2CardGateIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    @Import({RoundtableV2Service.class, MeetingRoomService.class, MeetingReviewedSearchLedgerService.class,
            AiModelProperties.class})
    static class PersistenceOnly {
        @Bean
        MeetingReviewedSearchLedgerSchemaInitializer meetingReviewedSearchLedgerSchemaInitializer(DataSource dataSource) {
            return new MeetingReviewedSearchLedgerSchemaInitializer(dataSource, true);
        }
    }

    // Wire contract: optional create flag; POST confirm-card with {} or {"card": ...}; view.cardGate.
    private static final String GATE = "CARD_GATE";
    private static final String WAITING = "问题卡待确认，确认后开始取证";
    private static final String CARD = "{\"topic\":\"需求与盈利展望\",\"horizon\":\"三个月\","
            + "\"horizonTradingDays\":60,\"asOf\":\"2026-10-01\",\"referenceClass\":null,"
            + "\"subQuestions\":["
            + "{\"id\":\"Q1\",\"title\":\"盈利能力\",\"options\":[{\"id\":\"A\",\"label\":\"改善\"},"
            + "{\"id\":\"B\",\"label\":\"下降\"},{\"id\":\"C\",\"label\":\"基本维持\"}]},"
            + "{\"id\":\"Q2\",\"title\":\"订单需求\",\"options\":[{\"id\":\"A\",\"label\":\"偏强\"},"
            + "{\"id\":\"B\",\"label\":\"偏弱\"}]},"
            + "{\"id\":\"Q3\",\"title\":\"成本压力\",\"options\":[{\"id\":\"A\",\"label\":\"减轻\"},"
            + "{\"id\":\"B\",\"label\":\"加重\"}]}],"
            + "\"evidenceQuestions\":[\"最新营收是多少？\",\"已签订单规模是多少？\"]}";

    @Autowired private RoundtableV2Service v2;
    @Autowired private MeetingRoomService roomService;
    @Autowired private MeetingReviewedSearchLedgerService ledger;
    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingMemberMapper members;
    @Autowired private AiMeetingV2RecordMapper records;
    @MockBean private MeetingOrchestratorService model;
    @MockBean private MeetingReviewedEvidenceService search;
    @MockBean private MeetingWorkflowService workflow;
    @MockBean private MeetingReviewedFinalizationWriter writer;
    @MockBean private MeetingReviewedTurnSkipService turnSkips;
    @MockBean private MeetingReviewedSearchProgressService searchProgress;
    @MockBean private MeetingReviewedOpinionWriter opinionWriter;
    @MockBean private MeetingDebateService debate;
    @MockBean private MeetingConsensusService consensus;
    @MockBean private MeetingScoreService scores;
    @MockBean private NotificationService notifications;
    @MockBean(name = "meetingExecutor") private ExecutorService executor;

    private final List<Long> created = new ArrayList<>();
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private final List<String> searched = new ArrayList<>();
    private final List<ModelCall> calls = new ArrayList<>();
    private MockMvc mvc;
    private String generatedCard = CARD;
    private JSONObject answerCard = JSON.parseObject(CARD);

    @BeforeEach
    void setUp() {
        MeetingController controller = new MeetingController();
        ReflectionTestUtils.setField(controller, "meetingRoomService", roomService);
        ReflectionTestUtils.setField(controller, "roundtableV2Service", v2);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        when(workflow.isRoundtableV2Workflow(anyLong())).thenReturn(true);
        when(search.isEnabled()).thenReturn(true);
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            jobs.addLast(invocation.getArgument(0));
            return CompletableFuture.completedFuture(null);
        });
        when(model.resolveMeetingModelType(anyLong())).thenReturn("test-model");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class)))
                .thenAnswer(invocation -> {
                    MeetingCallContext.Frame frame = MeetingCallContext.current();
                    assertNotNull(frame, "every model call belongs to a meeting stage");
                    calls.add(new ModelCall(frame.stage, frame.memberId, invocation.getArgument(2)));
                    switch (frame.stage) {
                        case MeetingCallContext.ISSUE_CARD: return generatedCard;
                        case MeetingCallContext.RESEARCH_PLAN: return "{\"questions\":[]}";
                        case MeetingCallContext.DIVERGENCE:
                        case MeetingCallContext.REESTIMATE: return answer(answerCard);
                        case MeetingCallContext.RED_TEAM: return "若后续需求转弱，原判断失效。";
                        default: throw new AssertionError("Unexpected model stage: " + frame.stage);
                    }
                });
        when(search.search(anyString(), anyString(), anyString(), anyLong())).thenAnswer(invocation -> {
            String question = invocation.getArgument(1);
            searched.add(question);
            return evidence(invocation.getArgument(0), question, invocation.getArgument(2));
        });
        ReflectionTestUtils.setField(v2, "modelRetryWaitMs", 0L);
        ReflectionTestUtils.setField(v2, "evidenceRetryWaitsMs", new long[]{0L});
    }

    @AfterEach
    void cleanup() {
        jobs.clear();
        for (Long id : created) {
            ledger.deleteByMeetingId(id);
            records.deleteByMeetingId(id);
            members.deleteByMeetingId(id);
            rooms.deleteById(id);
        }
    }

    @Test
    void flagOffRunsThroughTheCardIntoEvidenceAndMemberAnswers() throws Exception {
        long id = create(null);
        startAndRun(id);

        assertAll(
                () -> assertNull(records.selectOne(id, GATE, 0L)),
                () -> assertNotEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> assertEquals(JSON.parseObject(CARD).getJSONArray("evidenceQuestions"), new JSONArray(new ArrayList<>(searched))),
                () -> assertNotNull(records.selectOne(id, "FACT_BASE", 0L)),
                () -> assertEquals(2, v2.view(id).getAnswers().size()),
                () -> assertNotNull(v2.view(id).getResult()),
                () -> verify(workflow, never()).markReviewedEvidenceBlocked(eq(id), anyString()));
        assertNull(view(id).getJSONObject("cardGate"));
    }

    @Test
    void flagOnPausesImmediatelyAfterSavingTheCard() throws Exception {
        long id = create(null);
        store(id, GATE, JSON.parseObject("{\"enabled\":true}"));
        startAndRun(id);

        assertAll(
                () -> assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> verify(workflow).markReviewedEvidenceBlocked(id, WAITING),
                () -> assertNotNull(records.selectOne(id, "ISSUE_CARD", 0L)),
                () -> assertNull(records.selectOne(id, "FACT_BASE", 0L)),
                () -> assertTrue(ledger.listGapsByMeetingId(id).isEmpty(), "no search may even be queued"),
                () -> assertTrue(searched.isEmpty()),
                () -> assertEquals(List.of(MeetingCallContext.ISSUE_CARD), stages()),
                () -> assertTrue(v2.view(id).getResearch().isEmpty()),
                () -> assertTrue(v2.view(id).getAnswers().isEmpty()));
        assertTrue(gateView(id).getBooleanValue("pending"));
    }

    @Test
    void startCannotBypassPendingConfirmation() throws Exception {
        long id = pending();
        JSONObject response = postJson("/api/meetings/" + id + "/start", new JSONObject());
        // A start may refuse immediately or rerun the card checkpoint; neither may start evidence.
        if (response.getIntValue("code") == 200) runNext();
        assertAll(
                () -> assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> assertTrue(searched.isEmpty()),
                () -> assertTrue(calls.isEmpty()),
                () -> assertNull(records.selectOne(id, "FACT_BASE", 0L)));
        assertTrue(gateView(id).getBooleanValue("pending"));
    }

    @Test
    void confirmWithoutEditsResumesAndSearchesTheGeneratedQuestions() throws Exception {
        long id = pending();
        JSONObject original = storedCard(id);
        long epoch = rooms.selectById(id).getRunEpoch();
        long before = System.currentTimeMillis();

        assertOk(confirm(id, null));

        assertResumed(id, epoch);
        assertConfirmation(id, original, original, 0, before);
        runNext();
        assertEquals(original.getJSONArray("evidenceQuestions"), new JSONArray(new ArrayList<>(searched)));
        assertEquals(original.getJSONArray("evidenceQuestions"), factQuestions(id));
        assertTrue(stages().contains(MeetingCallContext.RESEARCH_PLAN));
        assertTrue(stages().contains(MeetingCallContext.DIVERGENCE));
        assertFalse(stages().contains(MeetingCallContext.ISSUE_CARD), "confirmation reuses the saved card");
    }

    @Test
    void editedConfirmationKeepsAuditAndFeedsTheEditedCardToSearchAndMembers() throws Exception {
        long id = pending();
        JSONObject original = storedCard(id);
        JSONObject edited = JSON.parseObject(original.toJSONString());
        edited.getJSONArray("subQuestions").getJSONObject(0).put("title", "现金流质量");
        edited.getJSONArray("subQuestions").getJSONObject(0).getJSONArray("options")
                .getJSONObject(0).put("label", "回款改善");
        edited.getJSONArray("evidenceQuestions").set(0, "经营现金净流入是多少？");
        long epoch = rooms.selectById(id).getRunEpoch();
        long before = System.currentTimeMillis();
        answerCard = edited;

        assertOk(confirm(id, edited));

        assertResumed(id, epoch);
        assertConfirmation(id, original, edited, 3, before);
        runNext();
        assertEquals(edited.getJSONArray("evidenceQuestions"), new JSONArray(new ArrayList<>(searched)));
        assertEquals(edited.getJSONArray("evidenceQuestions"), factQuestions(id));
        assertEditedPrompts("现金流质量", "回款改善", "盈利能力");
        assertEquals(2, v2.view(id).getAnswers().size());
        assertEquals("现金流质量", v2.view(id).getResult().getJSONArray("conclusions")
                .getJSONObject(0).getString("title"));
    }

    @Test
    void structuralEditsAddAndRemoveQuestionsAndOptionsAndCountEachPlaceOnce() throws Exception {
        long id = pending();
        JSONObject original = storedCard(id);
        JSONObject edited = JSON.parseObject(original.toJSONString());
        JSONArray questions = edited.getJSONArray("subQuestions");
        questions.getJSONObject(0).put("title", "现金流质量");
        JSONArray options = questions.getJSONObject(0).getJSONArray("options");
        options.getJSONObject(0).put("label", "回款改善");
        options.remove(2);
        options.add(JSON.parseObject("{\"id\":\"D\",\"label\":\"先降后升\"}"));
        questions.remove(1);
        questions.add(JSON.parseObject("{\"id\":\"Q4\",\"title\":\"海外渠道\",\"options\":["
                + "{\"id\":\"A\",\"label\":\"扩张\"},{\"id\":\"B\",\"label\":\"收缩\"}]}"));
        edited.getJSONArray("evidenceQuestions").set(0, "经营现金净流入是多少？");
        edited.getJSONArray("evidenceQuestions").add("海外渠道数量是多少？");
        answerCard = edited;
        long before = System.currentTimeMillis();

        assertOk(confirm(id, edited));

        // Title + label + option removal/addition + question removal/addition + evidence edit/addition.
        assertConfirmation(id, original, edited, 8, before);
        runNext();
        assertEquals(edited.getJSONArray("evidenceQuestions"), new JSONArray(new ArrayList<>(searched)));
        assertEditedPrompts("海外渠道", "先降后升", "订单需求");
        for (Object raw : v2.view(id).getAnswers()) {
            assertEquals(List.of("Q1", "Q3", "Q4"), ((JSONObject) raw).getJSONArray("answers").stream()
                    .map(item -> ((JSONObject) item).getString("questionId")).collect(Collectors.toList()));
        }
    }

    @Test
    void removingAnEvidenceQuestionCountsOnceAndNeverSearchesTheRemovedQuestion() throws Exception {
        long id = pending();
        JSONObject original = storedCard(id);
        JSONObject edited = JSON.parseObject(original.toJSONString());
        edited.getJSONArray("evidenceQuestions").remove(1);
        long before = System.currentTimeMillis();

        assertOk(confirm(id, edited));

        assertConfirmation(id, original, edited, 1, before);
        runNext();
        assertEquals(List.of("最新营收是多少？"), searched);
    }

    @ParameterizedTest(name = "invalid edit: {0}")
    @ValueSource(strings = {"question-count", "question-title", "duplicate-question", "option-count",
            "option-label", "duplicate-option", "non-answer", "evidence-count", "blank-evidence"})
    void invalidEditReturnsTheCardValidatorMessageWithoutChangingAnything(String invalid) throws Exception {
        long id = pending();
        JSONObject edited = storedCard(id);
        String error = invalidate(edited, invalid);
        Map<String, String> before = payloads(id);
        AiMeetingRoom roomBefore = rooms.selectById(id);

        JSONObject response = confirm(id, edited);

        assertAll(
                () -> assertNotEquals(200, response.getIntValue("code")),
                () -> assertEquals("问题卡不合格：" + error, response.getString("msg")),
                () -> assertEquals(before, payloads(id)),
                () -> assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> assertEquals(roomBefore.getRunEpoch(), rooms.selectById(id).getRunEpoch()),
                () -> assertTrue(jobs.isEmpty()),
                () -> assertTrue(searched.isEmpty()),
                () -> assertTrue(calls.isEmpty()),
                () -> assertTrue(ledger.listGapsByMeetingId(id).isEmpty()));
        assertTrue(gateView(id).getBooleanValue("pending"));
    }

    @ParameterizedTest(name = "not pending: {0}")
    @ValueSource(strings = {"flag-off", "not-generated", "already-confirmed"})
    void confirmationIsRefusedUnlessACardIsPending(String state) throws Exception {
        long id = create(null);
        rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
        if (!"not-generated".equals(state)) store(id, "ISSUE_CARD", JSON.parseObject(CARD));
        if (!"flag-off".equals(state)) store(id, GATE, "already-confirmed".equals(state)
                ? confirmedGate() : JSON.parseObject("{\"enabled\":true}"));
        Map<String, String> before = payloads(id);
        long epoch = rooms.selectById(id).getRunEpoch();

        JSONObject response = confirm(id, null);

        assertAll(
                () -> assertNotEquals(200, response.getIntValue("code")),
                () -> assertTrue(response.getString("msg").contains("待确认"), response.toJSONString()),
                () -> assertEquals(before, payloads(id)),
                () -> assertEquals(epoch, rooms.selectById(id).getRunEpoch()),
                () -> assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> assertTrue(jobs.isEmpty()),
                () -> assertTrue(calls.isEmpty()),
                () -> assertTrue(searched.isEmpty()));
    }

    @Test
    void restartKeepsTheFlagAndRequiresConfirmationOfTheNewCard() throws Exception {
        long id = confirmedPaused();
        store(id, "FACT_BASE", new JSONArray());

        assertOk(postJson("/api/meetings/" + id + "/restart", new JSONObject()));

        AiMeetingV2Record gate = records.selectOne(id, GATE, 0L);
        assertNotNull(gate, "restart must preserve the meeting's opt-in");
        assertTrue(JSON.parseObject(gate.getPayload()).getBooleanValue("enabled"));
        assertNull(JSON.parseObject(gate.getPayload()).get("confirmedAt"));
        assertNull(records.selectOne(id, "ISSUE_CARD", 0L));
        assertNull(records.selectOne(id, "FACT_BASE", 0L));
        JSONObject nextCard = JSON.parseObject(CARD);
        nextCard.getJSONArray("subQuestions").getJSONObject(0).put("title", "重启后的盈利能力");
        generatedCard = nextCard.toJSONString();
        startAndRun(id);
        assertEquals("重启后的盈利能力", storedCard(id).getJSONArray("subQuestions").getJSONObject(0).getString("title"));
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus());
        verify(workflow).markReviewedEvidenceBlocked(id, WAITING);
        assertTrue(gateView(id).getBooleanValue("pending"));
        assertTrue(searched.isEmpty());
        assertEquals(List.of(MeetingCallContext.ISSUE_CARD), stages());
    }

    @Test
    void resumeAfterConfirmationDoesNotPauseAgainOrRewriteTheAudit() throws Exception {
        long id = confirmedPaused();
        String audit = records.selectOne(id, GATE, 0L).getPayload();

        startAndRun(id);

        assertAll(
                () -> assertNotEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> assertEquals(JSON.parseObject(CARD).getJSONArray("evidenceQuestions"), new JSONArray(new ArrayList<>(searched))),
                () -> assertEquals(2, v2.view(id).getAnswers().size()),
                () -> assertEquals(audit, records.selectOne(id, GATE, 0L).getPayload()),
                () -> assertFalse(stages().contains(MeetingCallContext.ISSUE_CARD)),
                () -> verify(workflow, never()).markReviewedEvidenceBlocked(eq(id), anyString()));
        assertFalse(gateView(id).getBooleanValue("pending"));
    }

    @ParameterizedTest(name = "create flag: {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void createRequestStoresOnlyAnExplicitlyEnabledMeetingLevelGate(Boolean enabled) throws Exception {
        long id = create(enabled);
        List<AiMeetingV2Record> saved = records.selectByMeetingId(id);
        if (Boolean.TRUE.equals(enabled)) {
            assertEquals(1, saved.size(), "create stores only the flag, before any card or evidence");
            AiMeetingV2Record gate = saved.get(0);
            assertEquals(GATE, gate.getKind());
            assertEquals(0L, gate.getMemberId());
            assertTrue(JSON.parseObject(gate.getPayload()).getBooleanValue("enabled"));
            assertFalse(gateView(id).getBooleanValue("pending"), "there is no card to confirm yet");
        } else {
            assertTrue(saved.isEmpty(), "omitted and false flags must preserve legacy behavior");
        }
        assertEquals(MeetingStatusEnum.CREATED.getCode(), rooms.selectById(id).getStatus());
        assertTrue(jobs.isEmpty());
        assertTrue(calls.isEmpty());
        assertTrue(searched.isEmpty());
    }

    private long create(Boolean flag) throws Exception {
        JSONObject request = JSON.parseObject("{\"title\":\"需求与盈利展望\",\"creatorId\":1,\"maxRounds\":1,"
                + "\"workflowTemplateKey\":\"roundtable-v2\",\"members\":["
                + "{\"memberName\":\"甲\",\"modelType\":\"test-model\",\"persona\":\"需求分析\"},"
                + "{\"memberName\":\"乙\",\"modelType\":\"test-model\",\"persona\":\"盈利分析\"}]}");
        if (flag != null) request.put("requireIssueCardConfirmation", flag);
        JSONObject response = postJson("/api/meetings", request);
        assertOk(response);
        long id = response.getLongValue("data");
        created.add(id);
        return id;
    }

    // Seed a saved checkpoint so endpoint failures are independent of the runner's missing gate.
    private long pending() throws Exception {
        long id = create(null);
        rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
        store(id, GATE, JSON.parseObject("{\"enabled\":true}"));
        store(id, "ISSUE_CARD", JSON.parseObject(CARD));
        return id;
    }

    private long confirmedPaused() throws Exception {
        long id = pending();
        records.updatePayload(records.selectOne(id, GATE, 0L).getId(), confirmedGate().toJSONString());
        return id;
    }

    private JSONObject confirmedGate() {
        JSONObject gate = JSON.parseObject("{\"enabled\":true,\"confirmedAt\":1790812800000,\"changeCount\":0}");
        gate.put("originalCard", JSON.parseObject(CARD));
        return gate;
    }

    private void store(long id, String kind, Object payload) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(id);
        record.setMemberId(0L);
        record.setKind(kind);
        record.setPayload(JSON.toJSONString(payload));
        record.setRunEpoch(rooms.selectById(id).getRunEpoch());
        records.insert(record);
    }

    private JSONObject confirm(long id, JSONObject card) throws Exception {
        JSONObject request = new JSONObject();
        if (card != null) request.put("card", card);
        return postJson("/api/meetings/" + id + "/roundtable-v2/confirm-card", request);
    }

    private JSONObject postJson(String path, JSONObject request) throws Exception {
        var response = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(request.toJSONString())).andReturn().getResponse();
        assertEquals(200, response.getStatus(), path + " must be a mapped API endpoint");
        return JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JSONObject view(long id) throws Exception {
        var response = mvc.perform(get("/api/meetings/" + id + "/roundtable-v2")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        JSONObject envelope = JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        assertOk(envelope);
        return envelope.getJSONObject("data");
    }

    private JSONObject gateView(long id) throws Exception {
        JSONObject gate = view(id).getJSONObject("cardGate");
        assertNotNull(gate, "the view must expose the persisted gate to the frontend");
        assertTrue(gate.containsKey("pending"), "pending must distinguish a flag from a generated card");
        return gate;
    }

    private void startAndRun(long id) throws Exception {
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        runNext();
    }

    private void runNext() {
        assertEquals(1, jobs.size(), "exactly one meeting run must be scheduled");
        jobs.removeFirst().run();
        assertTrue(jobs.isEmpty());
    }

    private void assertResumed(long id, long epoch) {
        assertEquals(MeetingStatusEnum.IN_PROGRESS.getCode(), rooms.selectById(id).getStatus());
        assertEquals(epoch + 1, rooms.selectById(id).getRunEpoch(), "confirmation uses the normal start claim");
        assertEquals(1, jobs.size());
    }

    private void assertConfirmation(long id, JSONObject original, JSONObject edited, int count, long before) throws Exception {
        assertEquals(edited, storedCard(id));
        JSONObject audit = JSON.parseObject(records.selectOne(id, GATE, 0L).getPayload());
        assertEquals(original, audit.getJSONObject("originalCard"));
        assertEquals(count, audit.getInteger("changeCount"));
        Date confirmedAt = audit.getDate("confirmedAt");
        assertNotNull(confirmedAt, "confirmation time must be persisted");
        assertTrue(confirmedAt.getTime() >= before - 1000 && confirmedAt.getTime() <= System.currentTimeMillis() + 1000);
        JSONObject gate = gateView(id);
        assertFalse(gate.getBooleanValue("pending"));
        assertEquals(count, gate.getInteger("changeCount"));
        assertEquals(confirmedAt, gate.getDate("confirmedAt"));
        assertEquals(edited, view(id).getJSONObject("issueCard"));
    }

    private void assertEditedPrompts(String title, String label, String removedTitle) {
        for (String stage : List.of(MeetingCallContext.RESEARCH_PLAN, MeetingCallContext.DIVERGENCE)) {
            List<ModelCall> memberCalls = calls.stream().filter(call -> stage.equals(call.stage)).collect(Collectors.toList());
            assertEquals(2, memberCalls.size(), "both members see the confirmed card at " + stage);
            for (ModelCall call : memberCalls) {
                assertNotNull(call.memberId);
                assertTrue(call.prompt.contains(title), call.prompt);
                assertTrue(call.prompt.contains(label), call.prompt);
                assertFalse(call.prompt.contains(removedTitle), call.prompt);
            }
        }
    }

    private JSONObject storedCard(long id) {
        return JSON.parseObject(records.selectOne(id, "ISSUE_CARD", 0L).getPayload());
    }

    private JSONArray factQuestions(long id) {
        return new JSONArray(v2.view(id).getFacts().stream().map(raw -> ((JSONObject) raw).getString("question"))
                .collect(Collectors.toList()));
    }

    private Map<String, String> payloads(long id) {
        Map<String, String> payloads = new TreeMap<>();
        for (AiMeetingV2Record record : records.selectByMeetingId(id)) {
            payloads.put(record.getKind() + ":" + record.getMemberId(), record.getPayload());
        }
        return payloads;
    }

    private List<String> stages() {
        return calls.stream().map(call -> call.stage).collect(Collectors.toList());
    }

    private static void assertOk(JSONObject response) {
        assertEquals(200, response.getIntValue("code"), response.toJSONString());
    }

    private static String invalidate(JSONObject card, String kind) {
        JSONArray questions = card.getJSONArray("subQuestions");
        JSONArray options = questions.getJSONObject(0).getJSONArray("options");
        switch (kind) {
            case "question-count": card.put("subQuestions", new JSONArray()); return "子问题必须是 2–4 个";
            case "question-title": questions.getJSONObject(0).put("title", " ");
                return "第 1 个子问题缺少唯一的 id 或标题";
            case "duplicate-question": questions.getJSONObject(1).put("id", "Q1");
                return "第 2 个子问题缺少唯一的 id 或标题";
            case "option-count": questions.getJSONObject(0).put("options", new JSONArray());
                return "子问题 Q1 的选项必须是 2–4 个";
            case "option-label": options.getJSONObject(0).put("label", " ");
                return "子问题 Q1 的选项缺少唯一的 id 或说明";
            case "duplicate-option": options.getJSONObject(1).put("id", "A");
                return "子问题 Q1 的选项缺少唯一的 id 或说明";
            case "non-answer": options.getJSONObject(0).put("label", "信息不足");
                return "子问题 Q1 的选项「信息不足」不是一个可以选边的判断，不要设置信息不足、难以判断之类的选项";
            case "evidence-count": card.put("evidenceQuestions", List.of("一", "二", "三", "四", "五", "六", "七", "八", "九"));
                return "取证题不能超过 8 道";
            case "blank-evidence": card.getJSONArray("evidenceQuestions").set(0, " "); return "取证题不能为空";
            default: throw new AssertionError(kind);
        }
    }

    private static String answer(JSONObject card) {
        JSONArray answers = new JSONArray();
        for (Object raw : card.getJSONArray("subQuestions")) {
            JSONObject item = JSON.parseObject("{\"optionId\":\"A\",\"reasons\":[{\"text\":\"公开资料支持改善\","
                    + "\"factIds\":[\"F-1\"],\"use\":\"依据\"}],\"falsifier\":\"若需求下降则判断失效\"}");
            item.put("questionId", ((JSONObject) raw).getString("id"));
            answers.add(item);
        }
        JSONObject result = new JSONObject();
        result.put("answers", answers);
        return result.toJSONString();
    }

    private static MeetingReviewedEvidenceService.ReviewedEvidence evidence(String requestId, String question, String asOf) {
        JSONObject packet = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\",\"status\":\"CROSS_CHECKED\","
                + "\"audit\":{\"reviewCalls\":1,\"trail\":[{\"phase\":\"search\",\"status\":\"FOUND\",\"searchCount\":1,"
                + "\"ids\":[\"fact\"],\"links\":[\"https://example.org/source\"]},"
                + "{\"phase\":\"review\",\"id\":\"fact\",\"verdict\":\"PASS\",\"reviewerVerdict\":\"PASS\",\"searchCount\":1,"
                + "\"links\":[\"https://example.org/review\"]}]},\"claims\":[{\"id\":\"fact\",\"statement\":\"公开资料支持改善\","
                + "\"sourceUrls\":[\"https://example.org/source\"],\"reviewLinks\":[\"https://example.org/review\"],"
                + "\"reviewMethod\":\"TWO_ISOLATED_DEEPSEEK_SEARCHES\"}]}");
        packet.put("requestId", requestId);
        packet.put("question", question);
        packet.put("asOf", asOf);
        return MeetingReviewedEvidenceService.acceptPacket(packet, requestId, question);
    }

    private static final class ModelCall {
        final String stage;
        final Long memberId;
        final String prompt;
        ModelCall(String stage, Long memberId, String prompt) {
            this.stage = stage;
            this.memberId = memberId;
            this.prompt = prompt;
        }
    }
}
