package com.aimeeting.room.service;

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
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Real H2 records; model calls, evidence I/O and finalization are isolated. */
@SpringBootTest(classes = RoundtableV2ReestimateAuditIntegrationTest.PersistenceOnly.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("smoketest")
class RoundtableV2ReestimateAuditIntegrationTest {
    @Configuration
    @EnableAutoConfiguration
    @MapperScan(basePackageClasses = AiMeetingV2RecordMapper.class)
    static class PersistenceOnly { }

    // Wire contract: one input per member/round; rawReplies keeps unmodified first/rewrite strings.
    private static final String INPUT = "REESTIMATE_INPUT";
    private static final String FIRST_RAW = "  想调整需求判断，但这不是 JSON。\n<原文>&\"保留空白\"  ";
    private static final String REWRITE_RAW = "\n```json\n{\"answers\":[]}\n```\n";
    private static final String NOTE = "请解释新增资料是否改变需求判断";
    private static final String CARD = "{\"topic\":\"需求与盈利\",\"asOf\":\"2026-10-01\",\"horizon\":\"三个月\","
            + "\"subQuestions\":[{\"id\":\"Q1\",\"title\":\"盈利\",\"options\":[{\"id\":\"A\",\"label\":\"改善\"},"
            + "{\"id\":\"B\",\"label\":\"下降\"}]},{\"id\":\"Q2\",\"title\":\"需求\",\"options\":["
            + "{\"id\":\"A\",\"label\":\"偏强\"},{\"id\":\"B\",\"label\":\"偏弱\"}]}],\"evidenceQuestions\":[]}";

    @Autowired private AiMeetingV2RecordMapper records;
    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingMemberMapper members;
    private final MeetingOrchestratorService model = mock(MeetingOrchestratorService.class);
    private final MeetingWorkflowService workflow = mock(MeetingWorkflowService.class);
    private final List<AiMeetingMember> seats = new ArrayList<>();
    private final List<ModelCall> calls = new ArrayList<>();
    private final List<Long> created = new ArrayList<>();
    private Consumer<ModelCall> onCall = call -> { };
    private String invalidStage;
    private String unavailableStage;
    private RoundtableV2Service service;
    private MockMvc mvc;
    private long meetingId;

    @BeforeEach
    void setUp() {
        meetingId = createRoom();
        for (String name : List.of("甲", "乙", "丙")) {
            AiMeetingMember member = new AiMeetingMember();
            member.setMeetingId(meetingId);
            member.setMemberName(name);
            member.setModelType("test-model");
            member.setPersona(name + "的分析视角");
            member.setRole(0);
            member.setTotalScore(0);
            members.insert(member);
            seats.add(member);
            store(meetingId, "RESEARCH", member.getId(), JSON.parseObject("{\"memberId\":" + member.getId()
                    + ",\"memberName\":\"" + name + "\",\"rounds\":[],\"facts\":[],\"visibleFactIds\":[\"F-1\",\"F-2\"]}"));
        }
        store(meetingId, "ISSUE_CARD", 0L, JSON.parseObject(CARD));
        store(meetingId, "FACT_BASE", 0L, JSON.parseArray("[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"营收改善\"},"
                + "{\"id\":\"F-2\",\"tier\":\"F\",\"statement\":\"订单增长放缓\"}]"));
        when(model.resolveMeetingModelType(meetingId)).thenReturn("test-model");
        when(model.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class)))
                .thenAnswer(invocation -> {
                    MeetingCallContext.Frame frame = MeetingCallContext.current();
                    assertNotNull(frame);
                    ModelCall call = new ModelCall(frame.stage, frame.memberId,
                            invocation.getArgument(1), invocation.getArgument(2));
                    calls.add(call);
                    onCall.accept(call);
                    if (seats.get(0).getId().equals(call.memberId)) {
                        if (call.stage.equals(unavailableStage)) throw new ModelCallFailed("http_401", "测试模型不可用");
                        if (call.stage.equals(invalidStage)) return FIRST_RAW;
                        if (call.stage.equals(invalidStage + "_rewrite")) return REWRITE_RAW;
                    }
                    switch (call.stage) {
                        case MeetingCallContext.DIVERGENCE:
                        case MeetingCallContext.REESTIMATE:
                            return answer(seats.get(1).getId().equals(call.memberId) ? "B" : "A");
                        case MeetingCallContext.CROSS_EXAM:
                            return call.prompt.contains("请回应") ? "【反驳】订单增长放缓，维持判断。" : "订单增长放缓，为何仍看好需求？";
                        case MeetingCallContext.RED_TEAM: return "若需求转弱，盈利改善的共识可能失效。";
                        case MeetingCallContext.HUMAN_REPLY: return "新增资料支持需求判断，仍需继续核实。";
                        case MeetingCallContext.CLASSIFY:
                            return "{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"INTERPRETATION\","
                                    + "\"crux\":\"若订单恢复则偏强，否则偏弱\"}]}";
                        default: throw new AssertionError("Unexpected model stage: " + call.stage);
                    }
                });
        newService();
    }

    @AfterEach
    void cleanup() {
        for (Long id : created) {
            records.deleteByMeetingId(id);
            members.deleteByMeetingId(id);
            rooms.deleteById(id);
        }
    }

    @Test
    void firstRoundStoresExactInputsAndMemberSpecificSummary() {
        addHumanMaterial();
        service.run(meetingId, epoch());

        assertEquals(1, service.view(meetingId).getResult().getIntValue("loops"));
        assertEquals(3, reestimates().size());
        for (AiMeetingMember member : seats) assertInput(member, 1, 3, true);
        assertEquals(3, inputRows().size(), "one separate input record per asked member");
    }

    @Test
    void secondRoundStoresItsOwnExactInputsAndOnlyIncludedDebateItems() {
        addHumanMaterial();
        addSecondRoundEvidence();
        service.run(meetingId, epoch());

        assertEquals(2, service.view(meetingId).getResult().getIntValue("loops"));
        assertEquals(6, reestimates().size());
        for (AiMeetingMember member : seats) {
            assertInput(member, 1, 3, true);
            assertInput(member, 2, 4, true);
            assertNotEquals(input(member, 1).getId(), input(member, 2).getId());
        }
        assertEquals(6, inputRows().size());
    }

    @Test
    void resumeKeepsAskedMembersInputAndStoresNextMembersChangedMaterials() {
        onCall = call -> {
            if (MeetingCallContext.REESTIMATE.equals(call.stage) && seats.get(0).getId().equals(call.memberId)) {
                rooms.updateStatus(meetingId, MeetingStatusEnum.PAUSED.getCode());
            }
        };
        service.run(meetingId, epoch());
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(meetingId).getStatus());
        assertNotNull(records.selectOne(meetingId, "FINAL_ANSWER", seats.get(0).getId()));
        AiMeetingV2Record before = input(seats.get(0), 1);
        assertNull(records.selectOne(meetingId, INPUT, seats.get(1).getId()), "an unasked member has no snapshot yet");
        service.intervene(meetingId, JSON.parseObject("{\"type\":\"FACT\",\"content\":\"暂停后补充的资料\"}"));
        onCall = call -> { };
        resumeWithFreshService();

        AiMeetingV2Record after = input(seats.get(0), 1);
        assertEquals(before, after, "id, timestamp, epoch and payload must all survive resume unchanged");
        assertEquals(1, reestimates().stream().filter(c -> seats.get(0).getId().equals(c.memberId)).count());
        assertFalse(JSON.parseObject(after.getPayload()).getString("prompt").contains("暂停后补充的资料"));
        for (AiMeetingMember member : seats.subList(1, 3)) {
            assertInput(member, 1, 3, false);
            JSONObject saved = JSON.parseObject(input(member, 1).getPayload());
            assertTrue(saved.getString("prompt").contains("暂停后补充的资料"));
            assertEquals(List.of("F-3"), saved.getJSONObject("summary").getJSONArray("addedAfterAnswerIds").toJavaList(String.class));
        }
        assertEquals(3, inputRows().size());
    }

    @Test
    void polledViewOmitsLargeInputsEvenWhenBothRoundsAreStored() throws Exception {
        String sentinel = "仅按需读取的完整提示：" + "材料原文\n".repeat(16000);
        JSONObject saved = inputPayload(seats.get(0), 1, sentinel);
        store(meetingId, INPUT, seats.get(0).getId(), saved);
        store(meetingId, INPUT + "_2", seats.get(0).getId(), inputPayload(seats.get(0), 2, sentinel + "第二轮"));

        JSONObject view = getData("/api/meetings/" + meetingId + "/roundtable-v2");
        assertFalse(view.toJSONString().contains("仅按需读取的完整提示"));
        assertFalse(view.containsKey("reestimateInputs"), "large records must not be added to the polling DTO");
        assertFalse(view.toJSONString().contains("system-audit-only"));
        assertNotNull(view.getJSONObject("issueCard"));
        assertEquals(2, inputRows().size(), "exclusion from the view must not delete the stored records");
    }

    @Test
    void endpointReturnsOnlyRequestedMeetingMemberAndRoundWithoutTruncation() throws Exception {
        String prompt = "独立读取\n" + "事实原文\n".repeat(16000);
        JSONObject expected = inputPayload(seats.get(0), 2, prompt);
        store(meetingId, INPUT, seats.get(0).getId(), inputPayload(seats.get(0), 1, "第一轮"));
        store(meetingId, INPUT + "_2", seats.get(0).getId(), expected);
        store(meetingId, INPUT + "_2", seats.get(1).getId(), inputPayload(seats.get(1), 2, "另一位议员"));
        long other = createRoom();
        store(other, INPUT + "_2", seats.get(0).getId(), inputPayload(seats.get(0), 2, "另一场会议"));

        JSONObject data = getData(inputUrl(meetingId, seats.get(0).getId(), 2));
        assertEquals(Boolean.TRUE, data.getBoolean("recorded"));
        // Compare values after the same JSON round trip the endpoint goes through (Long ids come back as Integer).
        JSONObject sent = JSON.parseObject(JSON.toJSONString(expected,
                com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
        for (String key : sent.keySet()) assertEquals(sent.get(key), data.get(key), key);
        assertEquals("第一轮", getData(inputUrl(meetingId, seats.get(0).getId(), 1)).getString("prompt"));
        assertEquals("另一位议员", getData(inputUrl(meetingId, seats.get(1).getId(), 2)).getString("prompt"));
        assertEquals("另一场会议", getData(inputUrl(other, seats.get(0).getId(), 2)).getString("prompt"));
    }

    @Test
    void endpointReturnsClearUnrecordedResultForOldMeeting() throws Exception {
        store(meetingId, "FINAL_ANSWER", seats.get(0).getId(), JSON.parseObject(answer("A")));

        JSONObject data = getData(inputUrl(meetingId, seats.get(0).getId(), 1));
        assertEquals(Boolean.FALSE, data.getBoolean("recorded"));
        assertEquals("未记录", data.getString("message"));
        assertFalse(data.containsKey("prompt"));
        assertFalse(data.containsKey("system"));
        assertTrue(inputRows().isEmpty(), "reading an old meeting must not reconstruct an invented prompt");
        verifyNoInteractions(model);
    }

    @Test
    void invalidReestimateKeepsBothRawRepliesAndReasonsOnFallbackRecord() {
        invalidStage = MeetingCallContext.REESTIMATE;
        service.run(meetingId, epoch());

        JSONObject fallback = payload("FINAL_ANSWER", seats.get(0));
        assertTrue(fallback.getBooleanValue("fallback"));
        assertEquals(payload("ANSWER", seats.get(0)).getJSONArray("answers"), fallback.getJSONArray("answers"));
        assertRawReplies(fallback);
        assertNotNull(service.view(meetingId).getResult());
        assertEquals(fallback, service.view(meetingId).getFinalAnswers().getJSONObject(0));
        assertEquals(3, inputRows().size(), "the rewrite is not a second input snapshot");
    }

    @Test
    void invalidBlindAnswerKeepsBothRawRepliesWhenPermanentlySkipped() {
        invalidStage = MeetingCallContext.DIVERGENCE;
        service.run(meetingId, epoch());

        JSONObject skipped = payload("ANSWER", seats.get(0));
        assertTrue(skipped.getBooleanValue("skipped"));
        assertRawReplies(skipped);
        assertEquals(2, service.view(meetingId).getResult().getIntValue("answeredCount"));
        assertEquals(skipped, service.view(meetingId).getAnswers().stream()
                .filter(raw -> seats.get(0).getId().equals(((JSONObject) raw).getLong("memberId"))).findFirst().orElseThrow());
        assertNull(records.selectOne(meetingId, INPUT, seats.get(0).getId()), "a skipped blind answer is never asked to re-estimate");
    }

    @Test
    void modelFailureWithoutBlindReplyPausesWithoutInventingRawReplies() {
        unavailableStage = MeetingCallContext.DIVERGENCE;
        service.run(meetingId, epoch());

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(meetingId).getStatus());
        assertNull(records.selectOne(meetingId, "ANSWER", seats.get(0).getId()), "a provider outage remains retryable");
        assertTrue(service.view(meetingId).getAnswers().isEmpty());
        assertTrue(records.selectByMeetingId(meetingId).stream().noneMatch(r -> r.getPayload().contains("rawReplies")));
        assertNoReplyReason();
    }

    @Test
    void failedReestimateStoresInputBeforeCallAndResumeDoesNotOverwriteIt() {
        unavailableStage = MeetingCallContext.REESTIMATE;
        service.run(meetingId, epoch());

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), rooms.selectById(meetingId).getStatus());
        assertNull(records.selectOne(meetingId, "FINAL_ANSWER", seats.get(0).getId()));
        AiMeetingV2Record before = input(seats.get(0), 1);
        assertEquals(reestimates().get(0).prompt, JSON.parseObject(before.getPayload()).getString("prompt"));
        assertFalse(before.getPayload().contains("rawReplies"));
        assertNoReplyReason();
        service.intervene(meetingId, JSON.parseObject("{\"type\":\"FACT\",\"content\":\"失败后补充的资料\"}"));
        unavailableStage = null;
        resumeWithFreshService();

        assertEquals(before, input(seats.get(0), 1));
        assertEquals(3, inputRows().size());
        assertTrue(JSON.parseObject(input(seats.get(1), 1).getPayload()).getString("prompt").contains("失败后补充的资料"));
        assertNotNull(service.view(meetingId).getResult());
    }

    private void assertRawReplies(JSONObject answer) {
        assertNotNull(answer.getString("reason"));
        assertFalse(answer.getString("reason").isBlank());
        assertNotNull(answer.getString("rewriteReason"));
        JSONObject raw = answer.getJSONObject("rawReplies");
        assertNotNull(raw, "fallback/skipped answer must preserve the actual model replies");
        assertEquals(FIRST_RAW, raw.getString("first"));
        assertEquals(REWRITE_RAW, raw.getString("rewrite"));
    }

    private void assertNoReplyReason() {
        var reason = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("模型调用失败"), reason.getValue());
        assertTrue(reason.getValue().matches("(?s).*(未返回.*回复|没有.*回复|未收到.*回复).*"),
                "a failure without a response must say no reply was produced: " + reason.getValue());
    }

    private void assertInput(AiMeetingMember member, int round, int factCount, boolean notes) {
        List<ModelCall> asked = reestimates().stream().filter(c -> member.getId().equals(c.memberId)).collect(Collectors.toList());
        assertTrue(asked.size() >= round);
        ModelCall call = asked.get(round - 1);
        JSONObject saved = JSON.parseObject(input(member, round).getPayload());
        assertEquals(member.getId(), saved.getLong("memberId"));
        assertEquals(round, saved.getIntValue("round"));
        assertEquals(call.system, saved.getString("system"));
        assertEquals(call.prompt, saved.getString("prompt"));
        assertTrue(call.prompt.contains("各子问题的匿名分布"));
        assertTrue(call.prompt.contains("A 偏强 2 人 / B 偏弱 1 人"));
        JSONObject summary = saved.getJSONObject("summary");
        assertNotNull(summary);
        assertEquals(factCount, summary.getIntValue("factCount"));
        JSONArray exams = round == 1 ? service.view(meetingId).getCrossExams() : service.view(meetingId).getSecondCrossExams();
        assertEquals(1, exams.size());
        assertEquals(exams, summary.getJSONArray("crossExams"));
        assertEquals(round == 1 ? service.view(meetingId).getRedTeam() : null, summary.getJSONObject("redTeam"));
        assertEquals(notes, summary.getBoolean("userNotesIncluded"));
        assertEquals(notes, call.prompt.contains(NOTE));
        if (notes) {
            List<String> added = member.equals(seats.get(2)) ? List.of() : List.of("F-3");
            assertEquals(added, summary.getJSONArray("addedAfterAnswerIds").toJavaList(String.class));
            assertEquals(!added.isEmpty(), call.prompt.contains("【你作答之后由用户加入】"));
        }
    }

    private void addHumanMaterial() {
        JSONObject fact = JSON.parseObject("{\"type\":\"FACT\",\"status\":\"APPLIED\",\"content\":\"新增订单资料\","
                + "\"facts\":[{\"id\":\"F-3\",\"tier\":\"F\",\"statement\":\"新增订单资料\",\"userProvided\":true}],"
                + "\"factIds\":[\"F-3\"],\"appliedAtBoundary\":{\"phase\":\"blind\",\"answeredMemberIds\":["
                + seats.get(0).getId() + "," + seats.get(1).getId() + "]}}");
        store(meetingId, "HUMAN_fact", 0L, fact);
        store(meetingId, "HUMAN_note", 0L, JSON.parseObject("{\"type\":\"ASK\",\"status\":\"APPLIED\","
                + "\"targetName\":\"甲\",\"content\":\"" + NOTE + "\",\"reply\":\"仍需继续核实\"}"));
    }

    private void addSecondRoundEvidence() {
        store(meetingId, "TOP_UP", 0L, JSON.parseObject("{\"added\":[{\"id\":\"F-4\",\"tier\":\"F\","
                + "\"statement\":\"补证表明订单恢复\"}],\"byQuestion\":{\"Q2\":[\"F-4\"]},\"overBudget\":[]}"));
    }

    private long createRoom() {
        AiMeetingRoom room = new AiMeetingRoom();
        room.setTitle("复估审计材料");
        room.setCreatorId(1L);
        room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        room.setMaxRounds(2);
        room.setCurrentRound(0);
        rooms.insert(room);
        created.add(room.getId());
        return room.getId();
    }

    private void newService() {
        service = new RoundtableV2Service();
        ReflectionTestUtils.setField(service, "roomMapper", rooms);
        ReflectionTestUtils.setField(service, "memberMapper", members);
        ReflectionTestUtils.setField(service, "recordMapper", records);
        ReflectionTestUtils.setField(service, "orchestrator", model);
        ReflectionTestUtils.setField(service, "workflowService", workflow);
        ReflectionTestUtils.setField(service, "reviewedEvidenceService", mock(MeetingReviewedEvidenceService.class));
        ReflectionTestUtils.setField(service, "reviewedSearchLedgerService", mock(MeetingReviewedSearchLedgerService.class));
        ReflectionTestUtils.setField(service, "reviewedFinalizationWriter", mock(MeetingReviewedFinalizationWriter.class));
        ReflectionTestUtils.setField(service, "aiModelProperties", new AiModelProperties());
        ReflectionTestUtils.setField(service, "modelRetryWaitMs", 0L);
        MeetingController controller = new MeetingController();
        ReflectionTestUtils.setField(controller, "roundtableV2Service", service);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private void resumeWithFreshService() {
        long before = epoch();
        assertEquals(1, rooms.claimReviewedRun(meetingId, MeetingStatusEnum.PAUSED.getCode(), before,
                MeetingStatusEnum.IN_PROGRESS.getCode()));
        assertEquals(before + 1, epoch());
        newService();
        service.run(meetingId, epoch());
    }

    private long epoch() {
        return rooms.selectById(meetingId).getRunEpoch();
    }

    private void store(long id, String kind, long memberId, Object payload) {
        AiMeetingV2Record row = new AiMeetingV2Record();
        row.setMeetingId(id);
        row.setKind(kind);
        row.setMemberId(memberId);
        row.setPayload(JSON.toJSONString(payload));
        row.setRunEpoch(rooms.selectById(id).getRunEpoch());
        records.insert(row);
    }

    private AiMeetingV2Record input(AiMeetingMember member, int round) {
        AiMeetingV2Record row = records.selectOne(meetingId, round == 1 ? INPUT : INPUT + "_2", member.getId());
        assertNotNull(row, "missing re-estimate input: member=" + member.getMemberName() + ", round=" + round);
        assertTrue(row.getKind().length() <= 24, "kind must fit the MySQL VARCHAR(24) column");
        return row;
    }

    private List<AiMeetingV2Record> inputRows() {
        return records.selectByMeetingId(meetingId).stream().filter(r -> r.getKind().startsWith(INPUT)).collect(Collectors.toList());
    }

    private List<ModelCall> reestimates() {
        return calls.stream().filter(c -> MeetingCallContext.REESTIMATE.equals(c.stage)).collect(Collectors.toList());
    }

    private JSONObject payload(String kind, AiMeetingMember member) {
        AiMeetingV2Record row = records.selectOne(meetingId, kind, member.getId());
        assertNotNull(row, kind);
        return JSON.parseObject(row.getPayload());
    }

    private JSONObject getData(String url) throws Exception {
        var response = mvc.perform(get(url)).andReturn().getResponse();
        assertEquals(200, response.getStatus(), "audit endpoint must be mapped: " + url);
        JSONObject envelope = JSON.parseObject(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(200, envelope.getIntValue("code"), envelope.toJSONString());
        assertNotNull(envelope.getJSONObject("data"));
        return envelope.getJSONObject("data");
    }

    private static String inputUrl(long id, long memberId, int round) {
        return "/api/meetings/" + id + "/roundtable-v2/reestimate-input?memberId=" + memberId + "&round=" + round;
    }

    private static JSONObject inputPayload(AiMeetingMember member, int round, String prompt) {
        JSONObject value = JSON.parseObject("{\"system\":\"system-audit-only\",\"summary\":{\"factCount\":2,"
                + "\"addedAfterAnswerIds\":[],\"crossExams\":[],\"redTeam\":null,\"userNotesIncluded\":false}}");
        value.put("memberId", member.getId());
        value.put("memberName", member.getMemberName());
        value.put("round", round);
        value.put("prompt", prompt);
        return value;
    }

    private static String answer(String demand) {
        return "{\"answers\":[{\"questionId\":\"Q1\",\"optionId\":\"A\",\"reasons\":[{\"text\":\"营收改善\","
                + "\"factIds\":[\"F-1\"],\"use\":\"依据\"}],\"falsifier\":\"若盈利下滑\"},"
                + "{\"questionId\":\"Q2\",\"optionId\":\"" + demand + "\",\"reasons\":[{\"text\":\"订单增长放缓\","
                + "\"factIds\":[\"F-2\"],\"use\":\"依据\"}],\"falsifier\":\"若订单变化\"}]}";
    }

    private static final class ModelCall {
        final String stage;
        final Long memberId;
        final String system;
        final String prompt;
        ModelCall(String stage, Long memberId, String system, String prompt) {
            this.stage = stage;
            this.memberId = memberId;
            this.system = system;
            this.prompt = prompt;
        }
    }
}
