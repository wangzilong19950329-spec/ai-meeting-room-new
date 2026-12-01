package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.dao.MeetingReviewedSearchLedgerMapper;
import com.aimeeting.room.dto.RoundtableV2ViewVO;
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
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.aimeeting.room.service.ApiEvidenceSearchCaliberTest.assertQuestionCaliber;
import static com.aimeeting.room.service.EvidenceCaliberFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Public runner and view, real H2 records and local HTTP evidence; no application server. */
@SpringBootTest(classes = RoundtableV2CaliberIntegrationTest.PersistenceOnly.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:c2-caliber;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@ActiveProfiles("smoketest")
class RoundtableV2CaliberIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    static class PersistenceOnly { }

    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingMemberMapper members;
    @Autowired private AiMeetingV2RecordMapper records;
    @Autowired private MeetingReviewedSearchLedgerMapper gaps;
    private final MeetingOrchestratorService model = mock(MeetingOrchestratorService.class);
    private final List<JSONObject> modelCalls = new ArrayList<>();
    private EvidenceCaliberFixture api;
    private RoundtableV2Service service;
    private MeetingReviewedSearchLedgerService ledger;
    private Long meetingId;
    private AiMeetingMember member;
    private JSONObject card;
    private JSONObject plannedQuestion;
    private boolean planned;
    private boolean suggestReuse;

    @BeforeEach
    void setUp() throws IOException {
        api = new EvidenceCaliberFixture();
        api.answers(yieldAnswer(false, false), yieldAnswer(false, false));
        api.confirm(yieldAnswer(false, false));
        ledger = new MeetingReviewedSearchLedgerService(gaps);
        AiMeetingRoom room = new AiMeetingRoom();
        room.setTitle("取证口径测试");
        room.setCreatorId(1L);
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        room.setMaxRounds(1);
        room.setCurrentRound(0);
        rooms.insert(room);
        meetingId = room.getId();
        member = new AiMeetingMember();
        member.setMeetingId(meetingId);
        member.setMemberName("甲");
        member.setModelType("test-model");
        member.setPersona("核对市场数据");
        member.setRole(0);
        member.setTotalScore(0);
        members.insert(member);
        card = JSON.parseObject("{\"topic\":\"市场展望\",\"horizon\":\"三个月\",\"asOf\":\"2026-12-01\","
                + "\"subQuestions\":[{\"id\":\"Q1\",\"title\":\"需求\",\"options\":[{\"id\":\"A\",\"label\":\"改善\"},"
                + "{\"id\":\"B\",\"label\":\"下降\"}]},{\"id\":\"Q2\",\"title\":\"成本\",\"options\":["
                + "{\"id\":\"A\",\"label\":\"减轻\"},{\"id\":\"B\",\"label\":\"加重\"}]}],\"evidenceQuestions\":[]}");
        when(model.resolveMeetingModelType(meetingId)).thenReturn("test-model");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class))).thenAnswer(call -> {
            String stage = MeetingCallContext.current().stage;
            modelCalls.add(obj("stage", stage, "prompt", call.getArgument(2)));
            switch (stage) {
                case MeetingCallContext.ISSUE_CARD: return card.toJSONString();
                case MeetingCallContext.RESEARCH_PLAN:
                    if (planned || plannedQuestion == null) return "{\"questions\":[]}";
                    planned = true;
                    return obj("questions", List.of(plannedQuestion)).toJSONString();
                case MeetingCallContext.RESEARCH_MATCH:
                    return suggestReuse ? "{\"matches\":[{\"index\":1,\"factIds\":[\"F-1\"]}]}" : "{\"matches\":[]}";
                default:
                    // The research checkpoint is the end of this test's slice.
                    throw new ModelCallFailed("http_503", "测试在研究完成后停止作答");
            }
        });
        service = newService();
    }

    @AfterEach
    void cleanup() {
        if (api != null) api.close();
        if (meetingId != null) {
            ledger.deleteByMeetingId(meetingId);
            records.deleteByMeetingId(meetingId);
            members.deleteByMeetingId(meetingId);
            rooms.deleteById(meetingId);
        }
    }

    @Test
    void moderatorGeneratedQuestionPersistsItsCaliberAndReachesBothSides() {
        JSONObject question = yieldQuestion(false);
        card.put("evidenceQuestions", List.of(question));

        service.run(meetingId, epoch());

        RoundtableV2ViewVO reloaded = newService().view(meetingId);
        assertAll(
                () -> assertGenerationPrompt(MeetingCallContext.ISSUE_CARD),
                () -> {
                    assertNotNull(reloaded.getIssueCard(), "generated calibrated card must be stored");
                    assertEquals(question, reloaded.getIssueCard().getJSONArray("evidenceQuestions").getJSONObject(0));
                },
                () -> assertBothSides(question),
                () -> assertEquals(1, reloaded.getFacts().size(), "the calibrated question must reach evidence search"));
    }

    @Test
    void memberGeneratedResearchQuestionPersistsItsCaliberAndReachesBothSides() {
        store("ISSUE_CARD", 0L, card);
        plannedQuestion = yieldQuestion(false);

        service.run(meetingId, epoch());

        RoundtableV2ViewVO reloaded = newService().view(meetingId);
        assertEquals(1, reloaded.getResearch().size(), "research must survive a fresh service instance");
        JSONObject line = reloaded.getResearch().getJSONObject(0).getJSONArray("rounds")
                .getJSONObject(0).getJSONArray("questions").getJSONObject(0);
        assertAll(
                () -> assertGenerationPrompt(MeetingCallContext.RESEARCH_PLAN),
                () -> assertEquals(plannedQuestion.getString("question"), line.getString("question")),
                () -> assertEquals(plannedQuestion.getJSONObject("caliber"), line.getJSONObject("caliber")),
                () -> assertBothSides(plannedQuestion),
                () -> {
                    JSONObject fact = reloaded.getFacts().getJSONObject(0);
                    assertEquals(plannedQuestion.getJSONObject("caliber"), fact.getJSONObject("caliber"));
                    assertNotNull(fact.getJSONArray("components"), "number caliber and quote bindings survive storage");
                });
    }

    @Test
    void l5ReviewContradictionKeepsItsNamedReasonInTheMeetingViewAfterReload() {
        store("ISSUE_CARD", 0L, card);
        plannedQuestion = yieldQuestion(true);
        api.answers(yieldAnswer(true, true), yieldAnswer(true, true));
        String reviewReason = "26附息国债10与26附息国债16是不同债券，不能拼接收益率变化";
        api.review(obj("verdict", "CONTRADICT", "answer", null, "reason", reviewReason));

        service.run(meetingId, epoch());

        JSONArray facts = newService().view(meetingId).getFacts();
        assertEquals(1, api.reviews(), "the model, not a caliber string comparison, must reject the meaning");
        assertFalse(facts.isEmpty(), "a rejected fact must not disappear");
        for (Object raw : facts) {
            JSONObject fact = (JSONObject) raw;
            String reason = "G".equals(fact.getString("tier")) ? fact.getString("reason") : fact.getString("limitation");
            assertAll(
                    () -> assertNotEquals("F", fact.getString("tier"), fact.toJSONString()),
                    () -> assertNotNull(reason, "the existing reason/limitation field must retain the rejection"),
                    () -> assertEquals("L", fact.getString("tier"), "review contradictions remain leads"),
                    () -> assertTrue(reason != null && reason.contains(reviewReason), "persist the reviewer's exact reason"),
                    () -> assertTrue(reason != null && reason.contains("26附息国债10") && reason.contains("26附息国债16"),
                            "the saved reason must name both instruments: " + reason));
        }
    }

    @Test
    void aDifferentScopeIsSearchedWithoutMatchingExistingFacts() {
        store("ISSUE_CARD", 0L, card);
        store("FACT_BASE", 0L, List.of(obj("id", "F-1", "tier", "F", "statement", "阿里巴巴集团回购2.21亿美元",
                "value", "2.21", "unit", "亿美元", "period", PERIOD,
                "caliber", caliber("股份回购", "亿美元", "USD", GROUP, PERIOD))));
        plannedQuestion = buybackQuestion();
        plannedQuestion.put("question", "【最新】【公司】截至2026-11-30，中国电商分部9月季度股份回购金额是多少？");
        plannedQuestion.getJSONObject("caliber").put("scope", "中国电商分部");
        JSONObject segment = amount("2.21", "亿美元", "股份回购", "中国电商分部", PERIOD,
                quote("segmentBuyback"));
        api.answers(segment, segment);
        api.confirm(segment);
        suggestReuse = false;

        service.run(meetingId, epoch());

        JSONObject research = newService().view(meetingId).getResearch().getJSONObject(0);
        JSONObject line = research.getJSONArray("rounds").getJSONObject(0).getJSONArray("questions").getJSONObject(0);
        assertAll(
                () -> assertTrue(line.getJSONArray("reused") == null || !line.getJSONArray("reused").contains("F-1"),
                        "an existing fact must not replace the requested search"),
                () -> assertNotNull(line.getJSONArray("searched"), "search the requested scope instead"),
                () -> assertBothSides(plannedQuestion),
                () -> assertTrue(modelCalls.stream().noneMatch(call -> MeetingCallContext.RESEARCH_MATCH.equals(call.getString("stage"))),
                        "member research must not call the matcher"));
    }

    @Test
    void anAlreadyReviewedFactWithEquivalentScopeStillRequiresANewSearch() {
        store("ISSUE_CARD", 0L, card);
        store("FACT_BASE", 0L, List.of(obj("id", "F-1", "tier", "F", "statement", "阿里巴巴集团回购2.21亿美元",
                "value", "2.21", "unit", "亿美元", "period", PERIOD,
                "caliber", caliber("股份回购", "亿美元", "USD", GROUP, PERIOD))));
        plannedQuestion = buybackQuestion();
        plannedQuestion.getJSONObject("caliber").put("scope", "Alibaba Group");
        suggestReuse = true;
        api.answers(buyback(false), buyback(false));
        api.confirm(buyback(false));

        service.run(meetingId, epoch());

        JSONObject line = newService().view(meetingId).getResearch().getJSONObject(0).getJSONArray("rounds")
                .getJSONObject(0).getJSONArray("questions").getJSONObject(0);
        assertAll(
                () -> assertNull(line.get("reused"), "even equivalent scope wording requires a search"),
                () -> assertNotNull(line.getJSONArray("searched")),
                () -> assertBothSides(plannedQuestion),
                () -> assertEquals(1, api.reviews(), "the new answer still requires C3 review"),
                () -> assertTrue(modelCalls.stream().noneMatch(call -> MeetingCallContext.RESEARCH_MATCH.equals(call.getString("stage"))),
                        "no matcher model call"));
    }

    @Test
    void oldResearchWithReuseLeadsAndIndependentSearchStillLoadsUnchanged() throws IOException {
        JSONObject legacy = JSON.parseObject(Files.readString(Path.of(
                "src/test/resources/fixtures/research-legacy-c4.json")));
        JSONObject research = legacy.getJSONArray("research").getJSONObject(0);
        research.put("memberId", member.getId());
        store("ISSUE_CARD", 0L, legacy.getJSONObject("issueCard"));
        store("FACT_BASE", 0L, legacy.getJSONArray("facts").subList(0, 2));
        store("RESEARCH", member.getId(), research);

        RoundtableV2ViewVO view = newService().view(meetingId);

        assertEquals(JSON.parseArray(legacy.getJSONArray("research").toJSONString()), view.getResearch());
        assertEquals(legacy.getJSONArray("facts"), view.getFacts());
        assertTrue(api.calls.isEmpty(), "viewing historical research must not dispatch searches");
        assertTrue(modelCalls.isEmpty(), "viewing historical research must not call a model");
    }

    @Test
    void meeting104ShapedCloudRecordsStillLoadWithoutRecheckingTheirCaliber() {
        JSONObject oldCard = CLOUD_RECORDS.getJSONObject("issueCard");
        JSONArray oldFacts = CLOUD_RECORDS.getJSONArray("facts");
        store("ISSUE_CARD", 0L, oldCard);
        store("FACT_BASE", 0L, oldFacts);

        RoundtableV2ViewVO view = newService().view(meetingId);

        assertEquals(oldCard, view.getIssueCard());
        assertEquals(oldFacts, view.getFacts());
        assertTrue(api.calls.isEmpty(), "loading old records must not re-run evidence checks");
    }

    @Test
    void legacyFactsWithoutCaliberStillLoadUnchangedInTheBackendView() {
        JSONObject legacy = DATA.getJSONObject("legacy");
        store("ISSUE_CARD", 0L, legacy.getJSONObject("issueCard"));
        store("FACT_BASE", 0L, legacy.getJSONArray("facts"));

        RoundtableV2ViewVO view = newService().view(meetingId);

        assertEquals(legacy.getJSONObject("issueCard"), view.getIssueCard());
        assertEquals(legacy.getJSONArray("facts"), view.getFacts());
        assertTrue(api.calls.isEmpty(), "loading an old meeting must not start evidence work");
    }

    private void assertBothSides(JSONObject question) {
        for (String side : List.of("a", "b")) {
            for (String phase : List.of("plan", "extract")) assertQuestionCaliber(api.prompt(side, phase), question.getJSONObject("caliber"));
        }
    }

    private void assertGenerationPrompt(String stage) {
        String prompt = modelCalls.stream().filter(call -> stage.equals(call.getString("stage")))
                .map(call -> call.getString("prompt")).findFirst().orElseThrow();
        for (String field : List.of("caliber", "metric", "unit", "currency", "scope", "period", "sameSeries")) {
            assertTrue(prompt.contains(field), "generation must request " + field + ": " + prompt);
        }
    }

    private RoundtableV2Service newService() {
        RoundtableV2Service result = new RoundtableV2Service();
        ReflectionTestUtils.setField(result, "roomMapper", rooms);
        ReflectionTestUtils.setField(result, "memberMapper", members);
        ReflectionTestUtils.setField(result, "recordMapper", records);
        ReflectionTestUtils.setField(result, "orchestrator", model);
        ReflectionTestUtils.setField(result, "reviewedEvidenceService", api.reviewed);
        ReflectionTestUtils.setField(result, "reviewedSearchLedgerService", ledger);
        ReflectionTestUtils.setField(result, "workflowService", mock(MeetingWorkflowService.class));
        ReflectionTestUtils.setField(result, "reviewedFinalizationWriter", mock(MeetingReviewedFinalizationWriter.class));
        ReflectionTestUtils.setField(result, "aiModelProperties", new AiModelProperties());
        ReflectionTestUtils.setField(result, "modelRetryWaitMs", 0L);
        ReflectionTestUtils.setField(result, "evidenceRetryWaitsMs", new long[]{0L});
        return result;
    }

    private Long epoch() { return rooms.selectById(meetingId).getRunEpoch(); }

    private void store(String kind, Long memberId, Object payload) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setMemberId(memberId);
        record.setKind(kind);
        record.setRunEpoch(epoch());
        record.setPayload(JSON.toJSONString(payload));
        records.insert(record);
    }
}
