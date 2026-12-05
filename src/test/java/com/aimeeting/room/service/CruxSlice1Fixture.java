package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.config.MeetingReviewedSearchLedgerSchemaInitializer;
import com.aimeeting.room.config.RoundtableV2ModelCallSchemaInitializer;
import com.aimeeting.room.controller.MeetingController;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** H2 and real persistence/finalization, with in-process model and evidence boundaries. */
@SpringBootTest(classes = CruxSlice1Fixture.PersistenceOnly.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.datasource.url=jdbc:h2:mem:crux-slice1;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "AI_MEETING_REVIEWED_SEARCH_ENABLED=true"})
@ActiveProfiles("smoketest")
// Declared directly so Spring Boot's test type filter sees a test class and keeps PersistenceOnly out of other tests' scans.
@ExtendWith(SpringExtension.class)
abstract class CruxSlice1Fixture {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    @Import({RoundtableV2Service.class, MeetingRoomService.class, MeetingReviewedSearchLedgerService.class,
            MeetingReviewedFinalizationWriter.class, RoundtableV2ModelCallService.class,
            RoundtableV2ModelCallSchemaInitializer.class, AiModelProperties.class})
    static class PersistenceOnly {
        @Bean
        MeetingReviewedSearchLedgerSchemaInitializer meetingReviewedSearchLedgerSchemaInitializer(DataSource dataSource) {
            return new MeetingReviewedSearchLedgerSchemaInitializer(dataSource, true);
        }
    }

    static final String BLIND = "crux-blind-answer";
    static final String REWRITE = "crux-blind-rewrite";
    static final String SHADOW = "shadow-card-vote";
    static final String SHADOW_REWRITE = "shadow-card-vote-rewrite";
    static final String MODE = "MEETING_MODE";
    static final String CARD_ANSWER = "CARD_ANSWER";

    @Autowired RoundtableV2Service v2;
    @Autowired MeetingRoomService roomService;
    @Autowired AiMeetingRoomMapper rooms;
    @Autowired AiMeetingMemberMapper members;
    @Autowired AiMeetingV2RecordMapper records;
    @Autowired MeetingReviewedSearchLedgerService ledger;
    @Autowired ApplicationContext context;
    @MockBean MeetingOrchestratorService model;
    @MockBean MeetingReviewedEvidenceService search;
    @MockBean MeetingDomain domain;
    @MockBean MeetingWorkflowService workflow;
    @MockBean MeetingReviewedTurnSkipService turnSkips;
    @MockBean MeetingReviewedSearchProgressService searchProgress;
    @MockBean MeetingReviewedOpinionWriter opinionWriter;
    @MockBean MeetingDebateService debate;
    @MockBean MeetingConsensusService consensus;
    @MockBean MeetingScoreService scores;
    @MockBean NotificationService notifications;
    @MockBean(name = "meetingExecutor") ExecutorService executor;

    final List<Long> created = new ArrayList<>();
    final List<Call> calls = new ArrayList<>();
    final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    MockMvc mvc;
    JSONObject card = object("issue-card.json");
    JSONObject outcome = object("outcome.json");
    Function<Call, String> reply = this::defaultReply;
    Consumer<Call> onCall = call -> { };
    boolean chinese;

    @BeforeEach
    void setUpCruxFixture() {
        MeetingController controller = new MeetingController();
        ReflectionTestUtils.setField(controller, "meetingRoomService", roomService);
        ReflectionTestUtils.setField(controller, "roundtableV2Service", v2);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        when(workflow.isRoundtableV2Workflow(anyLong())).thenReturn(true);
        when(search.isEnabled()).thenReturn(true);
        when(search.search(anyString(), anyString(), anyString(), anyLong()))
                .thenThrow(new AssertionError("This fixture must never request external evidence"));
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            jobs.addLast(invocation.getArgument(0));
            return CompletableFuture.completedFuture(null);
        });
        when(domain.appliesTo(any())).thenReturn(true);
        when(domain.issueCardHint()).thenReturn("");
        doAnswer(invocation -> {
            JSONObject raw = invocation.getArgument(0);
            JSONObject normalized = invocation.getArgument(1);
            if (raw.containsKey("priceSeries")) normalized.put("priceSeries", raw.getString("priceSeries"));
            return null;
        }).when(domain).normalizeIssueCard(any(), any());
        when(domain.evidence(any())).thenAnswer(invocation ->
                new MeetingDomain.DomainEvidence(List.of(), outcome));
        when(model.resolveMeetingModelType(anyLong())).thenReturn("fixture-moderator");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class)))
                .thenAnswer(invocation -> {
                    MeetingCallContext.Frame frame = MeetingCallContext.current();
                    assertNotNull(frame, "every call must have stage and meeting attribution");
                    Call call = new Call(frame.meetingId, frame.memberId, frame.stage,
                            invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
                    calls.add(call);
                    onCall.accept(call);
                    call.raw = reply.apply(call);
                    return call.raw;
                });
        configure(v2);
    }

    @AfterEach
    void cleanUpCruxFixture() {
        jobs.clear();
        for (Long id : created) {
            v2.deleteByMeetingId(id);
            ledger.deleteByMeetingId(id);
            members.deleteByMeetingId(id);
            rooms.deleteById(id);
        }
        assertNull(MeetingCallContext.current());
    }

    long create(String mode) throws Exception {
        JSONObject response = postJson("/api/meetings", request(mode));
        assertOk(response);
        return response.getLongValue("data");
    }

    JSONObject request(String mode) {
        JSONObject request = JSON.parseObject("{\"creatorId\":1,\"maxRounds\":1,"
                + "\"workflowTemplateKey\":\"roundtable-v2\",\"members\":["
                + "{\"memberName\":\"甲\",\"modelType\":\"fixture-甲\",\"persona\":\"宏观分析\"},"
                + "{\"memberName\":\"乙\",\"modelType\":\"fixture-乙\",\"persona\":\"需求分析\"},"
                + "{\"memberName\":\"丙\",\"modelType\":\"fixture-丙\",\"persona\":\"交易分析\"}]}");
        request.put("title", card.getString("topic"));
        if (mode != null) request.put("discussionMode", mode);
        return request;
    }

    // Seed a persisted mode to exercise the runner independently of the missing create switch.
    long seededCrux() throws Exception {
        long id = create(null);
        store(id, MODE, 0L, JSON.parseObject("{\"discussionMode\":\"CRUX\"}"));
        seedInputs(id, visibleFacts());
        chinese = true;
        return id;
    }

    void seedInputs(long id, JSONArray facts) {
        store(id, "ISSUE_CARD", 0L, card);
        store(id, "FACT_BASE", 0L, facts);
        if (outcome != null) store(id, "OUTCOME_Q", 0L, outcome);
    }

    JSONArray visibleFacts() {
        JSONArray facts = JSON.parseArray(resource("visible-facts.json"));
        for (Object raw : facts) {
            JSONObject fact = (JSONObject) raw;
            fact.put("tier", fact.getString("id").substring(0, 1));
        }
        return facts;
    }

    void store(long id, String kind, long memberId, Object payload) {
        AiMeetingV2Record row = new AiMeetingV2Record();
        row.setMeetingId(id);
        row.setMemberId(memberId);
        row.setKind(kind);
        row.setRunEpoch(rooms.selectById(id).getRunEpoch());
        row.setPayload(JSON.toJSONString(payload));
        records.insert(row);
    }

    JSONObject record(long id, String kind, long memberId) {
        AiMeetingV2Record row = records.selectOne(id, kind, memberId);
        assertNotNull(row, "missing " + kind + " for member " + memberId);
        return JSON.parseObject(row.getPayload());
    }

    List<AiMeetingMember> seats(long id) { return members.selectByMeetingId(id); }

    void startAndRun(long id) throws Exception {
        assertOk(postJson("/api/meetings/" + id + "/start", new JSONObject()));
        assertEquals(1, jobs.size());
        jobs.removeFirst().run();
        assertTrue(jobs.isEmpty());
    }

    RoundtableV2Service freshService() {
        RoundtableV2Service fresh = context.getAutowireCapableBeanFactory().createBean(RoundtableV2Service.class);
        configure(fresh);
        return fresh;
    }

    private void configure(RoundtableV2Service service) {
        ReflectionTestUtils.setField(service, "modelRetryWaitMs", 0L);
        ReflectionTestUtils.setField(service, "evidenceRetryWaitsMs", new long[0]);
    }

    JSONObject postJson(String path, JSONObject body) throws Exception {
        var response = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(body.toJSONString())).andReturn().getResponse();
        assertEquals(200, response.getStatus(), "mapped API: " + path);
        JSONObject result = JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        if (path.equals("/api/meetings") && result.getIntValue("code") == 200) {
            created.add(result.getLongValue("data"));
        }
        return result;
    }

    JSONObject apiView(long id) throws Exception {
        var response = mvc.perform(get("/api/meetings/" + id + "/roundtable-v2")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        JSONObject result = JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        assertOk(result);
        return result.getJSONObject("data");
    }

    static void assertOk(JSONObject response) {
        assertEquals(200, response.getIntValue("code"), response.toJSONString());
    }

    List<Call> captured(long id, String stage) {
        return calls.stream().filter(c -> c.meetingId == id && stage.equals(c.stage)).collect(Collectors.toList());
    }

    String defaultReply(Call call) {
        switch (call.stage) {
            case "issue_card": return card.toJSONString();
            case "research_plan": return "{\"questions\":[]}";
            case BLIND:
            case REWRITE: return resource("part1b/blind-M1-attempt1.txt");
            case SHADOW: return shadow(call.memberId);
            case "crux-peer-review": {
                LinkedHashSet<String> targets = new LinkedHashSet<>();
                Matcher target = Pattern.compile("M\\d+-(?:O|D\\d+)").matcher(call.prompt);
                while (target.find()) targets.add(target.group());
                assertFalse(targets.isEmpty(), "review prompt must name its targets");
                return targets.stream().map(id -> "【审查 " + id + "】结论：没问题")
                        .collect(Collectors.joining("\n\n"));
            }
            case "divergence":
            case "divergence_rewrite":
                return chinese ? resource("part1b/blind-M1-attempt1.txt") : legacyAnswer();
            case "reestimate": return legacyAnswer();
            case "red_team": return "若公开资料失效，应重新判断。";
            default: throw new AssertionError("Unexpected model stage: " + call.stage);
        }
    }

    String shadow(long memberId) {
        return "【Q1】选 B\n理由：影子理由甲-" + memberId
                + "，公开资料存在不确定性。\n【Q2】选 A\n理由：影子理由乙-" + memberId + "，仍有需求支撑。";
    }

    String legacyAnswer() {
        JSONArray answers = new JSONArray();
        for (Object raw : card.getJSONArray("subQuestions")) {
            JSONObject answer = JSON.parseObject("{\"optionId\":\"A\",\"reasons\":["
                    + "{\"text\":\"公开资料支持判断\",\"factIds\":[\"F-1\"],\"use\":\"依据\"}],"
                    + "\"falsifier\":\"若资料失效则重新判断\"}");
            answer.put("questionId", ((JSONObject) raw).getString("id"));
            answers.add(answer);
        }
        if (outcome != null) answers.add(JSON.parseObject("{\"questionId\":\"OUTCOME\","
                + "\"probabilities\":{\"A\":0.05,\"B\":0.23,\"C\":0.38,\"D\":0.28,\"E\":0.06},"
                + "\"reasons\":[{\"text\":\"公开资料支持判断\",\"factIds\":[\"F-1\"],\"use\":\"依据\"}],"
                + "\"falsifier\":\"若资料失效则重新判断\"}"));
        JSONObject root = new JSONObject(true);
        root.put("answers", answers);
        return root.toJSONString();
    }

    void assertStoredCalls(long id) {
        List<AiMeetingV2ModelCall> saved = v2.modelCalls(id, null, null);
        List<Call> captured = calls.stream().filter(c -> c.meetingId == id).collect(Collectors.toList());
        assertEquals(captured.size(), saved.size(), "every provider attempt must use the slice 0 stored path");
        for (int i = 0; i < captured.size(); i++) {
            Call call = captured.get(i);
            AiMeetingV2ModelCall row = saved.get(i);
            assertEquals(i + 1L, row.getSequenceNumber());
            assertEquals(call.stage, row.getStage());
            assertEquals(call.memberId, row.getMemberId());
            assertEquals(call.model, row.getModel());
            assertEquals(call.system, row.getSystemText());
            assertEquals(call.prompt, row.getPromptText());
            assertEquals(call.raw, row.getRawReply());
            assertEquals("ok", row.getStatus());
        }
    }

    static JSONObject object(String path) { return JSON.parseObject(resource(path)); }

    static String resource(String path) {
        try (InputStream stream = CruxSlice1Fixture.class.getResourceAsStream("/crux-slice1/" + path)) {
            assertNotNull(stream, "missing classpath fixture " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) { throw new AssertionError(failure); }
    }

    static final class Call {
        final long meetingId;
        final Long memberId;
        final String stage, model, system, prompt;
        String raw;
        Call(long meetingId, Long memberId, String stage, String model, String system, String prompt) {
            this.meetingId = meetingId;
            this.memberId = memberId;
            this.stage = stage;
            this.model = model;
            this.system = system;
            this.prompt = prompt;
        }
    }
}
