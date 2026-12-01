package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.config.MeetingReviewedSearchLedgerSchemaInitializer;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.dao.AiWorkflowRunMapper;
import com.aimeeting.room.dto.MeetingCreateRequest;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.aimeeting.room.service.ai.WebSearchService;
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
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import static com.aimeeting.room.service.ApiEvidenceSearchConfigurationFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real start/resume, API search, workflow reasons and H2 checkpoints; no application server. */
@SpringBootTest(classes = RoundtableV2ApiConfigurationIntegrationTest.PersistenceOnly.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:c1-configuration;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "AI_MEETING_REVIEWED_SEARCH_ENABLED=true", "AI_MEETING_REVIEWED_SEARCH_PROVIDER=api",
        "AI_MEETING_REVIEWED_SEARCH_URL=http://127.0.0.1:1/webhook", "AI_MEETING_REVIEWED_SEARCH_TOKEN=local-token",
        "AI_MEETING_API_SEARCH_ENGINE=gpt", "AI_MEETING_API_SEARCH_BASE=http://127.0.0.1:1",
        "AI_MEETING_API_SEARCH_SIDE_A=side-a-id", "AI_MEETING_API_SEARCH_SIDE_A_NAME=",
        "AI_MEETING_API_SEARCH_SIDE_B=side-b-id", "AI_MEETING_API_SEARCH_SIDE_B_NAME=",
        "AI_MEETING_API_SEARCH_MODEL=search-id"})
@ActiveProfiles("smoketest")
class RoundtableV2ApiConfigurationIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    @Import({RoundtableV2Service.class, MeetingRoomService.class, MeetingWorkflowService.class,
            MeetingReviewedSearchLedgerService.class, MeetingReviewedEvidenceService.class,
            ApiEvidenceSearch.class, SourceDocumentFetcher.class, AiModelProperties.class})
    static class PersistenceOnly {
        @Bean
        MeetingReviewedSearchLedgerSchemaInitializer meetingReviewedSearchLedgerSchemaInitializer(DataSource dataSource) {
            return new MeetingReviewedSearchLedgerSchemaInitializer(dataSource, true);
        }
    }

    private static final String CARD = "{\"topic\":\"市场展望\",\"horizon\":\"三个月\",\"horizonTradingDays\":60,"
            + "\"asOf\":\"2026-10-25\",\"subQuestions\":["
            + "{\"id\":\"Q1\",\"title\":\"需求\",\"options\":[{\"id\":\"A\",\"label\":\"改善\"},{\"id\":\"B\",\"label\":\"下降\"}]},"
            + "{\"id\":\"Q2\",\"title\":\"成本\",\"options\":[{\"id\":\"A\",\"label\":\"减轻\"},{\"id\":\"B\",\"label\":\"加重\"}]}],"
            + "\"evidenceQuestions\":[]}";
    private static final String SECOND_QUESTION = "【当日】【市场】2026-10-23美元指数尾盘水平是多少？";

    @Autowired private MeetingRoomService roomService;
    @Autowired private RoundtableV2Service v2;
    @Autowired private MeetingWorkflowService workflow;
    @Autowired private MeetingReviewedEvidenceService reviewed;
    @Autowired private MeetingReviewedSearchLedgerService ledger;
    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingMemberMapper members;
    @Autowired private AiMeetingV2RecordMapper records;
    @Autowired private AiWorkflowRunMapper runs;
    @MockBean private ModelRegistryStore registry;
    @MockBean private MeetingOrchestratorService model;
    @MockBean private WebSearchService webSearch;
    @MockBean private MeetingReviewedFinalizationWriter writer;
    @MockBean private MeetingReviewedTurnSkipService turnSkips;
    @MockBean private MeetingReviewedSearchProgressService searchProgress;
    @MockBean private MeetingReviewedOpinionWriter opinionWriter;
    @MockBean private MeetingDebateService debate;
    @MockBean private MeetingConsensusService consensus;
    @MockBean private MeetingScoreService scores;
    @MockBean private NotificationService notifications;
    @MockBean(name = "meetingExecutor") private ExecutorService executor;

    private ApiEvidenceSearchConfigurationFixture api;
    private final List<Long> created = new ArrayList<>();
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private final List<String> stages = new ArrayList<>();
    private JSONObject card;
    private String breakDuringResearch;
    private boolean registryChanged;

    @BeforeEach
    void setUp() throws IOException {
        api = new ApiEvidenceSearchConfigurationFixture();
        card = JSON.parseObject(CARD);
        card.put("evidenceQuestions", List.of(QUESTION, SECOND_QUESTION));
        when(registry.getByModelId(anyString())).thenAnswer(invocation -> api.resolve(invocation.getArgument(0)));
        ReflectionTestUtils.setField(reviewed, "provider", "api");
        ReflectionTestUtils.setField(reviewed, "endpoint", api.base() + "/webhook");
        ReflectionTestUtils.setField(v2, "modelRetryWaitMs", 0L);
        ReflectionTestUtils.setField(v2, "evidenceRetryWaitsMs", new long[]{0L});
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            jobs.addLast(invocation.getArgument(0));
            return CompletableFuture.completedFuture(null);
        });
        when(model.resolveMeetingModelType(anyLong())).thenReturn("test-model");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class)))
                .thenAnswer(invocation -> {
                    String stage = MeetingCallContext.current().stage;
                    stages.add(stage);
                    switch (stage) {
                        case MeetingCallContext.ISSUE_CARD: return card.toJSONString();
                        case MeetingCallContext.RESEARCH_PLAN:
                            if (breakDuringResearch != null && !registryChanged) {
                                invalidate(breakDuringResearch);
                                registryChanged = true;
                                return new JSONObject().fluentPut("questions", List.of(QUESTION, SECOND_QUESTION)).toJSONString();
                            }
                            return "{\"questions\":[]}";
                        case MeetingCallContext.DIVERGENCE:
                        case MeetingCallContext.REESTIMATE: return answer();
                        case MeetingCallContext.RED_TEAM: return "若后续需求转弱，原判断失效。";
                        default: throw new AssertionError("Unexpected model stage: " + stage);
                    }
                });
    }

    @AfterEach
    void cleanup() {
        jobs.clear();
        if (api != null) api.close();
        for (Long id : created) {
            ledger.deleteByMeetingId(id);
            records.deleteByMeetingId(id);
            workflow.purgeWorkflowAndTrackingData(id);
            members.deleteByMeetingId(id);
            rooms.deleteById(id);
        }
    }

    @ParameterizedTest(name = "start: {0}")
    @ValueSource(strings = {"side-a", "side-b", "search-model", "same-model"})
    void invalidApiConfigurationPausesBeforeAnyEvidenceIsQueued(String invalid) {
        invalidate(invalid);
        long id = create();

        startAndRun(id);

        assertAll(
                () -> assertPausedWithReason(id, invalid),
                () -> assertNoEvidence(id),
                () -> assertTrue(api.requests.isEmpty(), "preflight must not probe any HTTP endpoint"),
                () -> assertEquals(0, api.searches.get()),
                () -> assertFalse(stages.contains(MeetingCallContext.RESEARCH_PLAN)));
    }

    @ParameterizedTest(name = "resume and repair: {0}")
    @ValueSource(strings = {"side-a", "side-b", "search-model", "same-model"})
    void pausedMeetingRechecksConfigurationAndProceedsAfterRepair(String invalid) {
        long id = pausedCheckpoint();
        invalidate(invalid);

        startAndRun(id);

        // Check repair even if the old runner already polluted the ledger during the invalid resume.
        assertAll(
                () -> assertAll(
                        () -> assertPausedWithReason(id, invalid),
                        () -> assertNoEvidence(id),
                        () -> assertTrue(api.requests.isEmpty())),
                () -> {
                    startAndRun(id);
                    assertAll(
                            () -> assertPausedWithReason(id, invalid),
                            () -> assertNoEvidence(id),
                            () -> assertTrue(api.requests.isEmpty()));
                },
                () -> {
                    api.put("side-a-id", SONNET, "a");
                    api.put("side-b-id", SOL, "b");
                    api.put("search-id", "gpt-search-fixture", "search");
                    assertDoesNotThrow(() -> roomService.startMeeting(id));
                    runJobs();
                    assertAll(
                            () -> assertNotEquals(5, rooms.selectById(id).getStatus()),
                            () -> assertTrue(runs.selectByMeetingId(id).getBlockedReason() == null
                                    || runs.selectByMeetingId(id).getBlockedReason().isBlank()),
                            () -> assertTrue(api.searches.get() > 0, "repair must reach the local search endpoint"),
                            () -> assertEquals(2, v2.view(id).getFacts().size()),
                            () -> assertTrue(v2.view(id).getFacts().stream()
                                    .allMatch(raw -> "F".equals(((JSONObject) raw).getString("tier"))),
                                    "repair must search both questions rather than reuse a rejected gap"),
                            () -> assertTrue(stages.contains(MeetingCallContext.RESEARCH_PLAN)));
                });
    }

    @Test
    void fixingTheConfigurationOfAnActuallyBlockedStartAllowsResume() {
        long id = create();
        invalidate("side-a");
        startAndRun(id);
        assertPausedWithReason(id, "side-a");
        assertNoEvidence(id);

        api.put("side-a-id", SONNET, "a");
        assertDoesNotThrow(() -> roomService.startMeeting(id));
        runJobs();

        assertAll(
                () -> assertNotEquals(5, rooms.selectById(id).getStatus()),
                () -> assertNull(runs.selectByMeetingId(id).getBlockedReason()),
                () -> assertEquals(6, api.searches.get(), "two questions each searched by both sides and the reviewer"),
                () -> assertEquals(2, v2.view(id).getFacts().size()),
                () -> assertTrue(v2.view(id).getFacts().stream()
                        .allMatch(raw -> "F".equals(((JSONObject) raw).getString("tier")))));
    }

    @Test
    void resumeChecksConfigurationEvenWhenTheFactBaseIsAlreadySaved() {
        long id = pausedCheckpoint();
        store(id, "FACT_BASE", new JSONArray());
        invalidate("side-b");

        startAndRun(id);

        assertAll(
                () -> assertPausedWithReason(id, "side-b"),
                () -> assertEquals("[]", records.selectOne(id, "FACT_BASE", 0L).getPayload()),
                () -> assertTrue(v2.view(id).getResearch().isEmpty()),
                () -> assertTrue(ledger.listGapsByMeetingId(id).isEmpty()),
                () -> assertTrue(api.requests.isEmpty()),
                () -> assertTrue(stages.isEmpty(), "resuming must check before member research, even with a saved fact base"));
    }

    @ParameterizedTest(name = "registry changes during research: {0}")
    @ValueSource(strings = {"side-a", "side-b", "search-model", "same-model"})
    void configurationRefusalInsideResearchPausesInsteadOfCreatingAGap(String invalid) {
        card.put("evidenceQuestions", List.of());
        breakDuringResearch = invalid;
        long id = create();

        startAndRun(id);

        assertTrue(registryChanged, "valid preflight must reach the research planner before the registry changes");
        assertAll(
                () -> assertPausedWithReason(id, invalid),
                () -> assertTrue(v2.view(id).getFacts().isEmpty(), "a configuration refusal is never a G-tier fact"),
                () -> assertTrue(v2.view(id).getAnswers().isEmpty(), "members cannot answer after configuration refusal"),
                () -> assertTrue(api.requests.isEmpty()),
                () -> assertEquals(0, api.searches.get()),
                () -> assertTrue(ledger.listGapsByMeetingId(id).stream().allMatch(gap ->
                        MeetingReviewedSearchLedgerService.PENDING.equals(gap.getStatus()) && gap.getPacketJson() == null),
                        "only a retryable pending identity may remain; no rejected gap or accepted packet"),
                () -> assertTrue(ledger.listGapsByMeetingId(id).stream()
                        .noneMatch(gap -> SECOND_QUESTION.equals(gap.getExactQuestion())), "stop before the next question"));
    }

    @Test
    void nonApiProviderStartsAndSearchesWithoutResolvingApiModels() {
        api.entries.clear();
        ReflectionTestUtils.setField(reviewed, "provider", "n8n");
        long id = create();
        clearInvocations(registry);

        assertDoesNotThrow(() -> roomService.startMeeting(id));
        runJobs();

        assertAll(
                () -> assertNotEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(id).getStatus()),
                () -> assertNull(runs.selectByMeetingId(id).getBlockedReason()),
                () -> assertEquals(2, api.webhooks.get()),
                () -> assertEquals(0, api.searches.get()),
                () -> assertEquals(2, v2.view(id).getFacts().size()),
                () -> assertTrue(stages.contains(MeetingCallContext.RESEARCH_PLAN)),
                () -> verifyNoInteractions(registry));
    }

    @Test
    void validApiConfigurationSearchesAndPersistsFacts() {
        long id = create();

        assertDoesNotThrow(() -> roomService.startMeeting(id));
        runJobs();

        assertAll(
                () -> assertNotEquals(5, rooms.selectById(id).getStatus()),
                () -> assertNull(runs.selectByMeetingId(id).getBlockedReason()),
                () -> assertEquals(6, api.searches.get()),
                () -> assertEquals(0, api.webhooks.get()),
                () -> assertEquals(2, v2.view(id).getFacts().size()),
                () -> assertTrue(v2.view(id).getFacts().stream()
                        .allMatch(raw -> "F".equals(((JSONObject) raw).getString("tier")))),
                () -> assertEquals(2, ledger.listGapsByMeetingId(id).size()),
                () -> assertTrue(ledger.listGapsByMeetingId(id).stream()
                        .allMatch(gap -> MeetingReviewedSearchLedgerService.CROSS_CHECKED.equals(gap.getStatus()))));
    }

    private void invalidate(String invalid) {
        switch (invalid) {
            case "side-a": api.entries.remove("side-a-id"); break;
            case "side-b": api.entries.remove("side-b-id"); break;
            case "search-model": api.entries.remove("search-id"); break;
            case "same-model": api.put("side-a-id", SOL, "a"); break;
            default: throw new AssertionError(invalid);
        }
    }

    private long create() {
        MeetingCreateRequest request = JSON.parseObject("{\"title\":\"市场展望\",\"creatorId\":1,\"maxRounds\":1,"
                + "\"workflowTemplateKey\":\"roundtable-v2\",\"members\":["
                + "{\"memberName\":\"甲\",\"modelType\":\"test-model\",\"persona\":\"需求分析\"},"
                + "{\"memberName\":\"乙\",\"modelType\":\"test-model\",\"persona\":\"成本分析\"}]}", MeetingCreateRequest.class);
        long id = roomService.createMeeting(request);
        created.add(id);
        return id;
    }

    private long pausedCheckpoint() {
        long id = create();
        rooms.updateStatus(id, MeetingStatusEnum.PAUSED.getCode());
        workflow.markReviewedEvidenceBlocked(id, "审核搜索配置待修复，会议暂停");
        store(id, "ISSUE_CARD", card);
        return id;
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

    private void startAndRun(long id) {
        try {
            roomService.startMeeting(id);
        } catch (RuntimeException refused) {
            assertEquals(5, rooms.selectById(id).getStatus(), "a synchronous refusal must also persist PAUSED: " + refused);
        }
        runJobs();
    }

    private void runJobs() {
        assertTrue(jobs.size() <= 1, "one start schedules at most one runner");
        if (!jobs.isEmpty()) jobs.removeFirst().run();
        assertTrue(jobs.isEmpty());
    }

    private void assertNoEvidence(long id) {
        assertAll(
                () -> assertTrue(ledger.listGapsByMeetingId(id).isEmpty(), "no per-question ledger row before valid configuration"),
                () -> assertNull(records.selectOne(id, "FACT_BASE", 0L), "no fact-base checkpoint before valid configuration"),
                () -> assertTrue(v2.view(id).getFacts().isEmpty()),
                () -> assertTrue(v2.view(id).getResearch().isEmpty()),
                () -> assertTrue(v2.view(id).getAnswers().isEmpty()));
    }

    private void assertPausedWithReason(long id, String invalid) {
        assertEquals(5, rooms.selectById(id).getStatus(), "invalid API configuration must pause the meeting");
        String reason = runs.selectByMeetingId(id).getBlockedReason();
        assertNotNull(reason, "ai_workflow_run.blocked_reason must explain the pause");
        assertTrue(reason.matches("(?s).*[\\u4e00-\\u9fff].*"), "reason must be Chinese: " + reason);
        if ("same-model".equals(invalid)) {
            assertTrue(namesSide(reason, "A") && namesSide(reason, "B"), "name both duplicate sides: " + reason);
            assertTrue(reason.contains("相同") || reason.contains("同一") || reason.contains("重复"), reason);
        } else {
            boolean named = "search-model".equals(invalid)
                    ? reason.contains("搜索模型") || reason.contains("检索模型")
                    : namesSide(reason, "side-a".equals(invalid) ? "A" : "B");
            assertTrue(named,
                    "identify the unresolved side/search model: " + reason);
            assertTrue(reason.matches("(?s).*(未.*(?:找到|注册|配置)|无法.*(?:解析|找到)|不存在|找不到|缺失|缺少).*"),
                    "explain that the model cannot be resolved: " + reason);
        }
    }

    private static boolean namesSide(String reason, String side) {
        return reason.matches("(?s).*(?<![A-Za-z])" + side + "(?![A-Za-z]).*");
    }

    private String answer() {
        JSONArray answers = new JSONArray();
        for (Object raw : card.getJSONArray("subQuestions")) {
            answers.add(new JSONObject().fluentPut("questionId", ((JSONObject) raw).getString("id"))
                    .fluentPut("optionId", "A").fluentPut("reasons", List.of(reason()))
                    .fluentPut("falsifier", "若需求下降则判断失效"));
        }
        return new JSONObject().fluentPut("answers", answers).toJSONString();
    }

    private JSONObject reason() {
        return new JSONObject().fluentPut("text", "需求可能改善").fluentPut("factIds", List.of()).fluentPut("use", "依据");
    }
}
