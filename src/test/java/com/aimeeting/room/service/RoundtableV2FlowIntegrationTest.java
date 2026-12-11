package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.controller.MeetingController;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.dto.RoundtableV2ViewVO;
import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingRoom;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.aimeeting.room.service.batchsearch.BatchFinder;
import com.aimeeting.room.service.batchsearch.BatchFinderException;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Roundtable v2 skeleton: issue card, fact base, back-to-back answers, program summary. */
@SpringBootTest(properties = "spring.main.web-application-type=none")
@ActiveProfiles("smoketest")
class RoundtableV2FlowIntegrationTest {
    private static final long EPOCH = 4L;
    private static final String CARD = "{\"topic\":\"宁德时代未来三个月走势\",\"horizon\":\"三个月\","
            + "\"subQuestions\":["
            + "{\"id\":\"Q1\",\"title\":\"业绩基本面\",\"options\":[{\"id\":\"A\",\"label\":\"支撑股价\"},"
            + "{\"id\":\"B\",\"label\":\"拖累股价\"}]},"
            + "{\"id\":\"Q2\",\"title\":\"订单与需求\",\"options\":[{\"id\":\"A\",\"label\":\"偏强\"},"
            + "{\"id\":\"B\",\"label\":\"偏弱\"}]}],"
            + "\"evidenceQuestions\":[\"2025年营收是多少？\",\"最新订单规模是多少？\",\"海外关税影响多大？\"],"
            + "\"referenceClass\":null}";

    private static final String DEFAULT_CLASSIFY = "{\"disputes\":[{\"questionId\":\"Q2\","
            + "\"type\":\"INTERPRETATION\",\"crux\":\"若需求回暖，则偏强；否则偏弱\"}]}";

    private final long meetingId = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;

    @Autowired private MeetingReviewedSearchLedgerService ledger;
    @Autowired private AiMeetingV2RecordMapper records;
    @Autowired private MeetingController controller;

    @AfterEach
    void cleanup() {
        ledger.deleteByMeetingId(meetingId);
        records.deleteByMeetingId(meetingId);
    }

    @Test
    void skeletonProducesFactBaseAnswersConclusionsAndDisputes() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "2025年营收：100亿元，增长稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "订单规模80亿元，增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(2, view.getIssueCard().getJSONArray("subQuestions").size());
        assertEquals(List.of("F-1:F", "L-1:L", "G-1:G"), factIdsAndTiers(view.getFacts()));
        assertEquals(3, view.getAnswers().size());
        assertTrue(answerOf(view, "乙").toJSONString().contains("80亿元〔低置信〕"),
                answerOf(view, "乙").toJSONString());

        JSONArray conclusions = view.getResult().getJSONArray("conclusions");
        assertEquals(1, conclusions.size());
        assertEquals("Q1", conclusions.getJSONObject(0).getString("questionId"));
        assertEquals("A", conclusions.getJSONObject(0).getString("optionId"));
        assertEquals(3, conclusions.getJSONObject(0).getIntValue("support"));
        assertEquals(3, conclusions.getJSONObject(0).getIntValue("total"));
        JSONArray disputes = view.getResult().getJSONArray("disputes");
        assertEquals(1, disputes.size());
        assertEquals("Q2", disputes.getJSONObject(0).getString("questionId"));
        Map<String, Integer> positionSizes = new HashMap<>();
        for (Object position : disputes.getJSONObject(0).getJSONArray("positions")) {
            JSONObject json = (JSONObject) position;
            positionSizes.put(json.getString("optionId"), json.getJSONArray("members").size());
        }
        assertEquals(Map.of("A", 2, "B", 1), positionSizes);

        ArgumentCaptor<String> artifact = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> conclusion = ArgumentCaptor.forClass(String.class);
        verify(fixture.writer).concludeIfCurrent(eq(meetingId), eq(EPOCH), anyInt(), anyInt(),
                nullable(String.class), artifact.capture(), anyString(), conclusion.capture(), any(Date.class));
        assertTrue(conclusion.getValue().contains("业绩基本面"), conclusion.getValue());
        assertTrue(JSON.parseObject(artifact.getValue()).getJSONArray("majorDisputes").toJSONString()
                .contains("订单与需求"), artifact.getValue());
        verify(fixture.workflow).markMeetingConcluded(any(), any(), any());
    }

    @Test
    void invalidIssueCardTwicePausesTheMeetingBeforeAnySearch() {
        Fixture fixture = new Fixture();
        fixture.moderatorReplies.add("{\"subQuestions\":[]}");
        fixture.moderatorReplies.add("{\"subQuestions\":[]}");

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        verify(fixture.reviewed, never()).search(anyString(), anyString(), anyString(), anyLong());
        verify(fixture.orchestrator, times(2)).callModelStrict(anyString(), anyString(), anyString(),
                nullable(Integer.class));
        verify(fixture.writer, never()).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));
    }

    @Test
    void invalidAnswerIsRewrittenOnceAndAStillInvalidMemberIsSkipped() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("C", "营收稳健", "F-1", "A", "需求偏强", "L-1"),
                answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-9", "A", "需求偏强", "L-1"),
                answer("A", "营收稳健", "F-9", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(answerOf(view, "乙").getBooleanValue("skipped"), answerOf(view, "乙").toJSONString());
        JSONArray conclusions = view.getResult().getJSONArray("conclusions");
        assertEquals(2, conclusions.size());
        assertEquals(2, conclusions.getJSONObject(0).getIntValue("total"));
        assertEquals(0, view.getResult().getJSONArray("disputes").size());
    }

    @Test
    void issueCardPromptShowsTheDomainFieldInItsJsonTemplateAndAsksOnlyForPublishedFacts() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        String prompt = fixture.moderatorPrompts.get(0);
        String template = prompt.substring(prompt.indexOf("只输出 JSON"));
        // Models copy the output template; a field only described in prose gets dropped.
        assertTrue(template.contains("\"stock\":"), template);
        assertTrue(prompt.contains("不要再问股价涨跌"), prompt);
        assertTrue(prompt.contains("尚未发布"), prompt);
    }

    /**
     * Meeting 100 lost a member for good to one call that was still thinking at the time limit; with three
     * members consensus needs 3/3, so a missing seat can only make a false consensus. Reaching a model is not
     * the member's answer, so the meeting pauses without storing anything and resuming asks again.
     */
    @Test
    void memberWhoseModelStaysDownPausesTheMeetingInsteadOfBeingSkipped() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.down.add("divergence:乙");

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("模型调用失败") && reason.getValue().contains("乙"), reason.getValue());
        RoundtableV2ViewVO paused = controller.getRoundtableV2(meetingId).getData();
        assertTrue(paused.getAnswers().stream().noneMatch(item -> "乙".equals(((JSONObject) item).getString("memberName"))),
                paused.getAnswers().toJSONString());
        verify(fixture.writer, never()).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));

        fixture.down.clear();
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(!answerOf(view, "乙").getBooleanValue("skipped"), answerOf(view, "乙").toJSONString());
        assertEquals(3, view.getResult().getIntValue("answeredCount"));
    }

    @Test
    void aPassingFailureIsAskedAgainOnceAndTheMemberStillAnswers() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.failures.put("divergence:乙", new java.util.ArrayDeque<>(List.of("timeout_idle")));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(2, fixture.calls.stream().filter("divergence:乙"::equals).count(), fixture.calls.toString());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(!answerOf(view, "乙").getBooleanValue("skipped"), answerOf(view, "乙").toJSONString());
        assertEquals(3, view.getResult().getIntValue("answeredCount"));
    }

    @Test
    void aFailureThatOutlastsOneRetryPausesTheMeeting() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.failures.put("divergence:乙", new java.util.ArrayDeque<>(List.of("timeout_idle", "http_503")));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        assertEquals(2, fixture.calls.stream().filter("divergence:乙"::equals).count(), fixture.calls.toString());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getAnswers().stream()
                .noneMatch(item -> "乙".equals(((JSONObject) item).getString("memberName"))));
    }

    /** A model still thinking at the ceiling would only think as long again; a refused call is refused again. */
    @ParameterizedTest
    @CsvSource({"timeout_ceiling", "http_402", "http_401"})
    void aSlowOrRefusedCallIsNotAskedAgain(String kind) {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.failures.put("divergence:乙", new java.util.ArrayDeque<>(List.of(kind)));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        assertEquals(1, fixture.calls.stream().filter("divergence:乙"::equals).count(), fixture.calls.toString());
    }

    @Test
    void aPassingFailureInALaterStageIsAskedAgainToo() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "需求偏弱", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.failures.put("cross_exam:甲", new java.util.ArrayDeque<>(List.of("http_503")));

        fixture.service.run(meetingId, EPOCH);

        assertTrue(fixture.room.getStatus() != MeetingStatusEnum.PAUSED.getCode(), fixture.calls.toString());
        JSONObject exam = controller.getRoundtableV2(meetingId).getData().getCrossExams().getJSONObject(0);
        assertTrue(!exam.getBooleanValue("failed") && exam.getString("question") != null, exam.toJSONString());
    }

    @Test
    void meetingPausesAtTheFirstUnreachableMemberAndResumeAsksThemAgain() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.down.add("divergence:甲");
        fixture.down.add("divergence:乙");

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("模型调用失败") && reason.getValue().contains("甲"), reason.getValue());
        RoundtableV2ViewVO paused = controller.getRoundtableV2(meetingId).getData();
        assertEquals(0, paused.getAnswers().size(), paused.getAnswers().toJSONString());
        verify(fixture.writer, never()).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));

        fixture.down.clear();
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(!answerOf(view, "甲").getBooleanValue("skipped"), answerOf(view, "甲").toJSONString());
        assertEquals(3, view.getResult().getIntValue("answeredCount"));
        assertEquals(1, fixture.calls.stream().filter("divergence:丙"::equals).count(), fixture.calls.toString());
    }

    @Test
    void modelFailureDuringCrossExamPausesInsteadOfLookingLikeAnUnsourcedNumber() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "需求偏弱", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.down.add("cross_exam:甲");

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getCrossExams().isEmpty());

        fixture.down.clear();
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        JSONObject exam = controller.getRoundtableV2(meetingId).getData().getCrossExams().getJSONObject(0);
        assertTrue(!exam.getBooleanValue("failed") && exam.getString("question") != null, exam.toJSONString());
    }

    @Test
    void factIdsInsideReasonTextAreNotTreatedAsNegativeNumbers() {
        Fixture fixture = new Fixture();
        String cited = answer("A", "排产数据缺失（G-1），营收见F-1", "G-1", "A", "订单待核（L-1）", "L-1");
        fixture.answers("甲", cited);
        fixture.answers("乙", cited);
        fixture.answers("丙", cited);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(0, fixture.calls.stream().filter(call -> call.startsWith("divergence_rewrite")).count(),
                fixture.calls.toString());
        assertEquals(3, fixture.calls.stream().filter(call -> call.startsWith("divergence:")).count(), fixture.calls.toString());
        for (Object item : view.getFinalAnswers()) {
            JSONObject finalAnswer = (JSONObject) item;
            assertTrue(!finalAnswer.getBooleanValue("fallback"), finalAnswer.toJSONString());
        }
    }

    @Test
    void rewrittenAnswerKeepsTheReasonForTheRewrite() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("C", "营收稳健", "F-1", "A", "需求偏强", "L-1"),
                answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject first = answerOf(view, "甲");
        assertTrue(!first.getBooleanValue("skipped"), first.toJSONString());
        assertTrue(first.getString("rewriteReason") != null && !first.getString("rewriteReason").isBlank(),
                first.toJSONString());
        assertTrue(answerOf(view, "乙").getString("rewriteReason") == null, answerOf(view, "乙").toJSONString());
    }

    @Test
    void consensusRestingMostlyOnGapsIsMarkedAsEvidenceThin() {
        Fixture fixture = new Fixture();
        String gapDriven = answer("A", "关税影响未能核实，暂按中性", "G-1", "A", "营收稳健", "F-1");
        fixture.answers("甲", gapDriven);
        fixture.answers("乙", gapDriven);
        fixture.answers("丙", gapDriven);

        fixture.service.run(meetingId, EPOCH);

        JSONArray conclusions = controller.getRoundtableV2(meetingId).getData().getResult().getJSONArray("conclusions");
        assertTrue(conclusions.getJSONObject(0).getBooleanValue("evidenceThin"), conclusions.toJSONString());
        assertTrue(!conclusions.getJSONObject(1).getBooleanValue("evidenceThin"), conclusions.toJSONString());
        ArgumentCaptor<String> conclusion = ArgumentCaptor.forClass(String.class);
        verify(fixture.writer).concludeIfCurrent(eq(meetingId), eq(EPOCH), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), conclusion.capture(), any(Date.class));
        assertEquals(1, conclusion.getValue().split("证据不足的共识", -1).length - 1, conclusion.getValue());
    }

    @Test
    void disputeSettledByTheReestimateIsMarkedAsResolvedAfterDispute() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "需求偏弱", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.finalAnswers("乙", withChangeReason(answer("A", "营收稳健", "F-1", "A", "订单支撑需求", "L-1"),
                "Q2", "质询后认可订单对需求的支撑"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        // Everyone agrees after the re-estimate, so no classification ran; the marker must not depend on it.
        assertTrue(view.getClassification() == null, view.getClassification() + "");
        JSONArray conclusions = view.getResult().getJSONArray("conclusions");
        assertTrue(!conclusions.getJSONObject(0).getBooleanValue("resolvedAfterDispute"), conclusions.toJSONString());
        assertTrue(conclusions.getJSONObject(1).getBooleanValue("resolvedAfterDispute"), conclusions.toJSONString());
    }

    @Test
    void moreThanThreeReasonsAreCutToTheFirstThreeInsteadOfRejectingTheAnswer() {
        Fixture fixture = new Fixture();
        JSONObject wordy = JSON.parseObject(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        JSONArray reasons = wordy.getJSONArray("answers").getJSONObject(0).getJSONArray("reasons");
        for (String text : List.of("毛利稳定", "现金流充裕", "订单饱满")) {
            JSONObject reason = new JSONObject(true);
            reason.put("text", text);
            reason.put("factIds", List.of("F-1"));
            reasons.add(reason);
        }
        fixture.answers("甲", wordy.toJSONString());
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        JSONObject first = answerOf(controller.getRoundtableV2(meetingId).getData(), "甲");
        assertTrue(!first.getBooleanValue("skipped") && first.getString("rewriteReason") == null, first.toJSONString());
        assertEquals(3, first.getJSONArray("answers").getJSONObject(0).getJSONArray("reasons").size(), first.toJSONString());
        assertEquals(1, fixture.calls.stream().filter("divergence:甲"::equals).count(), fixture.calls.toString());
    }

    @Test
    void theRewriteRequestListsEveryProblemAtOnce() {
        Fixture fixture = new Fixture();
        // An unknown option on Q2 and an unsourced number on Q1 in the same reply.
        fixture.answers("甲", answer("A", "营收增长37%", "F-1", "Z", "需求偏强", "L-1"),
                answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        JSONObject first = answerOf(controller.getRoundtableV2(meetingId).getData(), "甲");
        assertTrue(!first.getBooleanValue("skipped"), first.toJSONString());
        String reason = first.getString("rewriteReason");
        assertTrue(reason.contains("Z") && reason.contains("37%"), reason);
    }

    @Test
    void fewerThanTwoValidAnswersPausesTheMeetingAndResumeAsksTheInvalidOnesAgain() {
        Fixture fixture = new Fixture();
        String invalid = answer("A", "营收稳健", "F-1", "Z", "需求偏强", "L-1");
        fixture.answers("甲", invalid, invalid);
        fixture.answers("乙", invalid, invalid);
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("有效作答不足") && reason.getValue().contains("甲")
                && reason.getValue().contains("乙"), reason.getValue());
        assertEquals(1, controller.getRoundtableV2(meetingId).getData().getAnswers().size());
        verify(fixture.writer, never()).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));

        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        assertEquals(3, controller.getRoundtableV2(meetingId).getData().getResult().getIntValue("answeredCount"));
        assertEquals(1, fixture.calls.stream().filter("divergence:丙"::equals).count(), fixture.calls.toString());
    }

    @Test
    void membersSearchWhatTheirLensNeedsAndKeepItToThemselvesUntilCrossExamination() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\"]}", "{\"questions\":[]}")));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject own = factWhoseQuestionContains(view, "最新季度出货同比增速");
        assertEquals("F-2", own.getString("id"));
        assertEquals("甲", own.getString("askedBy"));
        assertEquals(3, view.getResearch().size(), view.getResearch().toString());
        // Back-to-back: only the asker sees it while answering; everyone sees it from the re-estimate on.
        assertTrue(memberPrompt(fixture, "divergence:甲").contains("出货同比增长20%"));
        assertTrue(!memberPrompt(fixture, "divergence:乙").contains("出货同比增长20%"));
        assertTrue(!memberPrompt(fixture, "divergence:丙").contains("出货同比增长20%"));
        assertTrue(memberPrompt(fixture, "reestimate:乙").contains("出货同比增长20%"));
    }

    @Test
    void similarQuestionsFromDifferentMembersAreEachSearchedWithoutAMatcher() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\"]}", "{\"questions\":[]}")));
        fixture.researchReplies.put("乙", new ArrayList<>(List.of(
                "{\"questions\":[\"上一季度出货量增长了多少？\"]}", "{\"questions\":[]}")));
        // A match would skip the second search, even though its question text differs.
        fixture.matchReplies.add("{\"matches\":[]}");
        fixture.matchReplies.add("{\"matches\":[{\"index\":1,\"factIds\":[\"F-2\"]}]}");

        fixture.service.run(meetingId, EPOCH);

        assertAll(
                () -> verify(fixture.reviewed, times(1)).search(anyString(), eq("最新季度出货同比增速是多少？"),
                        anyString(), anyLong()),
                () -> verify(fixture.reviewed, times(1)).search(anyString(), eq("上一季度出货量增长了多少？"),
                        anyString(), anyLong()),
                () -> assertFalse(fixture.calls.stream().anyMatch(call -> call.startsWith(MeetingCallContext.RESEARCH_MATCH + ":")),
                        fixture.calls.toString()));
        assertTrue(memberPrompt(fixture, "divergence:乙").contains("出货同比增长20%"));
        assertTrue(!memberPrompt(fixture, "divergence:丙").contains("出货同比增长20%"));
    }

    @Test
    void lowConfidenceAndVerifiedFactsNeverReplaceTheMembersPlannedSearches() {
        Fixture fixture = new Fixture();
        when(fixture.reviewed.search(anyString(), eq("目前订单规模有多大？"), anyString(), anyLong())).thenAnswer(invocation ->
                provisional(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                        "本次独立取证的订单规模81亿"));
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"目前订单规模有多大？\",\"2025年营收总额是多少？\"]}",
                "{\"questions\":[\"目前订单规模有多大？\"]}",
                "{\"questions\":[]}")));
        fixture.matchReplies.add("{\"matches\":[{\"index\":1,\"factIds\":[\"L-1\"]},{\"index\":2,\"factIds\":[\"F-1\"]}]}");

        fixture.service.run(meetingId, EPOCH);

        JSONArray rounds = researchOf(controller.getRoundtableV2(meetingId).getData(), "甲").getJSONArray("rounds");
        JSONArray first = rounds.getJSONObject(0).getJSONArray("questions");
        List<String> plans = fixture.memberPrompts.stream().filter(call -> call.startsWith("research_plan:甲|")).toList();
        assertAll(
                () -> verify(fixture.reviewed, times(1)).search(anyString(), eq("目前订单规模有多大？"), anyString(), anyLong()),
                () -> verify(fixture.reviewed, times(1)).search(anyString(), eq("2025年营收总额是多少？"), anyString(), anyLong()),
                () -> verify(fixture.reviewed, times(2)).search(anyString(), org.mockito.ArgumentMatchers.contains("订单规模"),
                        anyString(), anyLong()),
                () -> assertEquals(1, rounds.size(), "a repeated exact question is already asked"),
                () -> assertEquals(2, first.size()),
                () -> assertSearchedOnly(first.getJSONObject(0)),
                () -> assertSearchedOnly(first.getJSONObject(1)),
                () -> assertFalse(plans.get(1).contains("【低置信线索（未核原文）】"), plans.get(1)),
                () -> assertTrue(plans.get(1).contains("待核验的订单规模80亿") && plans.get(1).contains("2025年营收：100亿元")
                                && plans.get(1).contains("本次独立取证的订单规模81亿"),
                        "the member still sees the shared base and its own findings"),
                () -> assertFalse(fixture.calls.stream().anyMatch(call -> call.startsWith(MeetingCallContext.RESEARCH_MATCH + ":")),
                        fixture.calls.toString()));
    }

    private static void assertSearchedOnly(JSONObject line) {
        assertAll(
                () -> assertTrue(line.getJSONArray("searched") != null && !line.getJSONArray("searched").isEmpty(), line.toJSONString()),
                () -> assertFalse(line.containsKey("reused"), line.toJSONString()),
                () -> assertFalse(line.containsKey("leads"), line.toJSONString()),
                () -> assertFalse(line.containsKey("independentOf"), line.toJSONString()));
    }

    @Test
    void theSameExactQuestionInOneMeetingUsesItsStoredLedgerResult() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        for (String name : List.of("甲", "乙", "丙")) fixture.answers(name, agree);
        String question = "最新季度出货同比增速是多少？";
        for (String name : List.of("甲", "乙")) fixture.researchReplies.put(name, new ArrayList<>(List.of(
                "{\"questions\":[\"" + question + "\"]}", "{\"questions\":[]}")));

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, times(1)).search(anyString(), eq(question), anyString(), anyLong());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        for (String name : List.of("甲", "乙")) {
            assertSearchedOnly(researchOf(view, name).getJSONArray("rounds")
                    .getJSONObject(0).getJSONArray("questions").getJSONObject(0));
            assertTrue(memberPrompt(fixture, "divergence:" + name).contains("出货同比增长20%"));
        }
        assertFalse(fixture.calls.stream().anyMatch(call -> call.startsWith(MeetingCallContext.RESEARCH_MATCH + ":")),
                fixture.calls.toString());
    }

    @Test
    void roundtableGivesEveryBaseAndMemberEvidenceQuestionTwentyMinutes() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        for (String name : List.of("甲", "乙", "丙")) fixture.answers(name, agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\"]}", "{\"questions\":[]}")));

        fixture.service.run(meetingId, EPOCH);

        ArgumentCaptor<Long> timeout = ArgumentCaptor.forClass(Long.class);
        verify(fixture.reviewed, times(4)).search(anyString(), anyString(), anyString(), timeout.capture());
        assertEquals(List.of(1_200_000L, 1_200_000L, 1_200_000L, 1_200_000L), timeout.getAllValues());
    }

    private static JSONObject researchOf(RoundtableV2ViewVO view, String memberName) {
        for (Object item : view.getResearch()) {
            if (memberName.equals(((JSONObject) item).getString("memberName"))) return (JSONObject) item;
        }
        throw new AssertionError("no research by " + memberName);
    }

    @Test
    void theMatcherCannotPassOffAMissingOrGapFactAsAnAnswer() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\",\"海外关税对利润的影响有多大？\"]}",
                "{\"questions\":[]}")));
        fixture.matchReplies.add("{\"matches\":[{\"index\":1,\"factIds\":[\"F-99\"]},{\"index\":2,\"factIds\":[\"G-1\"]}]}");

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, times(1)).search(anyString(), org.mockito.ArgumentMatchers.contains("出货"),
                anyString(), anyLong());
        verify(fixture.reviewed, times(2)).search(anyString(), org.mockito.ArgumentMatchers.contains("关税"),
                anyString(), anyLong());
    }

    @Test
    void aMemberMayAskFollowUpQuestionsForAtMostThreeRounds() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"海外关税问题一？\",\"海外关税问题二？\"]}",
                "{\"questions\":[\"海外关税问题三？\"]}",
                "{\"questions\":[\"海外关税问题四？\"]}",
                "{\"questions\":[\"海外关税问题五？\"]}")));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(3, fixture.calls.stream().filter("research_plan:甲"::equals).count(), fixture.calls.toString());
        // One shared-base search plus every question of the three rounds, however many each round asked.
        verify(fixture.reviewed, times(5)).search(anyString(), org.mockito.ArgumentMatchers.contains("关税"),
                anyString(), anyLong());
    }

    @Test
    void moderatorMayNotOfferAnInsufficientInformationOption() {
        Fixture fixture = new Fixture();
        fixture.moderatorReplies.add(CARD.replace("拖累股价", "信息不足，难以判断"));
        fixture.moderatorReplies.add(CARD);
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(2, fixture.calls.stream().filter("issue_card:主持人"::equals).count(), fixture.calls.toString());
        assertTrue(!controller.getRoundtableV2(meetingId).getData().getIssueCard().toJSONString().contains("信息不足"));
        assertTrue(fixture.moderatorPrompts.get(0).contains("不要设置"), fixture.moderatorPrompts.get(0));
    }

    @Test
    void researchInProgressIsVisibleBeforeTheMemberFinishes() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\",\"海外关税对利润的影响有多大？\"]}",
                "{\"questions\":[]}")));
        // The user pauses the meeting while 甲's first question is being searched.
        org.mockito.Mockito.doAnswer(invocation -> {
            fixture.room.setStatus(MeetingStatusEnum.PAUSED.getCode());
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    "最新季度出货同比增长20%");
        }).when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("最新季度出货"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = fixture.service.view(meetingId);
        assertEquals(1, view.getResearch().size(), view.getResearch().toString());
        JSONObject live = view.getResearch().getJSONObject(0);
        assertEquals("甲", live.getString("memberName"));
        assertTrue(live.getBooleanValue("inProgress"), live.toJSONString());
        JSONArray lines = live.getJSONArray("rounds").getJSONObject(0).getJSONArray("questions");
        assertEquals(1, lines.size(), live.toJSONString());
        assertEquals("最新季度出货同比增速是多少？", lines.getJSONObject(0).getString("question"));
        assertEquals("F-2", lines.getJSONObject(0).getJSONArray("searched").getString(0));
    }

    @Test
    void runningResearchShowsPendingQuestionsInTheRoundInFlight() {
        Fixture fixture = new Fixture();
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\"]}",
                "{\"questions\":[\"海外业务营收是多少？\",\"全球黄金ETF持仓是多少吨？\",\"央行最新黄金储备是多少吨？\"]}")));
        List<RoundtableV2ViewVO> snapshots = new ArrayList<>();
        // Read while the next search is in flight, after round 1 and one line of round 2 were published.
        org.mockito.Mockito.doAnswer(invocation -> {
            assertEquals(MeetingStatusEnum.IN_PROGRESS.getCode(), fixture.room.getStatus());
            snapshots.add(fixture.service.view(meetingId));
            fixture.room.setStatus(MeetingStatusEnum.PAUSED.getCode());
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    "全球黄金ETF持仓为3000吨");
        }).when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("ETF"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        assertEquals(1, snapshots.size(), "the view was captured during the running member's second round");
        RoundtableV2ViewVO view = snapshots.get(0);
        assertEquals(1, view.getResearch().size(), "the other members have not started");
        assertTrue(view.getAnswers().isEmpty(), "the researching member has not answered yet");
        JSONObject live = researchOf(view, "甲");
        assertTrue(live.getBooleanValue("inProgress"), live.toJSONString());
        JSONArray rounds = live.getJSONArray("rounds");
        assertEquals(2, rounds.size(), "both the completed round and the round in flight remain visible");
        assertEquals(1, rounds.getJSONObject(0).getIntValue("round"));
        assertEquals("最新季度出货同比增速是多少？",
                rounds.getJSONObject(0).getJSONArray("questions").getJSONObject(0).getString("question"));
        JSONObject current = rounds.getJSONObject(1);
        assertEquals(2, current.getIntValue("round"));
        JSONArray done = current.getJSONArray("questions");
        assertEquals(1, done.size(), "only the completed line belongs in questions");
        assertEquals("海外业务营收是多少？", done.getJSONObject(0).getString("question"));
        assertFalse(done.getJSONObject(0).getJSONArray("searched").isEmpty());
        assertEquals(JSON.parseArray("[\"全球黄金ETF持仓是多少吨？\",\"央行最新黄金储备是多少吨？\"]"),
                current.getJSONArray("pending"),
                "pending includes the in-flight search and later planned questions, excluding completed lines");
    }

    @ParameterizedTest
    @CsvSource({"FACT", "SEARCH"})
    void interventionDuringResearchAppliesBeforeTheNextQuestionAndReachesEveryUnansweredMember(String type) {
        Fixture fixture = interventionResearchFixture("甲", "介入前出货是多少？", "当前出货是多少？", "后续出货是多少？");
        queueInterventionDuringSearch(fixture, type, "当前出货是多少？");
        List<RoundtableV2ViewVO> beforeNextQuestion = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            beforeNextQuestion.add(fixture.service.view(meetingId));
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    "后续自主取证出货同比增长23%");
        }).when(fixture.reviewed).search(anyString(), eq("后续出货是多少？"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = fixture.service.view(meetingId);
        assertNotNull(view.getResult(), "the fixture must finish the meeting");
        assertEquals(1, beforeNextQuestion.size());
        JSONObject applied = beforeNextQuestion.get(0).getInterventions().getJSONObject(0);
        assertAll(
                () -> assertEquals("APPLIED", applied.getString("status"), "applied before question k+1 starts"),
                () -> assertResearchBoundary(applied, 21L, "甲", 1, 2, List.of()),
                () -> assertTrue(memberPrompt(fixture, "divergence:甲").contains(INTERVENTION_FACT),
                        "the researching member's blind answer must see the user fact"),
                () -> assertTrue(memberPrompt(fixture, "divergence:乙").contains(INTERVENTION_FACT)),
                () -> assertTrue(memberPrompt(fixture, "divergence:丙").contains(INTERVENTION_FACT)),
                () -> assertTrue(fixture.memberPrompts.stream().filter(p -> p.startsWith("research_plan:甲|"))
                        .skip(1).findFirst().orElseThrow().contains(INTERVENTION_FACT),
                        "the next round is planned with the added shared fact"),
                () -> assertUniqueInterventionFacts(view),
                () -> assertTrue(memberPrompt(fixture, "divergence:甲").contains("后续自主取证出货同比增长23%")),
                () -> assertFalse(memberPrompt(fixture, "reestimate:甲").contains(AFTER_ANSWER_MARK)),
                () -> assertEquals(applied.getJSONArray("factIds"), view.getInterventions().getJSONObject(0).getJSONArray("factIds")));
    }

    @ParameterizedTest
    @CsvSource({"FACT", "SEARCH"})
    void interventionOnTheLastQuestionIsSharedBeforeTheNextRoundIsPlanned(String type) {
        Fixture fixture = interventionResearchFixture("甲", "首轮出货是多少？");
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"首轮出货是多少？\"]}",
                "{\"questions\":[\"当前出货是多少？\"]}", "{\"questions\":[]}")));
        queueInterventionDuringSearch(fixture, type, "当前出货是多少？");

        fixture.service.run(meetingId, EPOCH);

        List<String> plans = fixture.memberPrompts.stream().filter(p -> p.startsWith("research_plan:甲|")).toList();
        assertEquals(3, plans.size());
        assertAll(
                () -> assertTrue(plans.get(2).contains(INTERVENTION_FACT), "the round after the last question sees the fact"),
                () -> assertTrue(memberPrompt(fixture, "divergence:甲").contains(INTERVENTION_FACT)),
                () -> assertResearchBoundary(fixture.service.view(meetingId).getInterventions().getJSONObject(0),
                        21L, "甲", 2, 1, List.of()));
    }

    @ParameterizedTest
    @CsvSource({"FACT", "SEARCH"})
    void onlyMembersWhoAlreadyAnsweredSeeTheUserFactMarkedInTheirReestimate(String type) {
        Fixture fixture = interventionResearchFixture("乙", "当前出货是多少？", "后续出货是多少？");
        queueInterventionDuringSearch(fixture, type, "当前出货是多少？");

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = fixture.service.view(meetingId);
        assertNotNull(view.getResult());
        String first = memberPrompt(fixture, "reestimate:甲");
        String second = memberPrompt(fixture, "reestimate:乙");
        assertAll(
                () -> assertFalse(memberPrompt(fixture, "divergence:甲").contains(INTERVENTION_FACT)),
                () -> assertTrue(memberPrompt(fixture, "divergence:乙").contains(INTERVENTION_FACT)),
                () -> assertTrue(factLine(first, INTERVENTION_FACT).contains(AFTER_ANSWER_MARK),
                        "the late fact itself is marked for the member who had answered"),
                () -> assertFalse(factLine(first, "2025年营收：100亿元").contains(AFTER_ANSWER_MARK),
                        "the marker must not label facts available before the answer"),
                () -> assertFalse(factLine(second, INTERVENTION_FACT).contains(AFTER_ANSWER_MARK)),
                () -> assertFalse(factLine(memberPrompt(fixture, "reestimate:丙"), INTERVENTION_FACT).contains(AFTER_ANSWER_MARK)),
                () -> assertResearchBoundary(view.getInterventions().getJSONObject(0), 22L, "乙", 1, 1, List.of(21L)));
    }

    @ParameterizedTest
    @CsvSource({"FACT", "SEARCH"})
    void resumeAfterAMidResearchInterventionKeepsItsApplicationAndFactIds(String type) {
        Fixture fixture = interventionResearchFixture("甲", "当前出货是多少？", "恢复后出货是多少？");
        queueInterventionDuringSearch(fixture, type, "当前出货是多少？");
        org.mockito.Mockito.doThrow(new MeetingReviewedEvidenceService.EvidenceRejected(
                MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED))
                .when(fixture.reviewed).search(anyString(), eq("恢复后出货是多少？"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        RoundtableV2ViewVO paused = fixture.service.view(meetingId);
        assertTrue(paused.getAnswers().isEmpty(), "pause before the researching member answers");
        JSONObject before = paused.getInterventions().getJSONObject(0);
        assertEquals(1, researchOf(paused, "甲").getJSONArray("rounds").getJSONObject(0).getJSONArray("questions").size());

        // Recreate the service so only stored interventions and the research checkpoint survive.
        Fixture resumed = interventionResearchFixture("甲");
        resumed.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = resumed.service.view(meetingId);
        assertNotNull(view.getResult(), "the resumed meeting must finish");
        assertEquals(1, view.getInterventions().size());
        JSONObject after = view.getInterventions().getJSONObject(0);
        assertAll(
                () -> assertEquals("APPLIED", before.getString("status"), "applied before the pause"),
                () -> assertResearchBoundary(before, 21L, "甲", 1, 1, List.of()),
                () -> assertEquals("APPLIED", after.getString("status")),
                () -> assertNotNull(before.getString("appliedAt")),
                () -> assertEquals(before.getString("appliedAt"), after.getString("appliedAt"), "resume must not reapply"),
                () -> assertEquals(before.getJSONObject("appliedAtBoundary"), after.getJSONObject("appliedAtBoundary")),
                () -> assertEquals(before.getJSONArray("factIds"), after.getJSONArray("factIds")),
                () -> assertEquals(before.getJSONArray("facts"), after.getJSONArray("facts")),
                () -> assertUniqueInterventionFacts(view),
                () -> assertTrue(memberPrompt(resumed, "divergence:甲").contains(INTERVENTION_FACT)),
                () -> assertTrue(memberPrompt(resumed, "divergence:乙").contains(INTERVENTION_FACT)),
                () -> assertTrue(memberPrompt(resumed, "divergence:甲").contains("当前自主取证出货同比增长21%")),
                () -> assertTrue(memberPrompt(resumed, "divergence:甲").contains("最新季度出货同比增长20%")));
        JSONArray questions = researchOf(view, "甲").getJSONArray("rounds").getJSONObject(0).getJSONArray("questions");
        assertEquals(2, questions.size(), "the completed line is retained exactly once");
        verify(resumed.reviewed, never()).search(anyString(), eq("当前出货是多少？"), anyString(), anyLong());
        verify(resumed.reviewed, never()).search(anyString(), eq(INTERVENTION_SEARCH), anyString(), anyLong());
    }

    @Test
    void askQueuedDuringResearchStillWaitsForEveryBlindAnswer() {
        Fixture fixture = interventionResearchFixture("甲", "当前出货是多少？", "后续出货是多少？");
        org.mockito.Mockito.doAnswer(invocation -> {
            fixture.service.intervene(meetingId, intervention("ASK", "你为什么认为需求偏强？", null, 22L));
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    "当前出货同比增长21%");
        }).when(fixture.reviewed).search(anyString(), eq("当前出货是多少？"), anyString(), anyLong());
        List<RoundtableV2ViewVO> beforeNextQuestion = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            beforeNextQuestion.add(fixture.service.view(meetingId));
            assertFalse(fixture.calls.contains("human_reply:乙"), "ASK must not run at a research boundary");
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    "后续出货同比增长23%");
        }).when(fixture.reviewed).search(anyString(), eq("后续出货是多少？"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        assertEquals(1, beforeNextQuestion.size());
        assertEquals("QUEUED", beforeNextQuestion.get(0).getInterventions().getJSONObject(0).getString("status"));
        assertTrue(fixture.calls.indexOf("human_reply:乙") > fixture.calls.indexOf("divergence:丙"), fixture.calls.toString());
        assertEquals("APPLIED", fixture.service.view(meetingId).getInterventions().getJSONObject(0).getString("status"));
        assertTrue(memberPrompt(fixture, "reestimate:甲").contains("你为什么认为需求偏强？"));
    }

    private static final String INTERVENTION_FACT = "用户新资料：供应商确认新增产能已经投产";
    private static final String INTERVENTION_SEARCH = "供应商新增产能是否已经投产？";
    private static final String AFTER_ANSWER_MARK = "【你作答之后由用户加入】";

    private Fixture interventionResearchFixture(String memberName, String... questions) {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        for (String name : List.of("甲", "乙", "丙")) fixture.answers(name, agree);
        fixture.researchReplies.put(memberName, new ArrayList<>(List.of(
                JSON.toJSONString(Map.of("questions", List.of(questions))), "{\"questions\":[]}")));
        for (AiMeetingMember member : fixture.members.selectByMeetingId(meetingId)) {
            when(fixture.members.selectById(member.getId())).thenReturn(member);
        }
        return fixture;
    }

    private void queueInterventionDuringSearch(Fixture fixture, String type, String question) {
        org.mockito.Mockito.doAnswer(invocation -> {
            JSONObject queued = fixture.service.intervene(meetingId, intervention(type,
                    "FACT".equals(type) ? INTERVENTION_FACT : INTERVENTION_SEARCH, "供应商公告", null));
            assertEquals("QUEUED", queued.getString("status"), "the in-flight question is not interrupted");
            assertEquals("QUEUED", fixture.service.view(meetingId).getInterventions().getJSONObject(0).getString("status"));
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                    "当前自主取证出货同比增长21%");
        }).when(fixture.reviewed).search(anyString(), eq(question), anyString(), anyLong());
        org.mockito.Mockito.doAnswer(invocation -> crossChecked(invocation.getArgument(0), invocation.getArgument(1),
                invocation.getArgument(2), INTERVENTION_FACT))
                .when(fixture.reviewed).search(anyString(), eq(INTERVENTION_SEARCH), anyString(), anyLong());
    }

    private static void assertResearchBoundary(JSONObject intervention, long memberId, String memberName,
                                               int round, int question, List<Long> answeredMemberIds) {
        // Public JSON contract: phase uses live-view keys; round and question are one-based within the member.
        JSONObject boundary = intervention.getJSONObject("appliedAtBoundary");
        assertNotNull(boundary, "an applied intervention must identify where it took effect");
        assertAll(
                () -> assertEquals("research", boundary.getString("phase")),
                () -> assertEquals(memberId, boundary.getLongValue("memberId")),
                () -> assertEquals(memberName, boundary.getString("memberName")),
                () -> assertEquals(round, boundary.getIntValue("round")),
                () -> assertEquals(question, boundary.getIntValue("question")),
                () -> assertEquals(memberName + "第 " + round + " 轮第 " + question + " 题之后", boundary.getString("label")),
                () -> assertEquals(answeredMemberIds, boundary.getJSONArray("answeredMemberIds").toJavaList(Long.class)));
    }

    private static void assertUniqueInterventionFacts(RoundtableV2ViewVO view) {
        List<String> ids = view.getFacts().stream().map(item -> ((JSONObject) item).getString("id")).toList();
        assertTrue(ids.stream().allMatch(id -> id != null && id.matches("[FLG]-[0-9]+")), ids.toString());
        assertEquals(ids.size(), new java.util.HashSet<>(ids).size(), "all facts keep distinct ids: " + ids);
        assertEquals(1, view.getFacts().stream().filter(item -> INTERVENTION_FACT.equals(
                ((JSONObject) item).getString("statement"))).count(), "the intervention fact appears exactly once");
    }

    private static String factLine(String prompt, String statement) {
        return prompt.lines().filter(line -> line.contains(statement)).findFirst()
                .orElseThrow(() -> new AssertionError("fact missing from prompt: " + statement));
    }

    @Test
    void userFactIsTrustedAndSeenByEveryMemberWhoAnswersAfterIt() {
        Fixture fixture = new Fixture();
        String cites = answer("A", "三季度营收同比增长37%", "F-2", "A", "需求偏强", "L-1");
        fixture.answers("甲", cites);
        fixture.answers("乙", cites);
        fixture.answers("丙", cites);
        fixture.service.intervene(meetingId, intervention("FACT", "公司三季度营收同比增长37%", "公司业绩说明会纪要", null));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject fact = factWhoseQuestionContains(view, "用户补充");
        assertEquals("F-2", fact.getString("id"));
        assertEquals("F", fact.getString("tier"));
        assertTrue(fact.getBooleanValue("userProvided"), fact.toJSONString());
        assertEquals("公司业绩说明会纪要", fact.getString("source"));
        JSONObject first = answerOf(view, "甲");
        assertTrue(!first.getBooleanValue("skipped") && first.getString("rewriteReason") == null, first.toJSONString());
        assertTrue(memberPrompt(fixture, "divergence:甲").contains("营收同比增长37%"));
        JSONObject applied = view.getInterventions().getJSONObject(0);
        assertEquals("APPLIED", applied.getString("status"));
        assertEquals(List.of("F-2"), applied.getJSONArray("factIds").toJavaList(String.class));
        assertTrue(view.getResult().getJSONArray("conclusions").getJSONObject(0).getBooleanValue("userInfluenced"));
    }

    @Test
    void userQuestionIsSearchedThroughReviewedSearch() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.service.intervene(meetingId, intervention("SEARCH", "最新季度出货同比增速是多少？", null, null));

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, times(1)).search(anyString(), org.mockito.ArgumentMatchers.contains("出货"),
                anyString(), anyLong());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject found = factWhoseQuestionContains(view, "最新季度出货同比增速");
        assertEquals("你", found.getString("askedBy"));
        assertEquals("APPLIED", view.getInterventions().getJSONObject(0).getString("status"));
    }

    @Test
    void aQuestionToAMemberIsAnsweredAfterTheAnswersAndHeardInTheReestimate() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.service.intervene(meetingId, intervention("ASK", "你为什么认为需求偏强？", null, 22L));

        fixture.service.run(meetingId, EPOCH);

        // Asked before the meeting ran, answered only once every member had answered back to back.
        assertTrue(fixture.calls.indexOf("human_reply:乙") > fixture.calls.indexOf("divergence:丙"), fixture.calls.toString());
        JSONObject applied = controller.getRoundtableV2(meetingId).getData().getInterventions().getJSONObject(0);
        assertEquals("APPLIED", applied.getString("status"));
        assertEquals("乙", applied.getString("targetName"));
        assertTrue(applied.getString("reply").contains("维持原判"), applied.toJSONString());
        String reestimate = memberPrompt(fixture, "reestimate:甲");
        assertTrue(reestimate.contains("你为什么认为需求偏强") && reestimate.contains("维持原判"), reestimate);
    }

    @Test
    void interventionAfterTheMeetingEndedIsRefused() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.service.run(meetingId, EPOCH);
        fixture.room.setStatus(MeetingStatusEnum.CONCLUDED.getCode());

        IllegalStateException refused = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.intervene(meetingId, intervention("FACT", "补充一条", null, null)));

        assertTrue(refused.getMessage().contains("已结束"), refused.getMessage());
    }

    @Test
    void aGen10OutageIsRetriedInsteadOfBecomingAGap() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        int[] attempts = {0};
        org.mockito.Mockito.doAnswer(invocation -> {
            if (attempts[0]++ == 0) throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_REVIEW_ERROR");
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), "2025年营收：100亿元");
        }).when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("营收"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("F", factWhoseQuestionContains(view, "营收").getString("tier"), view.getFacts().toJSONString());
        assertEquals(2, attempts[0]);
    }

    @Test
    void aPersistentOutagePausesTheMeetingAndResumeSearchesTheQuestionAgain() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        boolean[] down = {true};
        org.mockito.Mockito.doAnswer(invocation -> {
            if (down[0]) throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_REVIEW_ERROR");
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), "2025年营收：100亿元");
        }).when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("营收"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("审核搜索暂时不可用") && reason.getValue().contains("营收"), reason.getValue());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getFacts().isEmpty());

        down[0] = false;
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("F", factWhoseQuestionContains(view, "营收").getString("tier"), view.getFacts().toJSONString());
        assertTrue(view.getResult() != null);
    }

    @Test
    void aQuestionThatStillFailsAfterAResumeIsFinallyRecordedAsAGap() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "L-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        org.mockito.Mockito.doThrow(new MeetingReviewedEvidenceService.EvidenceRejected("N8N_REVIEW_ERROR"))
                .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("营收"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject gap = factWhoseQuestionContains(view, "营收");
        assertEquals("G", gap.getString("tier"), gap.toJSONString());
        assertTrue(gap.getString("reason").contains("RETRIES_EXHAUSTED"), gap.toJSONString());
        assertTrue(view.getResult() != null, "the meeting goes on once the question is given up");
    }

    // Meeting 101 (2026-11-09): each resume planned the member's research from round 1 again, so what round 1 had
    // found was lost and the question that kept timing out came back in new words, pausing the meeting once more.
    @Test
    void aResumedMemberGoesOnWithTheQuestionsItHadAlreadyPlanned() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\",\"全球黄金ETF持仓是多少吨？\"]}",
                "{\"questions\":[]}")));
        org.mockito.Mockito.doThrow(new MeetingReviewedEvidenceService.EvidenceRejected("N8N_REVIEW_ERROR"))
                .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("ETF"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        // The only plan after the resume is round 2's: it sees what round 1 found and what round 1 asked.
        List<String> plans = fixture.memberPrompts.stream().filter(call -> call.startsWith("research_plan:甲|")).toList();
        assertEquals(2, plans.size(), fixture.calls.toString());
        assertTrue(plans.get(1).contains("最新季度出货同比增长20%") && plans.get(1).contains("全球黄金ETF持仓是多少吨？"),
                plans.get(1));
        // The answered question is not searched again; the failing one is asked again as planned and given up.
        verify(fixture.reviewed, times(1)).search(anyString(), org.mockito.ArgumentMatchers.contains("出货"),
                anyString(), anyLong());
        verify(fixture.reviewed, times(8)).search(anyString(), org.mockito.ArgumentMatchers.contains("ETF"),
                anyString(), anyLong());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONArray first = researchOf(view, "甲").getJSONArray("rounds").getJSONObject(0).getJSONArray("questions");
        assertEquals(2, first.size(), first.toJSONString());
        JSONObject gap = factWhoseQuestionContains(view, "ETF");
        assertEquals("G", gap.getString("tier"), gap.toJSONString());
        assertTrue(gap.getString("reason").contains("RETRIES_EXHAUSTED"), gap.toJSONString());
        assertTrue(memberPrompt(fixture, "divergence:甲").contains("出货同比增长20%"));
        assertTrue(view.getResult() != null, "the meeting goes on past the member");
    }

    @Test
    void aResumeKeepsCompletedSearchesWithoutMatchingOrIssuingOldFactLeads() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新订单规模是多少？\",\"2025年营收是多少？\",\"全球黄金ETF持仓是多少吨？\"]}",
                "{\"questions\":[\"最新订单规模是多少？\"]}",
                "{\"questions\":[]}")));
        fixture.matchReplies.add("{\"matches\":[{\"index\":1,\"factIds\":[\"L-1\"]},{\"index\":2,\"factIds\":[\"F-1\"]}]}");
        org.mockito.Mockito.doThrow(new MeetingReviewedEvidenceService.EvidenceRejected("N8N_REVIEW_ERROR"))
                .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("ETF"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        List<String> plans = fixture.memberPrompts.stream().filter(call -> call.startsWith("research_plan:甲|")).toList();
        JSONArray rounds = researchOf(controller.getRoundtableV2(meetingId).getData(), "甲").getJSONArray("rounds");
        JSONArray first = rounds.getJSONObject(0).getJSONArray("questions");
        assertEquals(3, first.size(), first.toJSONString());
        assertAll(
                () -> assertEquals(0, fixture.calls.stream().filter((MeetingCallContext.RESEARCH_MATCH + ":管理员")::equals).count(),
                        fixture.calls.toString()),
                () -> assertEquals(2, plans.size(), "the already searched question does not create a third plan"),
                () -> assertFalse(plans.get(1).contains("【低置信线索（未核原文）】"), plans.get(1)),
                () -> assertSearchedOnly(first.getJSONObject(0)),
                () -> assertSearchedOnly(first.getJSONObject(1)),
                () -> assertSearchedOnly(first.getJSONObject(2)),
                () -> assertEquals(1, rounds.size()),
                () -> verify(fixture.reviewed, times(8)).search(anyString(), org.mockito.ArgumentMatchers.contains("ETF"),
                        anyString(), anyLong()));
    }

    @Test
    void anOldCheckpointSearchesPendingVerifiedAndLowConfidenceMatchesOnResume() throws IOException {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        for (String name : List.of("甲", "乙", "丙")) fixture.answers(name, agree);
        JSONObject legacy = JSON.parseObject(Files.readString(Path.of(
                "src/test/resources/fixtures/research-legacy-c4.json")));
        records.insert(record(meetingId, "ISSUE_CARD", legacy.getJSONObject("issueCard").toJSONString()));
        records.insert(record(meetingId, "FACT_BASE", JSON.toJSONString(legacy.getJSONArray("facts").subList(0, 2))));
        JSONObject checkpoint = legacy.getJSONObject("checkpoint");
        var stored = record(meetingId, "RESEARCH_PROGRESS", checkpoint.toJSONString());
        stored.setMemberId(21L);
        records.insert(stored);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONArray rounds = researchOf(view, "甲").getJSONArray("rounds");
        JSONArray resumed = rounds.getJSONObject(1).getJSONArray("questions");
        assertAll(
                () -> assertEquals(checkpoint.getJSONArray("rounds").getJSONObject(0), rounds.getJSONObject(0),
                        "historical completed lines are not rewritten"),
                () -> assertEquals(checkpoint.getJSONArray("lines").getJSONObject(0), resumed.getJSONObject(0),
                        "a completed line in the current round is also retained"),
                () -> verify(fixture.reviewed, never()).search(anyString(), eq("最新订单规模是多少？"), anyString(), anyLong()),
                () -> verify(fixture.reviewed, times(1)).search(anyString(), eq("2025年营收总额是多少？"), eq("2026-12-01"), anyLong()),
                () -> verify(fixture.reviewed, times(1)).search(anyString(), eq("目前订单规模有多大？"), eq("2026-12-01"), anyLong()),
                () -> assertEquals(3, resumed.size()),
                () -> assertSearchedOnly(resumed.getJSONObject(1)),
                () -> assertSearchedOnly(resumed.getJSONObject(2)),
                () -> assertTrue(memberPrompt(fixture, "divergence:甲").contains("独立核实订单规模81亿元"),
                        "the checkpoint's own findings stay visible"),
                () -> assertEquals(1, fixture.calls.stream().filter("research_plan:甲"::equals).count(),
                        "only the next round is planned; stored pending questions are kept"),
                () -> assertFalse(fixture.calls.stream().anyMatch(call -> call.startsWith(MeetingCallContext.RESEARCH_MATCH + ":")),
                        fixture.calls.toString()));
    }

    @Test
    void anEmptyApiBalancePausesAtOnceAndNeverTurnsTheQuestionIntoAGap() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        int[] attempts = {0};
        boolean[] empty = {true};
        org.mockito.Mockito.doAnswer(invocation -> {
            attempts[0]++;
            if (empty[0]) throw new MeetingReviewedEvidenceService.EvidenceRejected(
                    MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED);
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), "2025年营收：100亿元");
        }).when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("营收"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        assertEquals(1, attempts[0], "waiting does not refill a balance, so it is not retried");
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("余额") && reason.getValue().contains("营收"), reason.getValue());

        // A resume before topping up pauses again instead of giving the question up.
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);
        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getFacts().isEmpty());

        empty[0] = false;
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("F", factWhoseQuestionContains(view, "营收").getString("tier"), view.getFacts().toJSONString());
        assertTrue(view.getResult() != null);
    }

    @Test
    void evidenceAndResearchQuestionsAreAskedToNameTheirType() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);

        fixture.service.run(meetingId, EPOCH);

        String card = fixture.moderatorPrompts.get(0);
        assertTrue(card.contains("【当日】") && card.contains("【区间】") && card.contains("【最新】") && card.contains("【预测】"), card);
        assertTrue(card.contains("【公司】") && card.contains("【市场】"), card);
        String research = fixture.memberPrompts.stream()
                .filter(prompt -> prompt.startsWith(MeetingCallContext.RESEARCH_PLAN + ":")).findFirst().orElseThrow();
        assertTrue(research.contains("【当日】") && research.contains("【最新】"), research);
    }

    @Test
    void anUnconfiguredApiSearchPausesTheMeetingLikeAMissingToken() {
        Fixture fixture = new Fixture();
        org.mockito.Mockito.doThrow(new MeetingReviewedEvidenceService.EvidenceRejected("API_SEARCH_MODEL_MISSING"))
                .when(fixture.reviewed).search(anyString(), anyString(), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("配置不全"), reason.getValue());
    }

    @Test
    void anApiSearchOutageIsRetriedLikeAGen10One() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        int[] attempts = {0};
        org.mockito.Mockito.doAnswer(invocation -> {
            if (attempts[0]++ == 0) throw new MeetingReviewedEvidenceService.EvidenceRejected("API_HTTP_503");
            return crossChecked(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), "2025年营收：100亿元");
        }).when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("营收"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("F", factWhoseQuestionContains(view, "营收").getString("tier"), view.getFacts().toJSONString());
        assertEquals(2, attempts[0]);
    }

    @Test
    void oneModelsVerifiedQuoteFromTheApiEntersAsALowConfidenceLead() {
        Fixture fixture = new Fixture();
        String agree = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        org.mockito.Mockito.doAnswer(invocation -> apiLead(invocation.getArgument(0), invocation.getArgument(1),
                invocation.getArgument(2), "在手订单约80亿元"))
                .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("订单"), anyString(), anyLong());

        fixture.service.run(meetingId, EPOCH);

        JSONObject lead = factWhoseQuestionContains(controller.getRoundtableV2(meetingId).getData(), "订单");
        assertEquals("L", lead.getString("tier"), lead.toJSONString());
        assertEquals("https://example.org/one-model", lead.getString("source"));
    }

    @Test
    void resumeReusesStoredIssueCardFactsAndAnswers() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        doThrow(new MeetingReviewedEvidenceService.EvidenceRejected("MEETING_RUN_STALE"))
                .doNothing()
                .when(fixture.writer).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                        nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));

        fixture.service.run(meetingId, EPOCH);
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        // moderator 1 + research plans 3 + first-round answers 3 + red team on the leading consensus 1 + re-estimates 3
        verify(fixture.orchestrator, times(11)).callModelStrict(anyString(), anyString(), anyString(),
                nullable(Integer.class));
        verify(fixture.reviewed, times(3)).search(anyString(), anyString(), anyString(), anyLong());
        verify(fixture.writer, times(2)).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));
    }

    @Test
    void crossExamRedTeamAndReestimateDriveTheFinalSummary() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "2025年营收：100亿元，增长稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "订单规模80亿元，增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.finalAnswers("乙", withChangeReason(answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"),
                "Q2", "质询后认可需求偏强"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject dispute = view.getAgenda().getJSONArray("disputes").getJSONObject(0);
        assertEquals("Q2", dispute.getString("questionId"));
        assertEquals("甲", dispute.getJSONObject("a").getString("memberName"));
        assertEquals("乙", dispute.getJSONObject("b").getString("memberName"));
        assertEquals("丙", view.getRedTeam().getString("memberName"));
        assertEquals("Q1", view.getRedTeam().getString("questionId"));
        assertEquals(1, view.getCrossExams().size());
        assertTrue(view.getCrossExams().getJSONObject(0).getString("question").length() > 0);
        assertTrue(view.getCrossExams().getJSONObject(0).getString("reply").length() > 0);
        assertTrue(fixture.calls.containsAll(List.of("cross_exam:甲", "cross_exam:乙", "red_team:丙",
                "reestimate:甲", "reestimate:乙", "reestimate:丙")), fixture.calls.toString());
        assertEquals(3, view.getFinalAnswers().size());

        assertEquals(2, view.getResult().getJSONArray("conclusions").size());
        assertEquals(0, view.getResult().getJSONArray("disputes").size());
        JSONArray changes = view.getResult().getJSONArray("changes");
        assertEquals(1, changes.size());
        assertEquals("乙", changes.getJSONObject(0).getString("memberName"));
        assertEquals("Q2", changes.getJSONObject(0).getString("questionId"));
        assertEquals("B", changes.getJSONObject(0).getString("from"));
        assertEquals("A", changes.getJSONObject(0).getString("to"));
        assertEquals("质询后认可需求偏强", changes.getJSONObject(0).getString("reason"));
    }

    // Meeting 100: the macro member's second-round re-estimate fell back, and the result lost the three changes it
    // had made in the first round, because changes() skipped every member whose final answer was a fallback.
    @Test
    void aSecondRoundFallbackKeepsTheChangesTheMemberMadeInTheFirstRound() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.finalAnswers("乙", withChangeReason(answer("B", "营收承压", "F-1", "B", "增速放缓", "L-1"),
                "Q1", "交锋后认为营收承压"), "不是 JSON", "还是不是 JSON");
        fixture.classifyReplies.add("{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"FACT\","
                + "\"crux\":\"若最新季度出货同比为正，则需求偏强；否则偏弱\","
                + "\"evidenceQuestion\":\"最新季度出货同比增速是多少？\"}]}");

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(2, view.getResult().getIntValue("loops"), view.getResult().toJSONString());
        JSONObject second = null;
        for (Object item : view.getSecondFinalAnswers()) {
            if ("乙".equals(((JSONObject) item).getString("memberName"))) second = (JSONObject) item;
        }
        assertTrue(second != null && second.getBooleanValue("fallback"), view.getSecondFinalAnswers().toJSONString());
        JSONObject change = null;
        for (Object item : view.getResult().getJSONArray("changes")) {
            JSONObject json = (JSONObject) item;
            if ("乙".equals(json.getString("memberName")) && "Q1".equals(json.getString("questionId"))) change = json;
        }
        assertTrue(change != null, view.getResult().getJSONArray("changes").toJSONString());
        assertEquals("A", change.getString("from"));
        assertEquals("B", change.getString("to"));
        assertEquals("交锋后认为营收承压", change.getString("reason"));
    }

    // Meetings 94, 96 and 99: all eight outcome distributions moved at the re-estimate, five by 5 points or more,
    // and the result recorded none of it, since changes() only compared option ids.
    @Test
    void anOutcomeMoveIsRecordedWithItsSizeAndReason() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"), "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.finalAnswers("甲", withChangeReason(withOutcome(base, "需求稳定", 0, 0.1, 0.3, 0.4, 0.2),
                "OUTCOME", "交锋后认为需求回暖更快"));

        fixture.service.run(meetingId, EPOCH);

        JSONArray changes = controller.getRoundtableV2(meetingId).getData().getResult().getJSONArray("changes");
        List<JSONObject> outcome = new ArrayList<>();
        for (Object item : changes) {
            if ("OUTCOME".equals(((JSONObject) item).getString("questionId"))) outcome.add((JSONObject) item);
        }
        assertEquals(1, outcome.size(), changes.toJSONString());
        JSONObject move = outcome.get(0);
        assertEquals("甲", move.getString("memberName"));
        // Cumulative before 0/10/60/90/100, after 0/10/40/80/100: the largest gap is 20 points, at the third cut.
        assertEquals(20.0, move.getDoubleValue("shiftPp"), 1e-9, move.toJSONString());
        assertEquals(0.5, move.getJSONObject("fromProbabilities").getDoubleValue("C"), 1e-9, move.toJSONString());
        assertEquals(0.3, move.getJSONObject("toProbabilities").getDoubleValue("C"), 1e-9, move.toJSONString());
        assertEquals("交锋后认为需求回暖更快", move.getString("reason"));
    }

    // None of the five outcome moves of 5 points or more in meetings 94, 96 and 99 gave a reason.
    @Test
    void anOutcomeMoveOfFivePointsOrMoreWithoutAReasonIsAskedForOneOnce() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        String split = answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1");
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(split, "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        String moved = withOutcome(base, "需求稳定", 0, 0.1, 0.3, 0.4, 0.2);
        fixture.finalAnswers("甲", moved, withChangeReason(moved, "OUTCOME", "交锋后认为需求回暖更快"));
        // 乙 moves 4 points (cumulative 10/60 → 10/56) with no reason: below the line, so no rewrite.
        fixture.finalAnswers("乙", withOutcome(split, "估值偏高", 0.1, 0.46, 0.34, 0.1, 0));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(2, fixture.calls.stream().filter("reestimate:甲"::equals).count(), fixture.calls.toString());
        assertEquals(1, fixture.calls.stream().filter("reestimate:乙"::equals).count(), fixture.calls.toString());
        String rewrite = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(rewrite.contains("20") && rewrite.contains("changeReason"), rewrite);
        JSONObject move = outcomeChangeOf(controller.getRoundtableV2(meetingId).getData(), "甲");
        assertEquals("交锋后认为需求回暖更快", move.getString("reason"));
        assertTrue(move.get("unexplained") == null, move.toJSONString());
    }

    @Test
    void anOutcomeMoveStillUnexplainedAfterTheRewriteIsKeptAndMarked() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"), "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        String moved = withOutcome(base, "需求稳定", 0, 0.1, 0.3, 0.4, 0.2);
        fixture.finalAnswers("甲", moved, moved);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject final甲 = null;
        for (Object item : view.getFinalAnswers()) {
            if ("甲".equals(((JSONObject) item).getString("memberName"))) final甲 = (JSONObject) item;
        }
        assertTrue(final甲 != null && !final甲.getBooleanValue("fallback"), view.getFinalAnswers().toJSONString());
        JSONObject outcome = null;
        for (Object item : final甲.getJSONArray("answers")) {
            if ("OUTCOME".equals(((JSONObject) item).getString("questionId"))) outcome = (JSONObject) item;
        }
        assertEquals(0.3, outcome.getJSONObject("probabilities").getDoubleValue("C"), 1e-9, "the new answer is kept: " + outcome);
        assertEquals(List.of("OUTCOME"), final甲.getJSONArray("unexplainedOutcome").toJavaList(String.class));
        JSONObject move = outcomeChangeOf(view, "甲");
        assertTrue(move.getBooleanValue("unexplained"), move.toJSONString());
    }

    // Meeting 100: Q4 split only after the second round, and the result showed it as unclassified because disputes
    // were classified once, after the first round.
    @Test
    void aDisputeThatSplitsOnlyInTheSecondRoundIsClassifiedToo() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.finalAnswers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"),
                withChangeReason(answer("B", "营收承压", "F-1", "A", "订单需求偏强", "L-1"), "Q1", "补证后认为营收承压"));
        fixture.finalAnswers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"),
                withChangeReason(answer("A", "营收稳健", "F-1", "A", "出货同比增长20%", "F-2"), "Q2", "补证显示出货同比增长20%"));
        fixture.classifyReplies.add("{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"FACT\","
                + "\"crux\":\"若最新季度出货同比为正，则需求偏强；否则偏弱\","
                + "\"evidenceQuestion\":\"最新季度出货同比增速是多少？\"}]}");
        fixture.classifyReplies.add("{\"disputes\":[{\"questionId\":\"Q1\",\"type\":\"INTERPRETATION\","
                + "\"crux\":\"若营收承压会持续两个季度，则拖累股价；否则支撑股价\"}]}");

        fixture.service.run(meetingId, EPOCH);

        JSONObject result = controller.getRoundtableV2(meetingId).getData().getResult();
        assertEquals(2, result.getIntValue("loops"), result.toJSONString());
        JSONArray disputes = result.getJSONArray("disputes");
        assertEquals(1, disputes.size(), disputes.toJSONString());
        JSONObject late = disputes.getJSONObject(0);
        assertEquals("Q1", late.getString("questionId"));
        assertEquals("INTERPRETATION", late.getString("type"), late.toJSONString());
        assertEquals("若营收承压会持续两个季度，则拖累股价；否则支撑股价", late.getString("crux"));
        assertEquals(2, fixture.calls.stream().filter("classify:主持人"::equals).count(), fixture.calls.toString());
    }

    private static JSONObject outcomeChangeOf(RoundtableV2ViewVO view, String memberName) {
        for (Object item : view.getResult().getJSONArray("changes")) {
            JSONObject change = (JSONObject) item;
            if (memberName.equals(change.getString("memberName")) && "OUTCOME".equals(change.getString("questionId"))) {
                return change;
            }
        }
        throw new AssertionError("no outcome change by " + memberName + " in " + view.getResult().getJSONArray("changes"));
    }

    @Test
    void crossExamQuestionWithUnsourcedNumberIsRewrittenOnceThenDropped() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.crossExam("甲", "营收已到150亿元，你的判断站不住。", "营收已到150亿元，你的判断站不住。");

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getCrossExams().getJSONObject(0).getBooleanValue("failed"),
                view.getCrossExams().toJSONString());
        assertTrue(!fixture.calls.contains("cross_exam:乙"), fixture.calls.toString());
        assertTrue(fixture.calls.contains("reestimate:乙"), fixture.calls.toString());
    }

    @Test
    void invalidReestimateFallsBackToTheFirstRoundAnswer() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.finalAnswers("丙", "不是 JSON", "还是不是 JSON");

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject third = null;
        for (Object item : view.getFinalAnswers()) {
            if ("丙".equals(((JSONObject) item).getString("memberName"))) third = (JSONObject) item;
        }
        assertTrue(third != null && third.getBooleanValue("fallback"), view.getFinalAnswers().toJSONString());
        assertEquals(1, view.getResult().getJSONArray("disputes").size());
        assertEquals(3, view.getResult().getIntValue("answeredCount"));
    }

    @Test
    void factDisputeWithNewEvidenceRunsASecondRoundAndResumesWithoutRepeating() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.finalAnswers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"),
                withChangeReason(answer("A", "营收稳健", "F-1", "A", "出货同比增长20%", "F-2"),
                        "Q2", "补证显示出货同比增长20%"));
        fixture.classifyReplies.add("{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"FACT\","
                + "\"crux\":\"若最新季度出货同比为正，则需求偏强；否则偏弱\","
                + "\"evidenceQuestion\":\"最新季度出货同比增速是多少？\"}]}");
        doThrow(new MeetingReviewedEvidenceService.EvidenceRejected("MEETING_RUN_STALE"))
                .doNothing()
                .when(fixture.writer).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                        nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));

        fixture.service.run(meetingId, EPOCH);
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        int callsAfterFirstRun = fixture.calls.size();
        fixture.service.run(meetingId, EPOCH);

        assertEquals(callsAfterFirstRun, fixture.calls.size(), "a resumed meeting must not repeat model calls");
        verify(fixture.reviewed, times(4)).search(anyString(), anyString(), anyString(), anyLong());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("FACT", view.getClassification().getJSONArray("disputes").getJSONObject(0).getString("type"));
        assertEquals("F-2", view.getTopUp().getJSONArray("added").getJSONObject(0).getString("id"));
        assertEquals(3, view.getSecondFinalAnswers().size());
        assertEquals(2, fixture.calls.stream().filter("cross_exam:甲"::equals).count(), fixture.calls.toString());
        JSONObject result = view.getResult();
        assertEquals(2, result.getIntValue("loops"));
        assertEquals(0, result.getJSONArray("disputes").size());
        JSONObject resolved = null;
        for (Object item : result.getJSONArray("conclusions")) {
            if ("Q2".equals(((JSONObject) item).getString("questionId"))) resolved = (JSONObject) item;
        }
        assertTrue(resolved != null && resolved.getBooleanValue("resolvedAfterDispute"), result.toJSONString());
        assertEquals("FACT", resolved.getString("type"));
    }

    @Test
    void nonFactDisputeIsAnnotatedAndStopsAfterOneRound() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(1, view.getResult().getIntValue("loops"));
        JSONObject dispute = view.getResult().getJSONArray("disputes").getJSONObject(0);
        assertEquals("INTERPRETATION", dispute.getString("type"));
        assertEquals("若需求回暖，则偏强；否则偏弱", dispute.getString("crux"));
        assertEquals("UNRESOLVED", dispute.getString("status"));
        verify(fixture.reviewed, times(3)).search(anyString(), anyString(), anyString(), anyLong());
        assertEquals(3, fixture.calls.stream().filter(call -> call.startsWith("reestimate:")).count());
    }

    @Test
    void evidenceTopUpStopsAtThreeQuestionsAndMarksTheRestUndecided() {
        Fixture fixture = new Fixture();
        fixture.card = FOUR_QUESTION_CARD;
        fixture.answers("甲", fourAnswers("A"));
        fixture.answers("乙", fourAnswers("B"));
        fixture.answers("丙", fourAnswers("A"));
        StringBuilder classify = new StringBuilder("{\"disputes\":[");
        for (int i = 1; i <= 4; i++) {
            if (i > 1) classify.append(",");
            classify.append("{\"questionId\":\"Q").append(i).append("\",\"type\":\"FACT\",")
                    .append("\"crux\":\"若事实").append(i).append("成立，则选A；否则选B\",")
                    .append("\"evidenceQuestion\":\"补证题").append(i).append("\"}");
        }
        fixture.classifyReplies.add(classify.append("]}").toString());

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, times(6)).search(anyString(), anyString(), anyString(), anyLong());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(List.of("Q4"), view.getTopUp().getJSONArray("overBudget").toJavaList(String.class));
        assertEquals(1, view.getResult().getIntValue("loops"));
        for (Object item : view.getResult().getJSONArray("disputes")) {
            assertEquals("UNDECIDED", ((JSONObject) item).getString("status"), item.toString());
        }
    }

    @Test
    void invalidClassificationLeavesDisputesUnclassifiedWithoutBlocking() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.classifyReplies.add("{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"WHATEVER\"}]}");

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("UNCLASSIFIED", view.getResult().getJSONArray("disputes").getJSONObject(0).getString("status"));
        assertEquals(2, fixture.calls.stream().filter("classify:主持人"::equals).count(), fixture.calls.toString());
        verify(fixture.writer).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));
    }

    private static final String FOUR_QUESTION_CARD = "{\"topic\":\"四个驱动因素\",\"subQuestions\":["
            + "{\"id\":\"Q1\",\"title\":\"因素一\",\"options\":[{\"id\":\"A\",\"label\":\"正\"},{\"id\":\"B\",\"label\":\"负\"}]},"
            + "{\"id\":\"Q2\",\"title\":\"因素二\",\"options\":[{\"id\":\"A\",\"label\":\"正\"},{\"id\":\"B\",\"label\":\"负\"}]},"
            + "{\"id\":\"Q3\",\"title\":\"因素三\",\"options\":[{\"id\":\"A\",\"label\":\"正\"},{\"id\":\"B\",\"label\":\"负\"}]},"
            + "{\"id\":\"Q4\",\"title\":\"因素四\",\"options\":[{\"id\":\"A\",\"label\":\"正\"},{\"id\":\"B\",\"label\":\"负\"}]}],"
            + "\"evidenceQuestions\":[\"2025年营收是多少？\",\"最新订单规模是多少？\",\"海外关税影响多大？\"]}";

    private static String fourAnswers(String option) {
        JSONArray answers = new JSONArray();
        for (int i = 1; i <= 4; i++) answers.add(answerItem("Q" + i, option, "依据营收与订单资料", "F-1"));
        JSONObject root = new JSONObject();
        root.put("answers", answers);
        return root.toJSONString();
    }

    @Test
    void citedLowConfidenceFactsAndGapsAreCheckedAgainstTheSourceAndACorrectionReopensTheDispute() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.CONTRADICTED, "最新订单规模60亿元", "订单规模为60亿元");
        fixture.sourceCheck("G-1", CodexSourceVerifier.VERIFIED, "海外关税对营收的影响约5%", "关税对营收影响约5%");
        fixture.answers("甲", answer("A", "关税影响有限", "G-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "关税影响有限", "G-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(List.of("G-1", "L-1"), fixture.checkedFactIds, "only cited low-confidence facts and gaps");
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject check = view.getSourceCheck();
        assertTrue(check.getBooleanValue("done"), check.toJSONString());
        assertEquals(List.of("G-1", "L-1"), check.getJSONArray("targets").toJavaList(String.class));
        // The contradicted claim stays as it was, marked as not to be relied on; what the source says is its own fact.
        JSONObject rejected = factWithId(view.getFacts(), "L-1");
        assertEquals("L", rejected.getString("tier"), rejected.toJSONString());
        assertEquals("待核验的订单规模80亿", rejected.getString("statement"));
        assertTrue(rejected.get("originalStatement") == null, rejected.toJSONString());
        assertEquals(CodexSourceVerifier.CONTRADICTED, rejected.getJSONObject("sourceCheck").getString("status"));
        JSONObject original = factWithId(view.getFacts(), "L-1R");
        assertEquals("F", original.getString("tier"), original.toJSONString());
        assertEquals("最新订单规模60亿元", original.getString("statement"));
        assertEquals("L-1", original.getString("corrects"));
        assertEquals("https://example.org/original", original.getString("source"));
        assertEquals(CodexSourceVerifier.VERIFIED, original.getJSONObject("sourceCheck").getString("status"));
        JSONObject filled = factWithId(view.getFacts(), "G-1");
        assertEquals("F", filled.getString("tier"), filled.toJSONString());
        assertEquals("海外关税对营收的影响约5%", filled.getString("statement"));

        assertEquals(3, view.getSecondFinalAnswers().size());
        assertEquals(2, view.getResult().getIntValue("loops"));
        String secondRound = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(secondRound.contains("L-1 [原文不支持，不能作依据] 待核验的订单规模80亿"), secondRound);
        assertTrue(secondRound.contains("原文的说法见 L-1R"), secondRound);
        assertTrue(secondRound.contains("L-1R [原文核实] 最新订单规模60亿元"), secondRound);
        assertTrue(secondRound.contains("【原文核验】"), secondRound);
        assertFalse(view.getResult().getJSONArray("openQuestions").contains("海外关税影响多大？"),
                view.getResult().toJSONString());
        JSONObject fundamentals = view.getResult().getJSONArray("conclusions").getJSONObject(0);
        assertEquals("Q1", fundamentals.getString("questionId"));
        assertFalse(fundamentals.getBooleanValue("evidenceThin"), "the gap it rested on was filled from the source");
    }

    // A member's doubt about a fact itself goes to the original, whatever the fact's tier: a direction error
    // labelled verified was only ever caught because a member named it.
    @Test
    void aFactAMemberChallengesInCrossExaminationIsCheckedAgainstTheSourceWhateverItsTier() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.crossExam("甲", "你只看到增速放缓，忽略了订单。\n【事实质疑】F-1：营收的增减方向与公告读法不一致");

        fixture.service.run(meetingId, EPOCH);

        assertTrue(fixture.checkedFactIds.contains("F-1"), fixture.checkedFactIds.toString());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject exam = view.getCrossExams().getJSONObject(0);
        JSONObject challenge = exam.getJSONArray("factChallenges").getJSONObject(0);
        assertEquals("F-1", challenge.getString("factId"), exam.toJSONString());
        assertEquals("甲", challenge.getString("by"));
        assertEquals("营收的增减方向与公告读法不一致", challenge.getString("reason"));
        JSONObject check = view.getSourceCheck();
        assertEquals(List.of("L-1", "F-1"), check.getJSONArray("targets").toJavaList(String.class));
        assertEquals(List.of("被引用"), check.getJSONObject("triggers").getJSONArray("L-1").toJavaList(String.class));
        assertEquals(List.of("甲质疑：营收的增减方向与公告读法不一致"),
                check.getJSONObject("triggers").getJSONArray("F-1").toJavaList(String.class));
    }

    @Test
    void aFactChallengeNamingAnUnknownFactIsIgnored() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.crossExam("甲", "你只看到增速放缓。\n【事实质疑】F-99：这条不存在");

        fixture.service.run(meetingId, EPOCH);

        assertFalse(fixture.checkedFactIds.contains("F-99"), fixture.checkedFactIds.toString());
        assertEquals(List.of("L-1"), controller.getRoundtableV2(meetingId).getData().getSourceCheck()
                .getJSONArray("targets").toJavaList(String.class));
    }

    @Test
    void anEventTheSourceDoesNotContainIsNotReliedOnAndTheQuestionsCitingItAreAnsweredAgain() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.EVENT_NOT_FOUND, "2024年2月回购计划增加250亿美元", "boosted its share repurchase program by an additional $25 billion");
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "订单充足", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject rejected = factWithId(view.getFacts(), "L-1");
        assertEquals("待核验的订单规模80亿", rejected.getString("statement"), rejected.toJSONString());
        JSONObject other = factWithId(view.getFacts(), "L-1R");
        assertEquals("L-1", other.getString("corrects"), other.toJSONString());
        assertTrue(other.getString("statement").contains("另一件事"), other.toJSONString());
        assertEquals(3, view.getSecondFinalAnswers().size());
        String secondRound = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(secondRound.contains("L-1 [事件未找到，不能作依据] 待核验的订单规模80亿"), secondRound);
    }

    // A fact the source rejected may only be cited to rebut it; leaning on it is sent back once, like an unsourced number.
    @Test
    void aReasonLeaningOnAFactTheSourceRejectedIsSentBackAndOnlyARebuttalMayCiteIt() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.CONTRADICTED, "最新订单规模60亿元", "订单规模为60亿元");
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "订单充足", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        // Round one re-estimates too (the red team challenges the consensus); the check comes after it.
        fixture.finalAnswers("甲",
                usedAnswer("订单需求偏强", List.of("L-1"), "依据"),
                usedAnswer("订单仍然偏强", List.of("L-1"), "依据"),
                usedAnswer("原文订单规模支撑判断", List.of("L-1R"), "依据", "此前说法与原文不符，不采信", List.of("L-1"), "反驳"));

        fixture.service.run(meetingId, EPOCH);

        assertTrue(memberPrompt(fixture, "divergence:甲").contains("\"use\":\"依据\""), memberPrompt(fixture, "divergence:甲"));
        String rewrite = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(rewrite.contains("把不能作依据的 L-1 当作依据"), rewrite);
        JSONObject final甲 = null;
        for (Object item : controller.getRoundtableV2(meetingId).getData().getSecondFinalAnswers()) {
            if ("甲".equals(((JSONObject) item).getString("memberName"))) final甲 = (JSONObject) item;
        }
        JSONArray reasons = final甲.getJSONArray("answers").getJSONObject(1).getJSONArray("reasons");
        assertEquals(List.of("依据", "反驳"), reasons.stream().map(r -> ((JSONObject) r).getString("use")).toList(), reasons.toJSONString());
    }

    @Test
    void aResponseToCrossExaminationStatesItsStance() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.crossExam("乙", "【反驳】增速放缓有资料支撑，维持原判。");

        fixture.service.run(meetingId, EPOCH);

        JSONObject exam = controller.getRoundtableV2(meetingId).getData().getCrossExams().getJSONObject(0);
        assertEquals("反驳", exam.getString("stance"), exam.toJSONString());
        assertTrue(memberPrompt(fixture, "cross_exam:乙").contains("【接受】、【部分接受】或【反驳】"), memberPrompt(fixture, "cross_exam:乙"));
    }

    /** One answer per sub-question; Q2 carries the given reasons, each with its use. */
    private static String usedAnswer(Object... reasonParts) {
        JSONArray answers = new JSONArray();
        answers.add(answerItem("Q1", "A", "营收稳健", "F-1"));
        JSONObject q2 = new JSONObject(true);
        q2.put("questionId", "Q2");
        q2.put("optionId", "A");
        JSONArray reasons = new JSONArray();
        for (int i = 0; i < reasonParts.length; i += 3) {
            JSONObject reason = new JSONObject(true);
            reason.put("text", reasonParts[i]);
            reason.put("factIds", reasonParts[i + 1]);
            reason.put("use", reasonParts[i + 2]);
            reasons.add(reason);
        }
        q2.put("reasons", reasons);
        q2.put("falsifier", "若下一季度需求明显转弱则判断失效");
        answers.add(q2);
        JSONObject root = new JSONObject();
        root.put("answers", answers);
        return root.toJSONString();
    }

    // An appeal is rechecked once per fact; a recheck that disagrees leaves the fact disputed, and a disputed fact
    // cannot be the only support of a reason.
    @Test
    void aVerdictTheRecheckOverturnsIsDisputedAndCannotStandAloneAsSupport() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.CONTRADICTED, "最新订单规模60亿元", "订单规模为60亿元");
        fixture.recheck("L-1", CodexSourceVerifier.VERIFIED, "待核验的订单规模80亿");
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "订单充足", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "F-1"));
        String appeal = "{\"appeals\":[{\"factId\":\"L-1\",\"basis\":\"页面不对\",\"reason\":\"核对用的页面说的是另一份订单\",\"settle\":\"换公司公告\"}]}";
        fixture.appealReplies.put("甲", new ArrayList<>(List.of(appeal)));
        fixture.appealReplies.put("乙", new ArrayList<>(List.of(appeal)));
        fixture.finalAnswers("甲",
                usedAnswer("订单需求偏强", List.of("L-1"), "依据"),
                usedAnswer("订单仍然偏强", List.of("L-1"), "依据"),
                usedAnswer("订单与营收一起支撑判断", List.of("L-1", "F-1"), "依据"));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(List.of("L-1"), fixture.recheckedFactIds, "appeals on one fact are merged into one recheck");
        assertTrue(fixture.recheckAppeals.get(0).contains("甲") && fixture.recheckAppeals.get(0).contains("乙")
                && fixture.recheckAppeals.get(0).contains("核对用的页面说的是另一份订单"), fixture.recheckAppeals.toString());
        assertFalse(fixture.calls.contains("source_appeal:丙"), "丙 cites no checked fact: " + fixture.calls);
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject check = view.getSourceCheck().getJSONArray("checks").getJSONObject(0);
        assertEquals("DISPUTED", check.getJSONObject("appeal").getString("outcome"), check.toJSONString());
        assertEquals(List.of("甲", "乙"), check.getJSONObject("appeal").getJSONArray("by").toJavaList(String.class));
        assertTrue(factWithId(view.getFacts(), "L-1").getBooleanValue("disputed"), view.getFacts().toJSONString());
        assertTrue(view.getFacts().stream().noneMatch(f -> "L-1R".equals(((JSONObject) f).getString("id"))), "no side wins a dispute");
        String rewrite = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(rewrite.contains("L-1 [核对有争议，不能单独作依据]"), rewrite);
        assertTrue(rewrite.contains("核对有争议的 L-1 不能单独作依据"), rewrite);
    }

    // One model's checked quote proves the words are on the page, not that they answer the question's caliber; a
    // source check, which also only compares the claim with a page, does not change that.
    @Test
    void aLeadOnlyOneModelCheckedStaysALeadAndCannotStandAloneAsSupport() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.VERIFIED, "在手订单约80亿元", "订单约80亿元");
        org.mockito.Mockito.doAnswer(invocation -> apiLead(invocation.getArgument(0), invocation.getArgument(1),
                invocation.getArgument(2), "在手订单约80亿元"))
                .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("订单"), anyString(), anyLong());
        fixture.answers("甲", usedAnswer("订单与营收一起支撑判断", List.of("L-1", "F-1"), "依据"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "F-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "F-1"));
        fixture.finalAnswers("甲",
                usedAnswer("订单需求偏强", List.of("L-1"), "依据"),
                usedAnswer("订单与营收一起支撑判断", List.of("L-1", "F-1"), "依据"));

        fixture.service.run(meetingId, EPOCH);

        assertTrue(memberPrompt(fixture, "divergence:甲").contains("L-1 [低置信，只有一个模型核实，不能单独作依据]"),
                memberPrompt(fixture, "divergence:甲"));
        assertTrue(fixture.memberPrompts.stream().anyMatch(prompt -> prompt.startsWith("reestimate:甲|")
                && prompt.contains("只有一个模型核实的 L-1 不能单独作依据")), "the lone-lead reason is sent back");
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject lead = factWithId(view.getFacts(), "L-1");
        assertEquals("L", lead.getString("tier"), lead.toJSONString());
        assertTrue(lead.getBooleanValue("singleModel"), lead.toJSONString());
        assertEquals(CodexSourceVerifier.VERIFIED, lead.getJSONObject("sourceCheck").getString("status"));
    }

    // While company figures are on trial, one both models checked is still a lead: it supports a reason only with
    // another fact, and a source check that agrees does not make it a verified fact.
    @Test
    void aCompanyFigureHeldForItsTrialCannotStandAloneAndIsNotPromoted() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.VERIFIED, "在手订单约80亿元", "订单约80亿元");
        org.mockito.Mockito.doAnswer(invocation -> apiHeld(invocation.getArgument(0), invocation.getArgument(1),
                invocation.getArgument(2), "在手订单约80亿元"))
                .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("订单"), anyString(), anyLong());
        fixture.answers("甲", usedAnswer("订单与营收一起支撑判断", List.of("L-1", "F-1"), "依据"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "F-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "F-1"));
        fixture.finalAnswers("甲",
                usedAnswer("订单需求偏强", List.of("L-1"), "依据"),
                usedAnswer("订单与营收一起支撑判断", List.of("L-1", "F-1"), "依据"));

        fixture.service.run(meetingId, EPOCH);

        assertTrue(memberPrompt(fixture, "divergence:甲").contains("L-1 [低置信，公司类数据验证期，不能单独作依据]"),
                memberPrompt(fixture, "divergence:甲"));
        assertTrue(fixture.memberPrompts.stream().anyMatch(prompt -> prompt.startsWith("reestimate:甲|")
                && prompt.contains("验证期的公司类数据 L-1 不能单独作依据")), "the lone held lead is sent back");
        JSONObject lead = factWithId(controller.getRoundtableV2(meetingId).getData().getFacts(), "L-1");
        assertEquals("L", lead.getString("tier"), lead.toJSONString());
        assertTrue(lead.getBooleanValue("heldForReview"), lead.toJSONString());
        assertEquals("SHARED_PAGE_REVIEWED", lead.getString("agreement"), "the page shows how the two models agreed");
    }

    @Test
    void aHandCheckOfAHeldCompanyFigureIsRecordedAndCountsTowardTheTrial() {
        Object served = ReflectionTestUtils.getField(controller, "roundtableV2Service");
        Object trial = ReflectionTestUtils.getField(served, "factCheckTrial");
        ReflectionTestUtils.setField(served, "factCheckTrial", "test-" + meetingId);
        try {
            Fixture fixture = new Fixture();
            org.mockito.Mockito.doAnswer(invocation -> apiHeld(invocation.getArgument(0), invocation.getArgument(1),
                    invocation.getArgument(2), "在手订单约80亿元"))
                    .when(fixture.reviewed).search(anyString(), org.mockito.ArgumentMatchers.contains("订单"), anyString(), anyLong());
            fixture.answers("甲", usedAnswer("订单与营收一起支撑判断", List.of("L-1", "F-1"), "依据"));
            fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "F-1"));
            fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "F-1"));
            fixture.service.run(meetingId, EPOCH);

            assertEquals(java.util.Optional.of("F-1 不在验证期，不计入核对"), factCheckRefusal(factCheck("F-1", "CORRECT", false, "")));
            assertEquals(java.util.Optional.of("找不到事实 L-99"), factCheckRefusal(factCheck("L-99", "CORRECT", false, "")));
            assertEquals(java.util.Optional.of("只能标为“对”或“错”"), factCheckRefusal(factCheck("L-1", "MAYBE", false, "")));

            controller.checkRoundtableV2Fact(meetingId, factCheck("L-1", "CORRECT", false, "核过原文"));
            JSONObject second = controller.checkRoundtableV2Fact(meetingId, factCheck("L-1", "WRONG", true, "其实是上半年的数")).getData();

            assertEquals("WRONG", second.getJSONObject("check").getString("verdict"));
            JSONArray checks = controller.getRoundtableV2(meetingId).getData().getFactChecks();
            assertEquals(2, checks.size(), "a change of mind keeps its history");
            assertEquals("在手订单约80亿元", checks.getJSONObject(1).getString("statement"));
            JSONObject tally = controller.getRoundtableV2FactCheckTally().getData();
            assertEquals(1, tally.getIntValue("checked"), "only the latest check of a figure counts");
            assertEquals(1, tally.getIntValue("wrong"));
            assertEquals("STOP", tally.getString("decision"), "a wrong figure that turned a conclusion stops the trial");
        } finally {
            ReflectionTestUtils.setField(served, "factCheckTrial", trial);
        }
    }

    private java.util.Optional<String> factCheckRefusal(JSONObject check) {
        com.aimeeting.room.common.ApiResponse<JSONObject> response = controller.checkRoundtableV2Fact(meetingId, check);
        return response.getCode() == 200 ? java.util.Optional.empty() : java.util.Optional.of(response.getMsg());
    }

    private static JSONObject factCheck(String factId, String verdict, boolean turnedConclusion, String note) {
        JSONObject check = new JSONObject(true);
        check.put("factId", factId);
        check.put("verdict", verdict);
        check.put("turnedConclusion", turnedConclusion);
        check.put("note", note);
        return check;
    }

    @Test
    void anAppealTheRecheckDoesNotSupportLeavesTheVerdictStanding() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.CONTRADICTED, "最新订单规模60亿元", "订单规模为60亿元");
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "订单充足", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.appealReplies.put("甲", new ArrayList<>(List.of(
                "{\"appeals\":[{\"factId\":\"L-1\",\"basis\":\"摘录不对应\",\"reason\":\"摘录说的是另一期\",\"settle\":\"看本期公告\"}]}")));

        fixture.service.run(meetingId, EPOCH);

        JSONObject check = controller.getRoundtableV2(meetingId).getData().getSourceCheck().getJSONArray("checks").getJSONObject(0);
        assertEquals("UPHELD", check.getJSONObject("appeal").getString("outcome"), check.toJSONString());
        assertTrue(lastMemberPrompt(fixture, "reestimate:乙").contains("L-1 [原文不支持，不能作依据]"));
    }

    @Test
    void aConsensusRestingOnACorrectedFactIsReestimatedAndMarked() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.CONTRADICTED, "最新订单规模60亿元", "订单规模为60亿元");
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "订单充足", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        assertTrue(fixture.calls.stream().noneMatch(call -> call.startsWith("classify")), fixture.calls.toString());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(3, view.getSecondFinalAnswers().size());
        assertEquals(0, view.getSecondCrossExams().size());
        assertEquals(2, view.getResult().getIntValue("loops"));
        JSONObject orders = null;
        for (Object item : view.getResult().getJSONArray("conclusions")) {
            if ("Q2".equals(((JSONObject) item).getString("questionId"))) orders = (JSONObject) item;
        }
        assertTrue(orders != null, view.getResult().toJSONString());
        assertEquals(List.of("L-1"), orders.getJSONArray("correctedFactIds").toJavaList(String.class));
    }

    @Test
    void aFailedOrInconclusiveCheckLeavesTheFactAsItWasAndTheMeetingGoesOn() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("G-1", CodexSourceVerifier.NOT_FOUND, null, null);
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "关税影响有限", "G-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject unchecked = factWithId(view.getFacts(), "L-1");
        assertEquals("L", unchecked.getString("tier"));
        assertEquals("待核验的订单规模80亿", unchecked.getString("statement"));
        assertEquals(CodexSourceVerifier.UNAVAILABLE, unchecked.getJSONObject("sourceCheck").getString("status"));
        JSONObject stillGap = factWithId(view.getFacts(), "G-1");
        assertEquals("G", stillGap.getString("tier"));
        assertEquals(CodexSourceVerifier.NOT_FOUND, stillGap.getJSONObject("sourceCheck").getString("status"));
        assertEquals(1, view.getResult().getIntValue("loops"));
        assertEquals(0, view.getSecondFinalAnswers().size());
        assertTrue(view.getResult().getJSONArray("openQuestions").contains("海外关税影响多大？"));
        verify(fixture.writer).concludeIfCurrent(eq(meetingId), eq(EPOCH), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));
    }

    @ParameterizedTest
    @CsvSource({
            "PARTIAL, PARTLY_IN_SOURCE, 部分核实, 原文未提订单交付节奏",
            "NOT_FOUND, NOT_ADDRESSED, 原文未找到, ",
            "UNAVAILABLE, SOURCE_FETCH_FAILED, 未能核对, "
    })
    void aLowConfidenceFactTheSourceDidNotSettleKeepsItsTierAndSaysWhatTheCheckFound(String status, String reason,
                                                                                 String label, String missing) {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        JSONObject verdict = new JSONObject(true);
        verdict.put("factId", "L-1");
        verdict.put("status", status);
        verdict.put("reason", reason);
        if (missing != null) verdict.put("explanation", missing);
        fixture.sourceChecks.put("L-1", verdict);
        // the filled gap makes the agreed Q1 re-estimated, so the second-round prompt shows the checked facts
        fixture.sourceCheck("G-1", CodexSourceVerifier.VERIFIED, "海外关税对营收的影响约5%", "关税对营收影响约5%");
        fixture.answers("甲", answer("A", "关税影响有限", "G-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "关税影响有限", "G-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject fact = factWithId(view.getFacts(), "L-1");
        assertEquals("L", fact.getString("tier"), fact.toJSONString());
        assertEquals("待核验的订单规模80亿", fact.getString("statement"));
        String secondRound = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(secondRound.contains("L-1 [" + label + "] 待核验的订单规模80亿"), secondRound);
        if (missing != null) assertTrue(secondRound.contains(missing), secondRound);
    }

    @Test
    void aPausedSourceCheckResumesWithoutCheckingTheSameFactTwice() {
        Fixture fixture = new Fixture();
        fixture.checkSources();
        fixture.sourceCheck("L-1", CodexSourceVerifier.VERIFIED, "公司公告称最新订单规模为80亿元", "最新订单规模为80亿元");
        fixture.sourceCheck("G-1", CodexSourceVerifier.NOT_FOUND, null, null);
        fixture.onCheck = () -> fixture.room.setStatus(MeetingStatusEnum.PAUSED.getCode());
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "关税影响有限", "G-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(List.of("L-1"), fixture.checkedFactIds);
        JSONObject partial = controller.getRoundtableV2(meetingId).getData().getSourceCheck();
        assertFalse(partial.getBooleanValue("done"), partial.toJSONString());
        assertEquals(1, partial.getJSONArray("checks").size());

        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        assertEquals(List.of("L-1", "G-1"), fixture.checkedFactIds);
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getSourceCheck().getBooleanValue("done"));
        assertTrue(view.getResult() != null);
        JSONObject confirmed = factWithId(view.getFacts(), "L-1");
        assertEquals("F", confirmed.getString("tier"));
        assertEquals("公司公告称最新订单规模为80亿元", confirmed.getString("statement"),
                "a confirmed claim is shown in the source's own wording");
        assertTrue(confirmed.get("originalStatement") == null, confirmed.toJSONString());
    }

    @Test
    void aReviewAnswersTheChosenQuestionsBlindThenAgainstTheParentAndLeavesTheParentUntouched() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "旧判断订单偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "旧判断增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "旧判断需求回暖", "L-1"));
        fixture.service.run(meetingId, EPOCH);
        Map<String, String> parentBefore = payloads(meetingId);
        long childId = meetingId ^ 0x5A5AL;
        try {
            fixture.addChildMeeting(childId);
            String blind = singleAnswer("Q2", "B", "新增订单转弱", "F-2");
            fixture.answers("甲", blind);
            fixture.answers("乙", blind);
            fixture.answers("丙", blind);
            String informed = withChangeReason(singleAnswer("Q2", "B", "新增订单转弱", "F-2"), "Q2",
                    "F-2 显示需求没有回暖，当时“若需求回暖则偏强”的条件没有出现");
            fixture.informed("甲", informed);
            fixture.informed("乙", informed);
            fixture.informed("丙", informed);

            fixture.service.prepareReview(meetingId, childId, reviewRequest(List.of("Q2"), "三季度新增订单同比下降"));
            int parentCalls = fixture.calls.size();
            fixture.service.run(childId, EPOCH);
            List<String> reviewCalls = fixture.calls.subList(parentCalls, fixture.calls.size());

            RoundtableV2ViewVO view = controller.getRoundtableV2(childId).getData();
            JSONObject card = view.getIssueCard();
            assertEquals(List.of("Q2"), questionIds(card));
            assertEquals(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString(), card.getString("asOf"));
            assertEquals(meetingId, view.getReview().getLongValue("parentMeetingId"));
            JSONObject added = factWithId(view.getFacts(), "F-2");
            assertEquals("三季度新增订单同比下降", added.getString("statement"));
            assertTrue(added.getBooleanValue("userProvided"), added.toJSONString());
            JSONObject inherited = factWithId(view.getFacts(), "L-1");
            assertTrue(inherited.getBooleanValue("fromParent"), inherited.toJSONString());
            assertTrue(inherited.getString("statement").startsWith("（截至" + card.getString("asOf") + "）"),
                    inherited.getString("statement"));

            String blindPrompt = lastMemberPrompt(fixture, "divergence:甲");
            assertFalse(blindPrompt.contains("旧判断订单偏强"), "the blind answer must not see the old one");
            String informedPrompt = lastMemberPrompt(fixture, "review_informed:甲");
            assertTrue(informedPrompt.contains("旧判断订单偏强") && informedPrompt.contains("若需求回暖，则偏强；否则偏弱"),
                    informedPrompt);
            assertEquals(3, view.getAnswers().size());
            assertEquals(3, view.getInformedAnswers().size());
            assertTrue(view.getInformedAnswers().getJSONObject(0).toJSONString().contains("changeReason"));
            assertTrue(view.getResult() != null);
            assertTrue(reviewCalls.stream().noneMatch(call -> call.startsWith("issue_card")),
                    "the review copies the parent's card instead of asking the moderator again: " + reviewCalls);
            assertTrue(reviewCalls.stream().noneMatch(call -> call.startsWith("research_plan")),
                    "a review does not run member research: " + reviewCalls);

            Map<String, String> parentAfter = payloads(meetingId);
            JSONObject link = JSON.parseObject(parentAfter.remove(RoundtableV2Service.REVIEW_CHILD + ":" + childId));
            assertEquals(childId, link.getLongValue("childMeetingId"));
            assertEquals(parentBefore, parentAfter, "the parent's records must not change");
            assertEquals(1, controller.getRoundtableV2(meetingId).getData().getReviews().size());
        } finally {
            records.deleteByMeetingId(childId);
        }
    }

    @Test
    void aSettledAnswerThatQuietlyUndoesTheBlindOneIsAskedForAReasonAndOtherwiseKeepsTheBlindAnswer() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "旧判断订单偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "旧判断订单偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "旧判断订单偏强", "L-1"));
        fixture.service.run(meetingId, EPOCH);
        long childId = meetingId ^ 0x7C7CL;
        try {
            fixture.addChildMeeting(childId);
            // Blind, 甲 and 乙 now see weak orders; after seeing the old answer both drift back to "strong".
            fixture.answers("甲", singleAnswer("Q2", "B", "新增订单转弱", "F-2"));
            fixture.answers("乙", singleAnswer("Q2", "B", "新增订单转弱", "F-2"));
            fixture.answers("丙", singleAnswer("Q2", "A", "订单仍偏强", "F-1"));
            String backToOld = singleAnswer("Q2", "A", "订单仍偏强", "F-1");
            fixture.informed("甲", backToOld);
            fixture.informed("乙", backToOld, withChangeReason(backToOld, "Q2", "F-1 显示存量订单足以覆盖下滑，新增订单下降影响有限"));
            fixture.informed("丙", backToOld);

            fixture.service.prepareReview(meetingId, childId, reviewRequest(List.of("Q2"), "三季度新增订单同比下降"));
            fixture.service.run(childId, EPOCH);

            RoundtableV2ViewVO view = controller.getRoundtableV2(childId).getData();
            JSONObject first = informedOf(view, "甲");
            assertEquals("B", first.getJSONArray("answers").getJSONObject(0).getString("optionId"),
                    "without a reason the blind answer stands: " + first);
            assertEquals(List.of("Q2"), first.getJSONArray("revertedToBlind").toJavaList(String.class));
            assertTrue(first.getString("rewriteReason").contains("盲答"), first.getString("rewriteReason"));
            JSONObject second = informedOf(view, "乙");
            assertEquals("A", second.getJSONArray("answers").getJSONObject(0).getString("optionId"), second.toJSONString());
            assertTrue(second.get("revertedToBlind") == null, second.toJSONString());
            JSONObject third = informedOf(view, "丙");
            assertTrue(third.get("rewriteReason") == null, "an unchanged answer needs no reason: " + third);
            // The fixture records a rewrite under its stage name: 甲 and 乙 are asked twice, 丙 once.
            assertEquals(2, fixture.calls.stream().filter("review_informed:甲"::equals).count(), fixture.calls.toString());
            assertEquals(2, fixture.calls.stream().filter("review_informed:乙"::equals).count(), fixture.calls.toString());
            assertEquals(1, fixture.calls.stream().filter("review_informed:丙"::equals).count(), fixture.calls.toString());
            assertTrue(lastMemberPrompt(fixture, "review_informed:甲").contains("与你刚才的盲答不同"),
                    lastMemberPrompt(fixture, "review_informed:甲"));
        } finally {
            records.deleteByMeetingId(childId);
        }
    }

    @Test
    void theReestimateShowsTheMemberItsOwnOutcomeProbabilitiesFromTheRoundBefore() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"), "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));

        fixture.service.run(meetingId, EPOCH);

        String reestimate = lastMemberPrompt(fixture, "reestimate:甲");
        assertTrue(reestimate.contains("OUTCOME=") && !reestimate.contains("OUTCOME=null"), reestimate);
        assertTrue(reestimate.contains("C 50%"), reestimate);
    }

    @Test
    void aStockReviewStartsTheOutcomeQuestionFromTheLatestCloseForTheRemainingDays() {
        Fixture fixture = judgedStockMeeting();
        long childId = meetingId ^ 0x6B6BL;
        try {
            fixture.addChildMeeting(childId);
            when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(10, "110"));
            String blind = withOutcome(singleAnswer("Q2", "A", "需求偏强", "F-1"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
            fixture.answers("甲", blind);
            fixture.answers("乙", blind);
            fixture.answers("丙", blind);

            fixture.service.prepareReview(meetingId, childId, reviewRequest(List.of("Q2"), "三季度新增订单同比下降"));
            fixture.service.run(childId, EPOCH);

            RoundtableV2ViewVO view = controller.getRoundtableV2(childId).getData();
            JSONObject outcome = view.getOutcomeQuestion();
            assertEquals("x10", outcome.getString("baseDate"), outcome.toJSONString());
            assertEquals(50, outcome.getIntValue("horizonTradingDays"), "60 days minus the 10 already passed");
            assertTrue(view.getResult().getJSONObject("outcome") != null, view.getResult().toJSONString());
            assertEquals("2026-10-16", controller.getRoundtableV2(meetingId).getData().getOutcomeQuestion().getString("baseDate"));
        } finally {
            records.deleteByMeetingId(childId);
        }
    }

    @Test
    void aReviewIsRefusedForAnUnfinishedMeetingAnUnknownQuestionOrAnOutcomeAlreadyJudged() {
        Fixture fixture = new Fixture();
        IllegalStateException unfinished = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.checkReview(meetingId, reviewRequest(List.of("Q2"), "新情况")));
        assertTrue(unfinished.getMessage().contains("结束"), unfinished.getMessage());

        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.service.run(meetingId, EPOCH);
        IllegalStateException unknown = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.checkReview(meetingId, reviewRequest(List.of("Q9"), "新情况")));
        assertTrue(unknown.getMessage().contains("Q9"), unknown.getMessage());
        IllegalStateException nothingNew = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.checkReview(meetingId, reviewRequest(List.of("Q2"))));
        assertTrue(nothingNew.getMessage().contains("新情况"), nothingNew.getMessage());

        records.insert(record(meetingId, RoundtableV2OutcomeJudge.OUTCOME_JUDGEMENT, "{\"status\":\"JUDGED\"}"));
        IllegalStateException judged = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.checkReview(meetingId, reviewRequest(List.of("Q2"), "新情况")));
        assertTrue(judged.getMessage().contains("到期"), judged.getMessage());
    }

    @Test
    void afterTheMeetingAPersonMarksLedgerRowsConfirmedOrRestoredWithANoteAndEveryMarkIsKeptInOrder() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.service.run(meetingId, EPOCH);

        JSONObject first = controller.markRoundtableV2Ledger(meetingId, ledgerMark("fact:G-1", "RESTORED", " 这条其实查得到 ")).getData();
        assertEquals("RESTORED", first.getString("status"));
        controller.markRoundtableV2Ledger(meetingId, ledgerMark("fact:G-1", "CONFIRMED", ""));
        controller.markRoundtableV2Ledger(meetingId, ledgerMark("redteam:Q1", "CONFIRMED", "红队论证确实站不住"));

        JSONArray marks = controller.getRoundtableV2(meetingId).getData().getLedgerMarks();
        assertEquals(List.of("fact:G-1", "fact:G-1", "redteam:Q1"),
                marks.stream().map(item -> ((JSONObject) item).getString("key")).toList());
        assertEquals("这条其实查得到", marks.getJSONObject(0).getString("note"));
        assertEquals("CONFIRMED", marks.getJSONObject(1).getString("status"));
        assertEquals("红队论证未被采纳", marks.getJSONObject(2).getJSONObject("snapshot").getString("verdict"));
        assertTrue(marks.getJSONObject(0).getString("markedAt") != null, marks.toJSONString());
    }

    @Test
    void aLedgerMarkIsRefusedBeforeTheMeetingEndsOrWithoutARowAKnownMarkOrAShortEnoughNote() {
        Fixture fixture = new Fixture();
        assertEquals(java.util.Optional.of("会议结束后才能核对账本"), refusal(ledgerMark("fact:G-1", "CONFIRMED", "")));

        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "订单偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "增速放缓", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求回暖", "L-1"));
        fixture.service.run(meetingId, EPOCH);
        assertEquals(java.util.Optional.of("请指明要核对账本里的哪一行"), refusal(ledgerMark(" ", "CONFIRMED", "")));
        assertEquals(java.util.Optional.of("只能标为“确认否定”或“恢复”"), refusal(ledgerMark("fact:G-1", "MAYBE", "")));
        assertEquals(java.util.Optional.of("备注不能超过 1000 字"), refusal(ledgerMark("fact:G-1", "RESTORED", "长".repeat(1001))));
        assertTrue(controller.getRoundtableV2(meetingId).getData().getLedgerMarks().isEmpty());
    }

    private java.util.Optional<String> refusal(JSONObject mark) {
        com.aimeeting.room.common.ApiResponse<JSONObject> response = controller.markRoundtableV2Ledger(meetingId, mark);
        return response.getCode() == 200 ? java.util.Optional.empty() : java.util.Optional.of(response.getMsg());
    }

    private static JSONObject ledgerMark(String key, String status, String note) {
        JSONObject snapshot = new JSONObject(true);
        snapshot.put("kind", "论点");
        snapshot.put("subject", "红队 · Q1");
        snapshot.put("by", "红队");
        snapshot.put("verdict", "红队论证未被采纳");
        snapshot.put("claim", "若下一季度需求转弱，这条结论最可能失效。");
        JSONObject mark = new JSONObject(true);
        mark.put("key", key);
        mark.put("status", status);
        mark.put("note", note);
        mark.put("snapshot", snapshot);
        return mark;
    }

    @Test
    void stockTopicPutsEastmoneyFactsFirstAndMembersMayCiteTheirNumbers() {
        Fixture fixture = new Fixture();
        fixture.card = CARD.replace("\"referenceClass\":null", "\"referenceClass\":null,"
                + "\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}");
        when(fixture.eastmoney.buildBundle("300750", "sz", "DAY")).thenReturn(stockBundle());
        String reply = answer("A", "市盈率22.5倍，处于近一年较低分位", "F-1", "A", "订单需求偏强", "L-1");
        fixture.answers("甲", reply);
        fixture.answers("乙", reply);
        fixture.answers("丙", reply);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject firstFact = view.getFacts().getJSONObject(0);
        assertEquals("F-1", firstFact.getString("id"));
        assertEquals("东方财富", firstFact.getString("source"));
        assertTrue(firstFact.getBooleanValue("singleSource"), firstFact.toJSONString());
        assertTrue(view.getFacts().toJSONString().contains("22.50倍"), view.getFacts().toJSONString());
        assertTrue(view.getFacts().toJSONString().contains("近60个交易日涨跌幅"), view.getFacts().toJSONString());
        assertTrue(!answerOf(view, "甲").getBooleanValue("skipped"), answerOf(view, "甲").toJSONString());
        assertTrue(answerOf(view, "甲").toJSONString().contains("22.5倍，"), answerOf(view, "甲").toJSONString());
        verify(fixture.eastmoney, times(1)).buildBundle("300750", "sz", "DAY");
        verify(fixture.reviewed, times(3)).search(anyString(), anyString(), anyString(), anyLong());
        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(fixture.orchestrator, org.mockito.Mockito.atLeastOnce())
                .callModelStrict(anyString(), org.mockito.ArgumentMatchers.contains("主持人"), prompts.capture(),
                        nullable(Integer.class));
        assertTrue(prompts.getAllValues().get(0).contains("东方财富"), prompts.getAllValues().get(0));
    }

    @Test
    void generalTopicNeverCallsEastmoney() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.eastmoney, never()).buildBundle(anyString(), anyString(), anyString());
    }

    @Test
    void eastmoneyFailureBecomesAGapAndTheMeetingContinues() {
        Fixture fixture = new Fixture();
        fixture.card = CARD.replace("\"referenceClass\":null", "\"referenceClass\":null,"
                + "\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}");
        when(fixture.eastmoney.buildBundle("300750", "sz", "DAY")).thenThrow(new IllegalStateException("quote_unavailable"));
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals("G-1", view.getFacts().getJSONObject(0).getString("id"));
        assertTrue(view.getFacts().getJSONObject(0).getString("question").contains("东方财富"));
        verify(fixture.writer).concludeIfCurrent(anyLong(), anyLong(), anyInt(), anyInt(),
                nullable(String.class), anyString(), anyString(), anyString(), any(Date.class));
    }

    @Test
    void invalidStockCodeIsTreatedAsAGeneralTopic() {
        Fixture fixture = new Fixture();
        fixture.card = CARD.replace("\"referenceClass\":null", "\"referenceClass\":null,"
                + "\"stock\":{\"symbol\":\"CATL\",\"market\":\"sz\"}");
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.eastmoney, never()).buildBundle(anyString(), anyString(), anyString());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getIssueCard().get("stock") == null, view.getIssueCard().toJSONString());
    }

    @Test
    void stockMeetingAddsReferenceClassAndAnOutcomeDistributionWithMinority() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", withOutcome(base, "下跌8%–23%的可能性不高", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(base, "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getFacts().toJSONString().contains("历史参照"), view.getFacts().toJSONString());
        assertTrue(view.getFacts().toJSONString().contains("P50"), view.getFacts().toJSONString());
        JSONArray options = view.getOutcomeQuestion().getJSONArray("options");
        assertEquals(List.of("跌幅超过23%", "下跌8%–23%", "在±8%以内", "上涨8%–23%", "涨幅超过23%"),
                options.stream().map(option -> ((JSONObject) option).getString("label"))
                        .collect(java.util.stream.Collectors.toList()));
        assertTrue(!answerOf(view, "甲").getBooleanValue("skipped"), answerOf(view, "甲").toJSONString());

        JSONObject outcome = view.getResult().getJSONObject("outcome");
        assertEquals("C", outcome.getString("aggregateMode"));
        JSONObject middle = outcome.getJSONArray("options").getJSONObject(2);
        assertEquals(0.4333, middle.getDoubleValue("mean"), 0.001);
        assertEquals(List.of("乙"), outcome.getJSONArray("minority").stream()
                .map(member -> ((JSONObject) member).getString("memberName"))
                .collect(java.util.stream.Collectors.toList()));
    }

    @Test
    void outcomeQuestionStartsFromTheLastTradingDayClose() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        String valid = withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        // The meeting date may be a weekend; the interval is measured from the latest close actually available.
        JSONObject outcome = controller.getRoundtableV2(meetingId).getData().getOutcomeQuestion();
        assertEquals("2026-10-16", outcome.getString("baseDate"), outcome.toJSONString());
        assertEquals(0, new java.math.BigDecimal("102").compareTo(outcome.getBigDecimal("baseClose")), outcome.toJSONString());
        assertTrue(outcome.getString("title").contains("以2026-10-16收盘价为起点"), outcome.toJSONString());
    }

    @Test
    void eastmoneyHistoryIsRetriedOnceBeforeGivingUp() {
        Fixture fixture = stockFixtureWithHistory();
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt()))
                .thenThrow(new IllegalStateException("unexpected end of stream")).thenReturn(history());
        String valid = withOutcome(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getOutcomeQuestion() != null, view.getFacts().toJSONString());
        assertEquals("东方财富", factWhoseQuestionContains(view, "历史参照").getString("source"));
    }

    @Test
    void historyFallsBackToTencentAndTheFactNamesItsSource() {
        Fixture fixture = stockFixtureWithHistory();
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt()))
                .thenThrow(new IllegalStateException("unexpected end of stream"));
        when(fixture.eastmoney.fetchTencentDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(history());
        String valid = withOutcome(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getOutcomeQuestion() != null, view.getFacts().toJSONString());
        JSONObject reference = factWhoseQuestionContains(view, "历史参照");
        assertEquals("腾讯证券", reference.getString("source"));
        // The label names the stock's own bars and Tencent only as the data channel: in meeting
        // 20261211-090939-hk09988 all three members read "程序按腾讯不复权日K计算" as Tencent Holdings' history.
        String statement = reference.getString("statement");
        assertTrue(statement.startsWith("历史参照（本股近"), statement);
        assertTrue(statement.contains("程序按本股前复权日K计算，日K取自腾讯证券行情接口）"), statement);
        assertFalse(statement.contains("按腾讯"), statement);
    }

    @Test
    void stockFactsAreRoundedToTwoDecimalsWithPlainDates() {
        Fixture fixture = stockFixtureWithHistory();
        EastmoneyMarketDataService.MarketDataBundle bundle = stockBundle();
        Map<String, Object> valuation = new java.util.LinkedHashMap<>();
        valuation.put("tradeDate", "2026-10-16 00:00:00");
        valuation.put("peTtm", new java.math.BigDecimal("15.07936443"));
        valuation.put("pePercentile1y", new java.math.BigDecimal("0.3846153846"));
        valuation.put("pbMrq", new java.math.BigDecimal("3.37876797"));
        valuation.put("pbPercentile1y", new java.math.BigDecimal("0.3846153846"));
        bundle.getPayload().put("valuation", valuation);
        bundle.getPayload().put("financials", List.of(Map.of("reportDate", "2026-06-30 00:00:00",
                "revenue", new java.math.BigDecimal("276917000000"),
                "revenueYoyPct", new java.math.BigDecimal("54.800369148545"),
                "netProfit", new java.math.BigDecimal("43284000000"),
                "netProfitYoyPct", new java.math.BigDecimal("41.983941749454"))));
        when(fixture.eastmoney.buildBundle("300750", "sz", "DAY")).thenReturn(bundle);
        String valid = withOutcome(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        String facts = controller.getRoundtableV2(meetingId).getData().getFacts().toJSONString();
        assertTrue(facts.contains("市盈率TTM（2026-10-16）：15.08倍"), facts);
        assertTrue(facts.contains("市盈率TTM近一年分位（2026-10-16，0%为近一年最低）：0.38%"), facts);
        assertTrue(facts.contains("营业总收入同比（报告期 2026-06-30）：54.80%"), facts);
        assertTrue(!facts.contains("00:00:00"), facts);
    }

    @Test
    void stockMeetingAsksForAnOutcomeExpiryItemAndNoLongerForOneItemPerGap() {
        Fixture fixture = stockFixtureWithHistory();
        String valid = withOutcome(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        ArgumentCaptor<com.aimeeting.room.dto.MeetingDetailVO.DecisionArtifactVO> card =
                ArgumentCaptor.forClass(com.aimeeting.room.dto.MeetingDetailVO.DecisionArtifactVO.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.aimeeting.room.dto.ProgramTrackingItemSpec>> specs = ArgumentCaptor.forClass(List.class);
        verify(fixture.workflow).markMeetingConcluded(any(), card.capture(), specs.capture());
        // Gaps stay visible in the result; they are no longer refreshed daily through ordinary web search.
        assertTrue(card.getValue().getOpenQuestions() == null || card.getValue().getOpenQuestions().isEmpty(),
                card.getValue().getOpenQuestions() + "");
        assertEquals(1, specs.getValue().size(), specs.getValue().toString());
        com.aimeeting.room.dto.ProgramTrackingItemSpec expiry = specs.getValue().get(0);
        assertEquals("OUTCOME_EXPIRY", expiry.getItemType());
        assertTrue(expiry.getTitle().startsWith("结果到期判定："), expiry.getTitle());
        assertTrue(expiry.isAutoRefresh());
        assertEquals("SYSTEM", expiry.getOwnerType());
        // 60 trading days ≈ 84 calendar days after the base close, checked at 17:00, after both the A-share and the
        // Hong Kong close; until then it is checked every day from tomorrow, so a large move can suggest a review.
        Date expected = Date.from(java.time.LocalDate.parse("2026-10-16").plusDays(84).atTime(17, 0)
                .atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant());
        Date tomorrow = Date.from(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1).atTime(17, 0)
                .atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant());
        assertEquals(tomorrow, expiry.getNextCheckAt());
        assertEquals(expected, expiry.getDueAt());
    }

    @Test
    void assumptionDisputeBecomesAManualTrackingItem() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "需求偏弱", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.classifyReplies.add("{\"disputes\":[{\"questionId\":\"Q2\",\"type\":\"ASSUMPTION\","
                + "\"crux\":\"若下季度订单回暖，则偏强；否则偏弱\"}]}");

        fixture.service.run(meetingId, EPOCH);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.aimeeting.room.dto.ProgramTrackingItemSpec>> specs = ArgumentCaptor.forClass(List.class);
        verify(fixture.workflow).markMeetingConcluded(any(), any(), specs.capture());
        assertEquals(1, specs.getValue().size(), specs.getValue().toString());
        com.aimeeting.room.dto.ProgramTrackingItemSpec assumption = specs.getValue().get(0);
        assertEquals("ASSUMPTION_DISPUTE", assumption.getItemType());
        assertTrue(assumption.getTitle().contains("订单与需求") && assumption.getTitle().contains("若下季度订单回暖"),
                assumption.getTitle());
        assertTrue(!assumption.isAutoRefresh() && assumption.getNextCheckAt() == null, assumption.toString());
        assertEquals("HUMAN", assumption.getOwnerType());
    }

    /** From the moderator's card to the verdict: gold gets the same question, tracking item and scoring as a stock. */
    @Test
    void aGoldMeetingGetsAProgramBuiltOutcomeAndIsJudgedOnSpotGoldAtExpiry() {
        Fixture fixture = new Fixture();
        fixture.card = CARD.replace("\"referenceClass\":null", "\"referenceClass\":null,\"horizonTradingDays\":60,"
                + "\"priceSeries\":\"XAU\"");
        List<Map<String, Object>> meetingBars = goldBars(400, java.time.LocalDate.of(2026, 11, 6));
        when(fixture.eastmoney.fetchSpotGoldDailyHistory(anyInt())).thenReturn(meetingBars);
        ReflectionTestUtils.setField(fixture.service, "domains", List.of(new StockMeetingDomain(fixture.eastmoney),
                new GoldMeetingDomain(fixture.eastmoney, goldClock(java.time.LocalDate.of(2026, 11, 9)))));
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(base, "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));

        fixture.service.run(meetingId, EPOCH);

        String prompt = fixture.moderatorPrompts.get(0);
        assertTrue(prompt.substring(prompt.indexOf("只输出 JSON")).contains("\"priceSeries\":"), prompt);
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject outcome = view.getOutcomeQuestion();
        assertEquals("2026-11-06", outcome.getString("baseDate"), outcome.toJSONString());
        assertTrue(outcome.getString("title").contains("现货黄金"), outcome.toJSONString());
        assertTrue(view.getFacts().toJSONString().contains("现货黄金收盘价"), view.getFacts().toJSONString());
        assertTrue(view.getFacts().toJSONString().contains("历史参照"), view.getFacts().toJSONString());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.aimeeting.room.dto.ProgramTrackingItemSpec>> specs = ArgumentCaptor.forClass(List.class);
        verify(fixture.workflow).markMeetingConcluded(any(), any(), specs.capture());
        com.aimeeting.room.dto.ProgramTrackingItemSpec expiry = specs.getValue().get(0);
        assertEquals("OUTCOME_EXPIRY", expiry.getItemType());
        assertTrue(!expiry.getDescription().contains("复权"), expiry.getDescription());

        // 60 bars later the close is 112.2 against the base close of 102: +10.00%, the interval above +8%.
        List<Map<String, Object>> expiryBars = new ArrayList<>(meetingBars);
        java.time.LocalDate day = java.time.LocalDate.of(2026, 11, 6);
        for (int i = 1; i <= 60; i++) {
            do {
                day = day.plusDays(1);
            } while (day.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || day.getDayOfWeek() == java.time.DayOfWeek.SUNDAY);
            Map<String, Object> bar = new java.util.LinkedHashMap<>();
            bar.put("date", day.toString());
            bar.put("close", new java.math.BigDecimal(i == 60 ? "112.2" : "105"));
            expiryBars.add(bar);
        }
        when(fixture.eastmoney.fetchSpotGoldDailyHistory(anyInt())).thenReturn(expiryBars);
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney),
                new GoldMeetingDomain(fixture.eastmoney, goldClock(day.plusDays(1)))));

        JSONObject verdict = judge.judge(meetingId);

        assertEquals("JUDGED", verdict.getString("status"), verdict.toJSONString());
        assertEquals(day.toString(), verdict.getString("endDate"));
        assertEquals(10.00, verdict.getDoubleValue("returnPct"), 0.001);
        assertEquals("D", verdict.getString("observedOptionId"));
        assertEquals("东方财富现货黄金 XAU/USD", verdict.getString("priceCaliber"));
        assertEquals(0.095, memberScore(verdict, "甲").getDoubleValue("rps"), 0.0001);
    }

    private static java.time.Clock goldClock(java.time.LocalDate day) {
        java.time.ZoneId market = java.time.ZoneId.of("Asia/Shanghai");
        return java.time.Clock.fixed(day.atTime(10, 0).atZone(market).toInstant(), market);
    }

    /** Weekday bars ending on {@code last}, closes alternating 100/102 and ending at 102. */
    private static List<Map<String, Object>> goldBars(int count, java.time.LocalDate last) {
        List<Map<String, Object>> bars = new ArrayList<>();
        java.time.LocalDate day = last;
        for (int i = 0; i < count; day = day.minusDays(1)) {
            if (day.getDayOfWeek() == java.time.DayOfWeek.SATURDAY || day.getDayOfWeek() == java.time.DayOfWeek.SUNDAY) continue;
            Map<String, Object> bar = new java.util.LinkedHashMap<>();
            bar.put("date", day.toString());
            bar.put("close", new java.math.BigDecimal(i % 2 == 0 ? "102" : "100"));
            bars.add(0, bar);
            i++;
        }
        return bars;
    }

    @Test
    void outcomeIsNotJudgedBeforeTheHorizonHasPassed() {
        Fixture fixture = judgedStockMeeting();
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(10, "103"));
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney)));

        JSONObject verdict = judge.judge(meetingId);

        assertEquals("NOT_DUE", verdict.getString("status"), verdict.toJSONString());
        assertEquals(10, verdict.getIntValue("elapsedTradingDays"));
        assertEquals(60, verdict.getIntValue("horizonTradingDays"));
        assertTrue(controller.getRoundtableV2(meetingId).getData().getOutcomeJudgement() == null);
    }

    @Test
    void outcomeIsJudgedOnTheSameSeriesAndScoredAgainstAUniformGuess() {
        Fixture fixture = judgedStockMeeting();
        // Base close 102 on 2026-10-16; 60 bars later the close is 112.2, a 10.00% rise → "上涨8%–23%" (D).
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(60, "112.2"));
        org.mockito.Mockito.clearInvocations(fixture.eastmoney);
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney)));

        JSONObject verdict = judge.judge(meetingId);

        assertEquals("JUDGED", verdict.getString("status"), verdict.toJSONString());
        assertEquals("2026-10-16", verdict.getString("baseDate"));
        assertEquals("x60", verdict.getString("endDate"));
        assertEquals(10.00, verdict.getDoubleValue("returnPct"), 0.001);
        assertEquals("D", verdict.getString("observedOptionId"));
        assertEquals("上涨8%–23%", verdict.getString("observedLabel"));
        assertEquals("东方财富", verdict.getString("source"));
        assertEquals(0.1416, verdict.getJSONObject("pooled").getDoubleValue("rps"), 0.001);
        assertEquals(0.8356, verdict.getJSONObject("pooled").getDoubleValue("brier"), 0.001);
        assertEquals(0.15, verdict.getJSONObject("uniform").getDoubleValue("rps"), 0.0001);
        assertEquals(0.8, verdict.getJSONObject("uniform").getDoubleValue("brier"), 0.0001);
        // A random walk with the question's own σ (15.37% over the horizon) is the harder baseline to beat.
        assertEquals(15.37, controller.getRoundtableV2(meetingId).getData().getOutcomeQuestion()
                .getDoubleValue("sigmaPct"), 0.001);
        JSONObject randomWalk = verdict.getJSONObject("randomWalk");
        double[] expected = {0.0673, 0.2341, 0.3972, 0.2341, 0.0673};
        JSONArray probabilities = randomWalk.getJSONArray("probabilities");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], probabilities.getDoubleValue(i), 0.0005, randomWalk.toJSONString());
        }
        assertEquals(0.1470, randomWalk.getDoubleValue("rps"), 0.0005);
        assertEquals(0.8082, randomWalk.getDoubleValue("brier"), 0.0005);
        JSONObject first = memberScore(verdict, "甲");
        assertEquals(0.095, first.getDoubleValue("rps"), 0.0001);
        assertEquals(0.76, first.getDoubleValue("brier"), 0.0001);
        JSONObject second = memberScore(verdict, "乙");
        assertEquals(0.295, second.getDoubleValue("rps"), 0.0001);
        assertEquals(1.16, second.getDoubleValue("brier"), 0.0001);

        // Judged once: the stored verdict is shown and later checks do not fetch prices again.
        assertEquals("JUDGED", controller.getRoundtableV2(meetingId).getData().getOutcomeJudgement().getString("status"));
        assertEquals("JUDGED", judge.judge(meetingId).getString("status"));
        verify(fixture.eastmoney, times(1)).fetchDailyHistory(eq("300750"), eq("sz"), anyInt());
    }

    @Test
    void aLargeMoveBeforeExpirySuggestsAReviewOnceAndASmallOneDoesNot() {
        Fixture fixture = judgedStockMeeting();
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney)));
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(10, "103"));

        assertEquals("NOT_DUE", judge.judge(meetingId).getString("status"));
        assertTrue(controller.getRoundtableV2(meetingId).getData().getReviewHints().isEmpty());

        // 102 → 120 in 10 of 60 days: +17.65% against σ·√(10/60) ≈ 6.27% is about 2.8 standard deviations.
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(10, "120"));
        JSONObject pending = judge.judge(meetingId);
        judge.judge(meetingId);

        assertEquals("NOT_DUE", pending.getString("status"));
        assertEquals(2.81, pending.getDoubleValue("z"), 0.02);
        // The next check is after tomorrow's close, never "24 hours after a check made during trading".
        com.aimeeting.room.entity.AiMeetingTrackingItem item = new com.aimeeting.room.entity.AiMeetingTrackingItem();
        item.setMeetingId(meetingId);
        Date tomorrowAfterClose = Date.from(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1)
                .atTime(17, 0).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant());
        assertEquals(tomorrowAfterClose, judge.refresh(item).nextCheckAt);
        JSONArray hints = controller.getRoundtableV2(meetingId).getData().getReviewHints();
        assertEquals(1, hints.size(), hints.toJSONString());
        JSONObject hint = hints.getJSONObject(0);
        assertEquals("PRICE", hint.getString("kind"));
        assertTrue(hint.getString("text").contains("+17.65%") && hint.getString("text").contains("2.8 个标准差"),
                hint.getString("text"));
    }

    @Test
    void theVersionChangesWhenARecordIsAddedOrRewrittenAndStaysOtherwise() {
        Fixture fixture = judgedStockMeeting();
        String concluded = fixture.service.version(meetingId);
        assertEquals(concluded, fixture.service.version(meetingId), "nothing changed, same version");

        fixture.service.suggestReview(meetingId, 7L, "海外关税", "美国宣布加征关税");
        String added = fixture.service.version(meetingId);
        fixture.service.suggestReview(meetingId, 7L, "海外关税", "美国加征关税正式落地，税率提高");
        String rewritten = fixture.service.version(meetingId);

        assertTrue(!added.equals(concluded), added);
        assertTrue(!rewritten.equals(added), "an updated payload must change the version too");
        assertEquals(fixture.service.version(meetingId), controller.getRoundtableV2Version(meetingId).getData());
    }

    @Test
    void aKeyChangeInATrackingItemSuggestsAReviewWithTheLatestNote() {
        Fixture fixture = judgedStockMeeting();

        fixture.service.suggestReview(meetingId, 7L, "海外关税", "美国宣布加征关税");
        fixture.service.suggestReview(meetingId, 7L, "海外关税", "美国加征关税正式落地");

        JSONArray hints = controller.getRoundtableV2(meetingId).getData().getReviewHints();
        assertEquals(1, hints.size(), hints.toJSONString());
        assertEquals("TRACKING", hints.getJSONObject(0).getString("kind"));
        assertEquals("追踪项「海外关税」有关键变化：美国加征关税正式落地", hints.getJSONObject(0).getString("text"));
    }

    @Test
    void historyUnavailableAtExpiryIsReportedAndNotScored() {
        Fixture fixture = judgedStockMeeting();
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt()))
                .thenThrow(new IllegalStateException("unexpected end of stream"));
        when(fixture.eastmoney.fetchTencentDailyHistory(eq("300750"), eq("sz"), anyInt()))
                .thenThrow(new IllegalStateException("empty_tencent_kline"));
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney)));

        JSONObject verdict = judge.judge(meetingId);

        assertEquals("UNAVAILABLE", verdict.getString("status"), verdict.toJSONString());
        assertTrue(verdict.getString("reason") != null && !verdict.getString("reason").isBlank(), verdict.toJSONString());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getOutcomeJudgement() == null);
    }

    @Test
    void programJudgedTrackingItemSaysWhereTheVerdictStands() {
        Fixture fixture = judgedStockMeeting();
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(60, "112.2"));
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney)));
        com.aimeeting.room.entity.AiMeetingTrackingItem item = new com.aimeeting.room.entity.AiMeetingTrackingItem();
        item.setId(9L);
        item.setMeetingId(meetingId);
        item.setItemType("OUTCOME_EXPIRY");

        assertTrue(judge.supports("OUTCOME_EXPIRY") && !judge.supports("OPEN_QUESTION"));
        ProgramTrackingHandler.Check check = judge.refresh(item);

        assertEquals("success", check.status);
        assertTrue(check.done && check.nextCheckAt == null, check.note);
        assertTrue(check.note.contains("+10.00%") && check.note.contains("上涨8%–23%")
                && check.note.contains("RPS") && check.note.contains("均匀"), check.note);
    }

    @Test
    void soloAnalystAnswersTheSameCardAndFactBaseInOnePassAndIsStoredOnce() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "B", "需求偏弱", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.soloReplies.add(answer("B", "营收增速放缓", "F-1", "B", "订单待核", "L-1"));
        fixture.service.run(meetingId, EPOCH);
        JSONObject before = controller.getRoundtableV2(meetingId).getData().getResult();

        JSONObject solo = fixture.service.solo(meetingId);
        JSONObject again = fixture.service.solo(meetingId);

        assertTrue(!solo.getBooleanValue("skipped"), solo.toJSONString());
        assertEquals("单人分析", solo.getString("memberName"));
        assertEquals("deepseek-chat", solo.getString("modelType"));
        assertEquals(JSON.parseObject(solo.toJSONString()), JSON.parseObject(again.toJSONString()));
        assertEquals(1, fixture.calls.stream().filter("solo:单人"::equals).count(), fixture.calls.toString());
        // Same evidence as the members had before the meeting, nothing from the discussion.
        String prompt = fixture.soloPrompts.get(0);
        assertTrue(prompt.contains("F-1") && prompt.contains("L-1") && !prompt.contains("质询"), prompt);
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(JSON.parseObject(solo.toJSONString()), JSON.parseObject(view.getSolo().toJSONString()));
        assertEquals(before.toJSONString(), view.getResult().toJSONString());
    }

    @Test
    void soloIsRefusedBeforeTheMeetingHasASummary() {
        Fixture fixture = new Fixture();
        fixture.down.add("divergence:甲");
        fixture.down.add("divergence:乙");
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.service.run(meetingId, EPOCH);

        IllegalStateException refused = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.solo(meetingId));

        assertTrue(refused.getMessage().contains("结束"), refused.getMessage());
        assertEquals(0, fixture.calls.stream().filter(call -> call.startsWith("solo")).count());
    }

    @Test
    void soloWithUnsourcedNumbersIsRewrittenOnceAndNotStoredWhenStillInvalid() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.soloReplies.add(answer("A", "营收增长37%", "F-1", "A", "需求偏强", "L-1"));
        fixture.service.run(meetingId, EPOCH);

        IllegalStateException failed = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.solo(meetingId));

        assertTrue(failed.getMessage().contains("37%"), failed.getMessage());
        assertEquals(2, fixture.calls.stream().filter(call -> call.startsWith("solo")).count(), fixture.calls.toString());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getSolo() == null);
    }

    @Test
    void soloModelDownIsReportedAndNothingIsStored() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.service.run(meetingId, EPOCH);
        fixture.down.add("solo:单人");

        IllegalStateException failed = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> fixture.service.solo(meetingId));

        assertTrue(failed.getMessage().contains("模型调用失败"), failed.getMessage());
        assertTrue(controller.getRoundtableV2(meetingId).getData().getSolo() == null);
    }

    @Test
    void expiryJudgementScoresTheSoloAnalystNextToThePooledForecast() {
        Fixture fixture = judgedStockMeeting();
        fixture.soloReplies.add(withOutcome(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"),
                "需求稳定", 0, 0.2, 0.3, 0.4, 0.1));
        fixture.service.solo(meetingId);
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(historyAfterBase(60, "112.2"));
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records, List.of(new StockMeetingDomain(fixture.eastmoney)));

        JSONObject verdict = judge.judge(meetingId);

        // Observed D: cumulative (0, .2, .5, .9) vs (0, 0, 0, 1) → RPS .075; Brier .04 + .09 + .36 + .01 = .50.
        assertEquals(0.075, verdict.getJSONObject("solo").getDoubleValue("rps"), 0.0001);
        assertEquals(0.5, verdict.getJSONObject("solo").getDoubleValue("brier"), 0.0001);
        assertEquals(3, verdict.getJSONArray("members").size());
    }

    @Test
    void stockFactBaseCarriesTheEastmoneyFinancialRatiosWithThePreviousPeriod() {
        Fixture fixture = stockFixtureWithHistory();
        EastmoneyMarketDataService.MarketDataBundle bundle = stockBundle();
        Map<String, Object> latest = new java.util.LinkedHashMap<>();
        latest.put("reportDate", "2026-06-30 00:00:00");
        latest.put("revenue", new java.math.BigDecimal("178000000000"));
        latest.put("revenueYoyPct", new java.math.BigDecimal("8.5"));
        latest.put("netProfit", new java.math.BigDecimal("30500000000"));
        latest.put("netProfitYoyPct", new java.math.BigDecimal("12.3"));
        latest.put("netProfitExNonRecurring", new java.math.BigDecimal("28100000000"));
        latest.put("roePct", new java.math.BigDecimal("9.87"));
        latest.put("grossMarginPct", new java.math.BigDecimal("23.93"));
        latest.put("netMarginPct", new java.math.BigDecimal("5.21"));
        latest.put("cashToRevenuePct", new java.math.BigDecimal("12.6"));
        latest.put("debtRatioPct", new java.math.BigDecimal("70.1"));
        Map<String, Object> previous = new java.util.LinkedHashMap<>();
        previous.put("reportDate", "2026-03-31 00:00:00");
        previous.put("grossMarginPct", new java.math.BigDecimal("24.82"));
        previous.put("debtRatioPct", new java.math.BigDecimal("71.4"));
        bundle.getPayload().put("financials", List.of(latest, previous));
        when(fixture.eastmoney.buildBundle("300750", "sz", "DAY")).thenReturn(bundle);
        String valid = withOutcome(answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        String facts = controller.getRoundtableV2(meetingId).getData().getFacts().toJSONString();
        assertTrue(facts.contains("扣非归母净利润（报告期 2026-06-30，累计）：281.00亿元"), facts);
        assertTrue(facts.contains("加权净资产收益率（报告期 2026-06-30）：9.87%"), facts);
        assertTrue(facts.contains("销售毛利率（报告期 2026-06-30）：23.93%（上一报告期 2026-03-31：24.82%）"), facts);
        assertTrue(facts.contains("资产负债率（报告期 2026-06-30）：70.10%（上一报告期 2026-03-31：71.40%）"), facts);
        assertTrue(facts.contains("经营现金流净额占营收比例（报告期 2026-06-30）：12.60%"), facts);
        assertTrue(fixture.moderatorPrompts.get(0).contains("销售毛利率"), fixture.moderatorPrompts.get(0));
    }

    @Test
    void outcomeProbabilitiesNotSummingToOneAreRewrittenOnce() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        String valid = withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1);
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.4, 0.2, 0.1), valid);
        fixture.answers("乙", valid);
        fixture.answers("丙", valid);

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(!answerOf(view, "甲").getBooleanValue("skipped"), answerOf(view, "甲").toJSONString());
        assertEquals(2, fixture.calls.stream().filter("divergence:甲"::equals).count(), fixture.calls.toString());
    }

    @Test
    void generalTopicHasNoOutcomeQuestion() {
        Fixture fixture = new Fixture();
        fixture.answers("甲", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("乙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));
        fixture.answers("丙", answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1"));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertTrue(view.getOutcomeQuestion() == null);
        assertTrue(view.getResult().get("outcome") == null, view.getResult().toJSONString());
    }

    /** Runs a meeting that touches every section and writes the API payload as the frontend's test sample. */
    @Test
    void richMeetingProducesEverySectionOfTheFrontendSample() throws Exception {
        Fixture fixture = stockFixtureWithHistory();
        // Q1 is a first-round consensus (red team target); Q2 splits, and 丙 moves to 乙's side after cross-examination.
        String agree = answer("A", "市盈率22.5倍，处于近一年较低分位", "F-4", "A", "订单需求偏强", "L-1");
        String split = answer("A", "营收同比8.5%，增速一般", "F-9", "B", "订单规模80亿元，增速放缓", "L-1");
        fixture.answers("甲", withOutcome(agree, "下跌8%–23%的可能性不高", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(split, "估值不低", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(agree, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.finalAnswers("丙", withOutcome(withChangeReason(
                answer("A", "市盈率22.5倍，处于近一年较低分位", "F-4", "B", "订单增速放缓", "L-1"),
                "Q2", "质询后认为订单增速放缓的证据更扎实"), "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        java.nio.file.Path sample = java.nio.file.Paths.get("target", "roundtable-v2-sample.json");
        java.nio.file.Files.writeString(sample, JSON.toJSONString(view, true));
        JSONObject result = view.getResult();
        assertTrue(view.getOutcomeQuestion() != null && result.getJSONObject("outcome") != null);
        assertEquals(1, result.getJSONArray("changes").size());
        assertEquals("INTERPRETATION", result.getJSONArray("disputes").getJSONObject(0).getString("type"));
        assertTrue(!view.getCrossExams().isEmpty() && view.getRedTeam() != null);
    }

    private Fixture stockFixtureWithHistory() {
        Fixture fixture = new Fixture();
        fixture.card = CARD.replace("\"referenceClass\":null", "\"referenceClass\":null,\"horizonTradingDays\":60,"
                + "\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}");
        when(fixture.eastmoney.buildBundle("300750", "sz", "DAY")).thenReturn(stockBundle());
        when(fixture.eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(history());
        return fixture;
    }

    /** Closes alternate 100/102: daily volatility ≈ 1.98%, so σ over 60 days ≈ 15.4% → bounds 8% and 23%. */
    private static List<Map<String, Object>> history() {
        List<Map<String, Object>> history = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            Map<String, Object> bar = new java.util.LinkedHashMap<>();
            bar.put("date", i == 399 ? "2026-10-16" : "d" + i);
            bar.put("close", new java.math.BigDecimal(i % 2 == 0 ? "100" : "102"));
            history.add(bar);
        }
        return history;
    }

    /** A concluded stock meeting: 甲 and 丙 forecast (0, .1, .5, .3, .1), 乙 forecasts (.1, .5, .3, .1, 0). */
    private Fixture judgedStockMeeting() {
        Fixture fixture = stockFixtureWithHistory();
        String base = answer("A", "营收稳健", "F-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.answers("乙", withOutcome(base, "估值偏高", 0.1, 0.5, 0.3, 0.1, 0));
        fixture.answers("丙", withOutcome(base, "需求稳定", 0, 0.1, 0.5, 0.3, 0.1));
        fixture.service.run(meetingId, EPOCH);
        return fixture;
    }

    /** The meeting's history plus bars x1..xN after the 2026-10-16 base close of 102; the last one closes at lastClose. */
    private static List<Map<String, Object>> historyAfterBase(int bars, String lastClose) {
        List<Map<String, Object>> history = history();
        for (int i = 1; i <= bars; i++) {
            Map<String, Object> bar = new java.util.LinkedHashMap<>();
            bar.put("date", "x" + i);
            bar.put("close", new java.math.BigDecimal(i == bars ? lastClose : "105"));
            history.add(bar);
        }
        return history;
    }

    private static JSONObject memberScore(JSONObject verdict, String memberName) {
        for (Object item : verdict.getJSONArray("members")) {
            JSONObject member = (JSONObject) item;
            if (memberName.equals(member.getString("memberName"))) return member;
        }
        throw new AssertionError("no score for " + memberName + " in " + verdict);
    }

    private static String memberPrompt(Fixture fixture, String stageAndName) {
        for (String entry : fixture.memberPrompts) {
            if (entry.startsWith(stageAndName + "|")) return entry.substring(stageAndName.length() + 1);
        }
        throw new AssertionError("no " + stageAndName + " call in " + fixture.calls);
    }

    private static JSONObject intervention(String type, String content, String source, Long targetMemberId) {
        JSONObject request = new JSONObject(true);
        request.put("type", type);
        request.put("content", content);
        if (source != null) request.put("source", source);
        if (targetMemberId != null) request.put("targetMemberId", targetMemberId);
        return request;
    }

    private static JSONObject factWhoseQuestionContains(RoundtableV2ViewVO view, String text) {
        for (Object item : view.getFacts()) {
            JSONObject fact = (JSONObject) item;
            if (fact.getString("question") != null && fact.getString("question").contains(text)) return fact;
        }
        throw new AssertionError("no fact about " + text + " in " + view.getFacts());
    }

    private static String withOutcome(String answerJson, String reason, double... probabilities) {
        JSONObject root = JSON.parseObject(answerJson);
        JSONObject outcome = new JSONObject(true);
        outcome.put("questionId", "OUTCOME");
        JSONObject distribution = new JSONObject(true);
        String[] ids = {"A", "B", "C", "D", "E"};
        for (int i = 0; i < ids.length; i++) distribution.put(ids[i], probabilities[i]);
        outcome.put("probabilities", distribution);
        JSONObject because = new JSONObject(true);
        because.put("text", reason);
        because.put("factIds", List.of("F-1"));
        outcome.put("reasons", List.of(because));
        outcome.put("falsifier", "若需求明显转弱则判断失效");
        root.getJSONArray("answers").add(outcome);
        return root.toJSONString();
    }

    private static EastmoneyMarketDataService.MarketDataBundle stockBundle() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("symbol", "300750");
        payload.put("market", "sz");
        payload.put("stockDetail", Map.of("changePercent", new java.math.BigDecimal("1.23"),
                "marketCap", new java.math.BigDecimal("850000000000")));
        payload.put("valuation", Map.of("tradeDate", "2026-10-16", "peTtm", new java.math.BigDecimal("22.5"),
                "pePercentile1y", new java.math.BigDecimal("35.0"), "pbMrq", new java.math.BigDecimal("4.8"),
                "pbPercentile1y", new java.math.BigDecimal("40.0")));
        payload.put("financials", List.of(Map.of("reportDate", "2026-06-30 00:00:00",
                "revenue", new java.math.BigDecimal("178000000000"), "revenueYoyPct", new java.math.BigDecimal("8.5"),
                "netProfit", new java.math.BigDecimal("30500000000"), "netProfitYoyPct", new java.math.BigDecimal("12.3"))));
        Map<String, Object> indicators = new java.util.LinkedHashMap<>();
        indicators.put("asOfDate", "2026-10-16");
        indicators.put("close", new java.math.BigDecimal("180.50"));
        indicators.put("ma60", new java.math.BigDecimal("175.00"));
        indicators.put("priceVsMa20Pct", new java.math.BigDecimal("2.10"));
        indicators.put("return5Pct", new java.math.BigDecimal("-1.20"));
        indicators.put("return20Pct", new java.math.BigDecimal("3.40"));
        indicators.put("historicalVolatility20Pct", new java.math.BigDecimal("28.50"));
        payload.put("technicalIndicators", indicators);
        List<Map<String, Object>> bars = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            Map<String, Object> bar = new java.util.LinkedHashMap<>();
            java.math.BigDecimal close = new java.math.BigDecimal(150 + i);
            bar.put("date", "day-" + i);
            bar.put("close", close);
            bar.put("high", close.add(java.math.BigDecimal.ONE));
            bars.add(bar);
        }
        bars.get(bars.size() - 1).put("close", new java.math.BigDecimal("180.50"));
        payload.put("dailyKline", bars);
        return new EastmoneyMarketDataService.MarketDataBundle(payload, List.of(), List.of());
    }

    private static String withChangeReason(String answerJson, String questionId, String reason) {
        JSONObject root = JSON.parseObject(answerJson);
        for (Object item : root.getJSONArray("answers")) {
            JSONObject answer = (JSONObject) item;
            if (questionId.equals(answer.getString("questionId"))) answer.put("changeReason", reason);
        }
        return root.toJSONString();
    }

    private static String answer(String q1Option, String q1Reason, String q1Fact,
                                 String q2Option, String q2Reason, String q2Fact) {
        JSONArray answers = new JSONArray();
        answers.add(answerItem("Q1", q1Option, q1Reason, q1Fact));
        answers.add(answerItem("Q2", q2Option, q2Reason, q2Fact));
        JSONObject root = new JSONObject();
        root.put("answers", answers);
        return root.toJSONString();
    }

    private static JSONObject answerItem(String questionId, String optionId, String reason, String factId) {
        JSONObject item = new JSONObject(true);
        item.put("questionId", questionId);
        item.put("optionId", optionId);
        JSONObject because = new JSONObject(true);
        because.put("text", reason);
        because.put("factIds", List.of(factId));
        item.put("reasons", List.of(because));
        item.put("falsifier", "若下一季度需求明显转弱则判断失效");
        return item;
    }

    private static JSONObject reviewRequest(List<String> questionIds, String... facts) {
        JSONObject request = new JSONObject(true);
        request.put("questionIds", questionIds);
        JSONArray list = new JSONArray();
        for (String fact : facts) {
            JSONObject item = new JSONObject(true);
            item.put("content", fact);
            item.put("source", "公司公告");
            list.add(item);
        }
        request.put("facts", list);
        return request;
    }

    private static String singleAnswer(String questionId, String optionId, String reason, String factId) {
        JSONObject root = new JSONObject();
        JSONArray answers = new JSONArray();
        answers.add(answerItem(questionId, optionId, reason, factId));
        root.put("answers", answers);
        return root.toJSONString();
    }

    private static List<String> questionIds(JSONObject card) {
        List<String> ids = new ArrayList<>();
        for (Object item : card.getJSONArray("subQuestions")) ids.add(((JSONObject) item).getString("id"));
        return ids;
    }

    /** kind (with ":" + member id for member-level records) → payload, for comparing a meeting's records. */
    private Map<String, String> payloads(long id) {
        Map<String, String> payloads = new java.util.TreeMap<>();
        for (com.aimeeting.room.entity.AiMeetingV2Record record : records.selectByMeetingId(id)) {
            String key = record.getMemberId() == 0 ? record.getKind() : record.getKind() + ":" + record.getMemberId();
            payloads.put(key, record.getPayload());
        }
        return payloads;
    }

    private static com.aimeeting.room.entity.AiMeetingV2Record record(long id, String kind, String payload) {
        com.aimeeting.room.entity.AiMeetingV2Record record = new com.aimeeting.room.entity.AiMeetingV2Record();
        record.setMeetingId(id);
        record.setKind(kind);
        record.setMemberId(0L);
        record.setPayload(payload);
        record.setRunEpoch(EPOCH);
        return record;
    }

    private static JSONObject informedOf(RoundtableV2ViewVO view, String memberName) {
        for (Object item : view.getInformedAnswers()) {
            if (memberName.equals(((JSONObject) item).getString("memberName"))) return (JSONObject) item;
        }
        throw new AssertionError("no informed answer of " + memberName);
    }

    private static JSONObject factWithId(JSONArray facts, String id) {
        for (Object item : facts) {
            if (id.equals(((JSONObject) item).getString("id"))) return (JSONObject) item;
        }
        throw new AssertionError("no fact " + id + " in " + facts.toJSONString());
    }

    private static String lastMemberPrompt(Fixture fixture, String stageAndName) {
        String last = null;
        for (String prompt : fixture.memberPrompts) {
            if (prompt.startsWith(stageAndName + "|")) last = prompt;
        }
        if (last == null) throw new AssertionError("no prompt for " + stageAndName);
        return last;
    }

    private static List<String> factIdsAndTiers(JSONArray facts) {
        List<String> ids = new ArrayList<>();
        for (Object fact : facts) {
            JSONObject json = (JSONObject) fact;
            ids.add(json.getString("id") + ":" + json.getString("tier"));
        }
        return ids;
    }

    private static JSONObject answerOf(RoundtableV2ViewVO view, String memberName) {
        for (Object answer : view.getAnswers()) {
            JSONObject json = (JSONObject) answer;
            if (memberName.equals(json.getString("memberName"))) return json;
        }
        throw new AssertionError("no answer for " + memberName + " in " + view.getAnswers());
    }

    // 2026-12-06: research search defaults to Neon batch search (agy). Each batch of questions is one call; the old
    // reviewed path is never asked; an outage pauses the meeting and a resume asks the same questions again.
    @Test
    void neonSearchAnswersTheBaseAndEachResearchRoundInOneBatchWithoutReviewedSearch() {
        Fixture fixture = new Fixture();
        fixture.neon(prompt -> neonReply(prompt, Map.of("营收", "100|亿元|2025年", "出货", "23.7|%|2026年三季度")));
        String agree = answer("A", "营收稳健", "L-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\",\"全球储能装机量是多少？\"]}", "{\"questions\":[]}")));

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, never()).search(anyString(), anyString(), anyString(), anyLong());
        assertEquals(2, fixture.neonPrompts.size(), "one batch for the base, one for 甲's first round");
        assertTrue(fixture.neonPrompts.get(0).contains("2025年营收是多少？")
                && fixture.neonPrompts.get(0).contains("海外关税影响多大？"), fixture.neonPrompts.get(0));
        assertTrue(fixture.neonPrompts.get(1).contains("最新季度出货同比增速是多少？")
                && fixture.neonPrompts.get(1).contains("全球储能装机量是多少？"), fixture.neonPrompts.get(1));
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject revenue = factWhoseQuestionContains(view, "营收");
        assertEquals("L-1", revenue.getString("id"), revenue.toJSONString());
        assertTrue(revenue.getString("statement").contains("100") && revenue.getString("statement").contains("亿元"),
                revenue.toJSONString());
        assertEquals("G", factWhoseQuestionContains(view, "海外关税").getString("tier"));
        JSONObject shipped = factWhoseQuestionContains(view, "出货");
        assertEquals("L", shipped.getString("tier"), shipped.toJSONString());
        assertEquals("甲", shipped.getString("askedBy"));
        assertTrue(shipped.getString("statement").contains("23.7"), shipped.toJSONString());
        JSONObject storage = factWhoseQuestionContains(view, "储能");
        assertEquals("G", storage.getString("tier"), storage.toJSONString());
        assertEquals("甲", storage.getString("askedBy"));
        assertTrue(memberPrompt(fixture, "divergence:甲").contains("23.7"));
        assertFalse(memberPrompt(fixture, "divergence:乙").contains("23.7"));
    }

    @Test
    void aNeonOutagePausesTheMeetingAndResumeSearchesTheSameRoundWithoutPlanningAgain() {
        Fixture fixture = new Fixture();
        boolean[] down = {true};
        fixture.neon(prompt -> {
            if (down[0] && prompt.contains("出货")) throw new BatchFinderException("agy timed out after 3600s");
            return neonReply(prompt, Map.of("营收", "100|亿元|2025年", "出货", "23.7|%|2026年三季度"));
        });
        String agree = answer("A", "营收稳健", "L-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"最新季度出货同比增速是多少？\"]}", "{\"questions\":[]}")));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("Neon 搜索暂时不可用") && reason.getValue().contains("agy timed out"),
                reason.getValue());
        assertEquals(3, fixture.neonPrompts.size(), "the base once, 甲's round twice (one retry)");

        down[0] = false;
        fixture.room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
        fixture.service.run(meetingId, EPOCH);

        List<String> plans = fixture.memberPrompts.stream().filter(call -> call.startsWith("research_plan:甲|")).toList();
        assertEquals(2, plans.size(), "round 1 is searched again, not planned again: " + fixture.calls);
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject shipped = factWhoseQuestionContains(view, "出货");
        assertEquals("L", shipped.getString("tier"), shipped.toJSONString());
        assertEquals("甲", shipped.getString("askedBy"));
        assertTrue(view.getResult() != null);
    }

    @Test
    void withNeonSearchAMissingAgyPausesTheMeetingBeforeAnyModelIsAsked() {
        Fixture fixture = new Fixture();
        ReflectionTestUtils.setField(fixture.service, "neonResearchSearch", new NeonResearchSearch("neon", "agy",
                "/nonexistent/agy", "gemini-4-neon-xhigh", 60, "", 0, mock(SourceDocumentFetcher.class),
                mock(MeetingCallLogService.class)));

        fixture.service.run(meetingId, EPOCH);

        assertEquals(MeetingStatusEnum.PAUSED.getCode(), fixture.room.getStatus());
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(fixture.workflow).markReviewedEvidenceBlocked(eq(meetingId), reason.capture());
        assertTrue(reason.getValue().contains("/nonexistent/agy"), reason.getValue());
        assertTrue(fixture.calls.isEmpty(), fixture.calls.toString());
    }

    @Test
    void withNeonSearchAUserQuestionIsSearchedThroughNeon() {
        Fixture fixture = new Fixture();
        fixture.neon(prompt -> neonReply(prompt, Map.of("营收", "100|亿元|2025年", "出货", "23.7|%|2026年三季度")));
        String agree = answer("A", "营收稳健", "L-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.service.intervene(meetingId, intervention("SEARCH", "最新季度出货同比增速是多少？", null, null));

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, never()).search(anyString(), anyString(), anyString(), anyLong());
        assertTrue(fixture.neonPrompts.stream().anyMatch(p -> p.contains("最新季度出货同比增速是多少？")),
                fixture.neonPrompts.toString());
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject found = factWhoseQuestionContains(view, "最新季度出货同比增速");
        assertEquals("你", found.getString("askedBy"));
        assertEquals("L", found.getString("tier"));
        assertEquals("APPLIED", view.getInterventions().getJSONObject(0).getString("status"));
    }

    @Test
    void withNeonSearchTheEvidenceTopUpIsOneBatchWithinTheBudget() {
        Fixture fixture = new Fixture();
        fixture.neon(prompt -> neonReply(prompt, Map.of("营收", "100|亿元|2025年", "补证题1", "1|个|2026年")));
        fixture.card = FOUR_QUESTION_CARD;
        JSONArray citing = new JSONArray();
        for (int i = 1; i <= 4; i++) citing.add(answerItem("Q" + i, "A", "依据营收资料", "L-1"));
        JSONArray other = new JSONArray();
        for (int i = 1; i <= 4; i++) other.add(answerItem("Q" + i, "B", "依据营收资料", "L-1"));
        JSONObject a = new JSONObject();
        a.put("answers", citing);
        JSONObject b = new JSONObject();
        b.put("answers", other);
        fixture.answers("甲", a.toJSONString());
        fixture.answers("乙", b.toJSONString());
        fixture.answers("丙", a.toJSONString());
        StringBuilder classify = new StringBuilder("{\"disputes\":[");
        for (int i = 1; i <= 4; i++) {
            if (i > 1) classify.append(",");
            classify.append("{\"questionId\":\"Q").append(i).append("\",\"type\":\"FACT\",")
                    .append("\"crux\":\"若事实").append(i).append("成立，则选A；否则选B\",")
                    .append("\"evidenceQuestion\":\"补证题").append(i).append("\"}");
        }
        fixture.classifyReplies.add(classify.append("]}").toString());

        fixture.service.run(meetingId, EPOCH);

        verify(fixture.reviewed, never()).search(anyString(), anyString(), anyString(), anyLong());
        List<String> topUps = fixture.neonPrompts.stream().filter(p -> p.contains("补证题")).toList();
        assertEquals(1, topUps.size(), fixture.neonPrompts.toString());
        assertTrue(topUps.get(0).contains("补证题1") && topUps.get(0).contains("补证题3")
                && !topUps.get(0).contains("补证题4"), topUps.get(0));
        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        assertEquals(List.of("Q4"), view.getTopUp().getJSONArray("overBudget").toJavaList(String.class));
        JSONObject byQuestion = view.getTopUp().getJSONObject("byQuestion");
        assertTrue(byQuestion.getJSONArray("Q1").getString(0).startsWith("L-"), byQuestion.toJSONString());
        assertTrue(byQuestion.getJSONArray("Q2").getString(0).startsWith("G-"), byQuestion.toJSONString());
    }

    @Test
    void withNeonSearchAQuestionOnTheMeetingsOwnSeriesIsComputedByTheProgram() {
        Fixture fixture = new Fixture();
        fixture.neonWithPlan(prompt -> neonReply(prompt, Map.of("营收", "100|亿元|2025年")),
                new com.aimeeting.room.service.batchsearch.DailySeries(List.of("2026-12-03", "2026-12-04"),
                        Map.of("close", List.of(86.2, 83.75)), "09988日线（测试）", Map.of(),
                        com.aimeeting.room.service.batchsearch.BarFinality.market("hk")));
        String agree = answer("A", "营收稳健", "L-1", "A", "需求偏强", "L-1");
        fixture.answers("甲", agree);
        fixture.answers("乙", agree);
        fixture.answers("丙", agree);
        fixture.researchReplies.put("甲", new ArrayList<>(List.of(
                "{\"questions\":[\"09988 在 2026-12-04 的收盘价是多少港元？\"]}", "{\"questions\":[]}")));

        fixture.service.run(meetingId, EPOCH);

        RoundtableV2ViewVO view = controller.getRoundtableV2(meetingId).getData();
        JSONObject close = factWhoseQuestionContains(view, "收盘价");
        assertEquals("F", close.getString("tier"), close.toJSONString());
        assertEquals("程序取数计算", close.getString("method"), close.toJSONString());
        assertTrue(close.getString("statement").contains("83.75"), close.toJSONString());
        assertEquals("甲", close.getString("askedBy"));
        assertTrue(fixture.neonPrompts.stream().noneMatch(p -> p.contains("收盘价是多少港元")), fixture.neonPrompts.toString());
        assertTrue(fixture.calls.contains("evidence_search:路由") && fixture.calls.contains("evidence_search:复核"),
                fixture.calls.toString());
    }

    private static final java.util.regex.Pattern PLAN_ITEM = java.util.regex.Pattern.compile("\\[(Q\\d+)\\] ([^\\n]+)");

    /** Router stub: a question asking for a close gets a plan on the own series' close of 2026-12-04, others search. */
    private static String closePlans(String prompt) {
        StringBuilder sb = new StringBuilder("[");
        java.util.regex.Matcher m = PLAN_ITEM.matcher(prompt);
        while (m.find()) {
            if (sb.length() > 1) sb.append(',');
            sb.append(m.group(2).contains("收盘价")
                    ? "{\"id\":\"" + m.group(1) + "\",\"route\":\"data\",\"inputs\":{\"a\":{\"src\":\"series\",\"op\":\"close\","
                    + "\"date\":\"2026-12-04\"}},\"formula\":\"a\",\"unit\":\"港元\"}"
                    : "{\"id\":\"" + m.group(1) + "\",\"route\":\"search\",\"reason\":\"目录里没有\"}");
        }
        return sb.append(']').toString();
    }

    /** Reviewer stub agreeing with every recipe it is shown. */
    private static String agreeing(String prompt) {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher m = PLAN_ITEM.matcher(prompt);
        while (m.find()) ids.add(m.group(1));
        StringBuilder sb = new StringBuilder("[");
        for (String id : ids) {
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"id\":\"").append(id).append("\",\"verdict\":\"同意\",\"reason\":\"口径一致\"}");
        }
        return sb.append(']').toString();
    }

    private static final java.util.regex.Pattern NEON_BLOCK =java.util.regex.Pattern.compile("【问题 \\d+｜编号 ([^】]+)】\\n([^\\n]+)");

    /** Answers each block of a Neon batch prompt: a question containing a key gets "value|unit|period", others 查不到. */
    private static String neonReply(String prompt, Map<String, String> answers) {
        StringBuilder sb = new StringBuilder();
        java.util.regex.Matcher m = NEON_BLOCK.matcher(prompt);
        int n = 1;
        while (m.find()) {
            String found = null;
            for (Map.Entry<String, String> e : answers.entrySet()) {
                if (m.group(2).contains(e.getKey())) found = e.getValue();
            }
            sb.append("【问题 ").append(n++).append("｜编号 ").append(m.group(1)).append("】\n");
            if (found == null) {
                sb.append("数值：查不到，没有找到符合口径的来源\n\n");
                continue;
            }
            String[] parts = found.split("\\|");
            sb.append("数值：").append(parts[0]).append('\n').append("单位：").append(parts[1]).append('\n')
                    .append("数据对应的时期：").append(parts[2]).append('\n')
                    .append("来源网址：https://example.org/").append(m.group(1)).append('\n')
                    .append("来源发布日期：2026-11-30\n").append("原文引用：").append(parts[0]).append(parts[1]).append("\n\n");
        }
        return sb.toString();
    }

    private final class Fixture {
        private final AiMeetingRoom room = new AiMeetingRoom();
        private final AiMeetingRoomMapper rooms = mock(AiMeetingRoomMapper.class);
        private final AiMeetingMemberMapper members = mock(AiMeetingMemberMapper.class);
        private final MeetingOrchestratorService orchestrator = mock(MeetingOrchestratorService.class);
        private final MeetingReviewedEvidenceService reviewed = mock(MeetingReviewedEvidenceService.class);
        private final MeetingReviewedFinalizationWriter writer = mock(MeetingReviewedFinalizationWriter.class);
        private final MeetingWorkflowService workflow = mock(MeetingWorkflowService.class);
        private final EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        private final List<String> moderatorReplies = new ArrayList<>();
        private String card = CARD;
        private final Map<String, List<String>> memberReplies = new HashMap<>();
        private final Map<String, List<String>> finalReplies = new HashMap<>();
        private final Map<String, List<String>> crossExamReplies = new HashMap<>();
        private final List<String> calls = new ArrayList<>();
        private final List<String> classifyReplies = new ArrayList<>();
        private final List<String> moderatorPrompts = new ArrayList<>();
        private final List<String> soloReplies = new ArrayList<>();
        private final Map<String, List<String>> researchReplies = new HashMap<>();
        private final List<String> matchReplies = new ArrayList<>();
        /** "stage:name|prompt" for every member call. */
        private final List<String> memberPrompts = new ArrayList<>();
        private final List<String> soloPrompts = new ArrayList<>();
        /** "stage:name" entries whose model call fails as if the provider were down. */
        private final java.util.Set<String> down = new java.util.HashSet<>();
        /** "stage:name" to the failure kinds its calls hit, in order, before the model answers. */
        private final Map<String, java.util.ArrayDeque<String>> failures = new HashMap<>();
        private final CodexSourceVerifier verifier = mock(CodexSourceVerifier.class);
        /** Source-check verdicts by fact id; a fact without one gets an unavailable check. */
        private final Map<String, JSONObject> sourceChecks = new HashMap<>();
        private final List<String> checkedFactIds = new ArrayList<>();
        private final Map<String, JSONObject> rechecks = new HashMap<>();
        private final List<String> recheckedFactIds = new ArrayList<>();
        private final List<String> recheckAppeals = new ArrayList<>();
        private final Map<String, List<String>> appealReplies = new HashMap<>();
        /** Runs once, during the first source check. */
        private Runnable onCheck;
        private final RoundtableV2Service service = new RoundtableV2Service();
        private final Map<String, List<String>> informedReplies = new HashMap<>();
        /** A second meeting on the same mocks, used as a review of the first. */
        private final AiMeetingRoom child = new AiMeetingRoom();

        private Fixture() {
            room.setId(meetingId);
            room.setTitle("宁德时代未来三个月走势");
            room.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
            room.setRunEpoch(EPOCH);
            room.setCurrentRound(0);
            when(rooms.selectById(meetingId)).thenReturn(room);
            when(rooms.updateStatusIfCurrentAndEpoch(eq(meetingId), anyInt(), eq(EPOCH), anyInt()))
                    .thenAnswer(invocation -> {
                        room.setStatus(invocation.getArgument(3));
                        return 1;
                    });
            List<AiMeetingMember> seats = new ArrayList<>();
            long id = 21L;
            for (String name : List.of("甲", "乙", "丙")) {
                AiMeetingMember member = new AiMeetingMember();
                member.setId(id++);
                member.setMeetingId(meetingId);
                member.setMemberName(name);
                member.setModelType("deepseek-chat");
                member.setPersona(name + "的分析视角");
                seats.add(member);
            }
            when(members.selectByMeetingId(meetingId)).thenReturn(seats);
            when(reviewed.isEnabled()).thenReturn(true);
            when(reviewed.search(anyString(), anyString(), anyString(), anyLong())).thenAnswer(invocation -> {
                String question = invocation.getArgument(1);
                if (question.contains("营收")) {
                    return crossChecked(invocation.getArgument(0), question, invocation.getArgument(2),
                            "2025年营收：100亿元");
                }
                if (question.contains("出货")) {
                    return crossChecked(invocation.getArgument(0), question, invocation.getArgument(2),
                            "最新季度出货同比增长20%");
                }
                if (question.contains("订单")) {
                    return provisional(invocation.getArgument(0), question, invocation.getArgument(2),
                            "待核验的订单规模80亿");
                }
                throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_REVIEW_UNVERIFIED");
            });
            when(orchestrator.resolveMeetingModelType(meetingId)).thenReturn("deepseek-chat");
            when(orchestrator.callModelStrict(anyString(), anyString(), anyString(), nullable(Integer.class)))
                    .thenAnswer(invocation -> {
                        String system = invocation.getArgument(1);
                        MeetingCallContext.Frame frame = MeetingCallContext.current();
                        String stage = frame == null ? "none" : frame.stage.replace("_rewrite", "");
                        if (system.contains("主持人")) {
                            calls.add(stage + ":主持人");
                            moderatorPrompts.add(invocation.getArgument(2));
                            if (MeetingCallContext.CLASSIFY.equals(stage)) {
                                return classifyReplies.isEmpty() ? DEFAULT_CLASSIFY
                                        : classifyReplies.size() > 1 ? classifyReplies.remove(0) : classifyReplies.get(0);
                            }
                            return moderatorReplies.isEmpty() ? card : moderatorReplies.remove(0);
                        }
                        if (system.contains("资料管理员")) {
                            calls.add(stage + ":管理员");
                            return matchReplies.isEmpty() ? "{\"matches\":[]}"
                                    : matchReplies.size() > 1 ? matchReplies.remove(0) : matchReplies.get(0);
                        }
                        if (system.contains("取数路由")) {
                            calls.add(stage + ":路由");
                            return closePlans(invocation.getArgument(2));
                        }
                        if (system.contains("取数复核")) {
                            calls.add(stage + ":复核");
                            return agreeing(invocation.getArgument(2));
                        }
                        if (system.contains("综合分析师")) {
                            calls.add(stage + ":单人");
                            soloPrompts.add(invocation.getArgument(2));
                            if (down.contains(stage + ":单人")) {
                                throw new IllegalStateException("meeting_selected_model_unavailable");
                            }
                            return next(soloReplies);
                        }
                        String name = memberIn(system);
                        calls.add(stage + ":" + name);
                        memberPrompts.add(stage + ":" + name + "|" + invocation.getArgument(2));
                        if (down.contains(stage + ":" + name)) {
                            throw new IllegalStateException("meeting_selected_model_unavailable");
                        }
                        java.util.ArrayDeque<String> failing = failures.get(stage + ":" + name);
                        if (failing != null && !failing.isEmpty()) {
                            throw new ModelCallFailed(failing.poll(), "测试注入的失败");
                        }
                        switch (stage) {
                            case MeetingCallContext.RESEARCH_PLAN:
                                List<String> research = researchReplies.get(name);
                                return research == null ? "{\"questions\":[]}" : next(research);
                            case MeetingCallContext.DIVERGENCE:
                                return next(memberReplies.get(name));
                            case MeetingCallContext.REESTIMATE:
                                List<String> finals = finalReplies.get(name);
                                return finals != null ? next(finals) : last(memberReplies.get(name));
                            case MeetingCallContext.REVIEW_INFORMED:
                                List<String> informed = informedReplies.get(name);
                                return informed != null ? next(informed) : last(memberReplies.get(name));
                            case MeetingCallContext.CROSS_EXAM:
                                List<String> exam = crossExamReplies.get(name);
                                return exam != null ? next(exam) : name + "：请说明你的判断依据哪条事实。";
                            case MeetingCallContext.SOURCE_APPEAL:
                                List<String> appeal = appealReplies.get(name);
                                return appeal != null ? next(appeal) : "{\"appeals\":[]}";
                            case MeetingCallContext.HUMAN_REPLY:
                                return name + "：我的判断依据是订单数据，维持原判。";
                            case MeetingCallContext.RED_TEAM:
                                return "若下一季度需求转弱，这条结论最可能失效。";
                            default:
                                throw new IllegalStateException("unexpected model call: " + stage + " " + system);
                        }
                    });
            ReflectionTestUtils.setField(service, "roomMapper", rooms);
            ReflectionTestUtils.setField(service, "memberMapper", members);
            ReflectionTestUtils.setField(service, "orchestrator", orchestrator);
            ReflectionTestUtils.setField(service, "reviewedEvidenceService", reviewed);
            ReflectionTestUtils.setField(service, "reviewedSearchLedgerService", ledger);
            ReflectionTestUtils.setField(service, "recordMapper", records);
            ReflectionTestUtils.setField(service, "reviewedFinalizationWriter", writer);
            ReflectionTestUtils.setField(service, "workflowService", workflow);
            ReflectionTestUtils.setField(service, "aiModelProperties", new AiModelProperties());
            ReflectionTestUtils.setField(service, "domains", List.of(new StockMeetingDomain(eastmoney)));
            ReflectionTestUtils.setField(service, "evidenceRetryWaitsMs", new long[]{0, 0, 0});
            ReflectionTestUtils.setField(service, "modelRetryWaitMs", 0L);
        }

        /** Every batch prompt sent to Neon, in order. */
        private final List<String> neonPrompts = new ArrayList<>();

        /** Research through Neon batch search with this finder, no page check (no judge model). */
        private void neon(BatchFinder finder) {
            NeonResearchSearch search = new NeonResearchSearch(new NeonResearchSearch.Settings("neon", "agy",
                    "/nonexistent/agy", "gemini-4-neon-xhigh", Duration.ofMinutes(60), "", Duration.ZERO),
                    prompt -> {
                        neonPrompts.add(prompt);
                        return finder.run(prompt);
                    }, url -> null, mock(MeetingCallLogService.class));
            ReflectionTestUtils.setField(service, "neonResearchSearch", search);
        }

        /** Neon research with the plan path: a router and a reviewer model, and a domain giving this own series. */
        private void neonWithPlan(BatchFinder finder, com.aimeeting.room.service.batchsearch.DailySeries series) {
            NeonResearchSearch search = new NeonResearchSearch(new NeonResearchSearch.Settings("neon", "agy",
                    "/nonexistent/agy", "gemini-4-neon-xhigh", Duration.ofMinutes(60), "", Duration.ZERO,
                    "router-model", "reviewer-model"),
                    prompt -> {
                        neonPrompts.add(prompt);
                        return finder.run(prompt);
                    }, url -> null, mock(com.aimeeting.room.service.batchsearch.OfficialSeriesSource.class), null,
                    mock(MeetingCallLogService.class));
            ReflectionTestUtils.setField(service, "neonResearchSearch", search);
            MeetingDomain own = mock(MeetingDomain.class);
            when(own.appliesTo(any())).thenReturn(true);
            when(own.evidence(any())).thenReturn(new MeetingDomain.DomainEvidence(List.of(), null));
            when(own.planSeries(any())).thenReturn(() -> series);
            ReflectionTestUtils.setField(service, "domains", List.of(own));
        }

        private void checkSources() {
            when(verifier.check(anyString(), any(JSONObject.class))).thenAnswer(invocation -> {
                String id = ((JSONObject) invocation.getArgument(1)).getString("id");
                checkedFactIds.add(id);
                if (onCheck != null) {
                    Runnable once = onCheck;
                    onCheck = null;
                    once.run();
                }
                JSONObject verdict = sourceChecks.get(id);
                if (verdict != null) return verdict;
                JSONObject unavailable = new JSONObject(true);
                unavailable.put("factId", id);
                unavailable.put("status", CodexSourceVerifier.UNAVAILABLE);
                unavailable.put("reason", "CODEX_HTTP_500");
                return unavailable;
            });
            when(verifier.recheck(anyString(), any(JSONObject.class), any(JSONObject.class), anyString())).thenAnswer(invocation -> {
                String id = ((JSONObject) invocation.getArgument(1)).getString("id");
                recheckedFactIds.add(id);
                recheckAppeals.add(invocation.getArgument(3));
                JSONObject verdict = rechecks.get(id);
                return verdict != null ? verdict : JSON.parseObject(((JSONObject) invocation.getArgument(2)).toJSONString());
            });
            ReflectionTestUtils.setField(service, "sourceVerifier", verifier);
        }

        private void recheck(String factId, String status, String statement) {
            JSONObject verdict = new JSONObject(true);
            verdict.put("factId", factId);
            verdict.put("status", status);
            verdict.put("statement", statement);
            verdict.put("quote", statement);
            verdict.put("sourceUrl", "https://example.org/direct");
            verdict.put("publishedAt", "2026-10-01");
            verdict.put("explanation", "复核用的原文");
            rechecks.put(factId, verdict);
        }

        private void sourceCheck(String factId, String status, String statement, String quote) {
            JSONObject verdict = new JSONObject(true);
            verdict.put("factId", factId);
            verdict.put("status", status);
            if (statement != null) {
                verdict.put("statement", statement);
                verdict.put("quote", quote);
                verdict.put("sourceUrl", "https://example.org/original");
                verdict.put("publishedAt", "2026-09-30");
            } else {
                verdict.put("reason", "SOURCE_NOT_FOUND");
            }
            sourceChecks.put(factId, verdict);
        }

        private void answers(String memberName, String... replies) {
            memberReplies.put(memberName, new ArrayList<>(List.of(replies)));
        }

        private void informed(String memberName, String... replies) {
            informedReplies.put(memberName, new ArrayList<>(List.of(replies)));
        }

        /** Registers a second running meeting with the same three member names (ids 31–33). */
        private void addChildMeeting(long childId) {
            child.setId(childId);
            child.setTitle("宁德时代未来三个月走势（复议）");
            child.setStatus(MeetingStatusEnum.IN_PROGRESS.getCode());
            child.setRunEpoch(EPOCH);
            child.setCurrentRound(0);
            when(rooms.selectById(childId)).thenReturn(child);
            when(rooms.updateStatusIfCurrentAndEpoch(eq(childId), anyInt(), eq(EPOCH), anyInt()))
                    .thenAnswer(invocation -> {
                        child.setStatus(invocation.getArgument(3));
                        return 1;
                    });
            List<AiMeetingMember> seats = new ArrayList<>();
            long id = 31L;
            for (String name : List.of("甲", "乙", "丙")) {
                AiMeetingMember member = new AiMeetingMember();
                member.setId(id++);
                member.setMeetingId(childId);
                member.setMemberName(name);
                member.setModelType("deepseek-chat");
                member.setPersona(name + "的分析视角");
                seats.add(member);
            }
            when(members.selectByMeetingId(childId)).thenReturn(seats);
            when(orchestrator.resolveMeetingModelType(childId)).thenReturn("deepseek-chat");
        }

        private void finalAnswers(String memberName, String... replies) {
            finalReplies.put(memberName, new ArrayList<>(List.of(replies)));
        }

        private void crossExam(String memberName, String... replies) {
            crossExamReplies.put(memberName, new ArrayList<>(List.of(replies)));
        }

        private String memberIn(String system) {
            for (String name : List.of("甲", "乙", "丙")) {
                if (system.contains("「" + name + "」")) return name;
            }
            throw new IllegalStateException("unknown speaker: " + system);
        }

        private String next(List<String> replies) {
            return replies.size() > 1 ? replies.remove(0) : replies.get(0);
        }

        private String last(List<String> replies) {
            return replies.get(replies.size() - 1);
        }
    }

    private static MeetingReviewedEvidenceService.ReviewedEvidence crossChecked(
            String requestId, String question, String asOf, String statement) {
        JSONObject packet = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"status\":\"CROSS_CHECKED\",\"audit\":{\"reviewCalls\":1,\"trail\":["
                + "{\"phase\":\"search\",\"status\":\"FOUND\",\"searchCount\":1,"
                + "\"ids\":[\"fact\"],\"links\":[\"https://example.org/source\"]},"
                + "{\"phase\":\"review\",\"id\":\"fact\",\"verdict\":\"PASS\","
                + "\"reviewerVerdict\":\"PASS\",\"searchCount\":1,"
                + "\"links\":[\"https://example.org/review\"]}]},"
                + "\"claims\":[{\"id\":\"fact\","
                + "\"sourceUrls\":[\"https://example.org/source\"],"
                + "\"reviewLinks\":[\"https://example.org/review\"],"
                + "\"reviewMethod\":\"TWO_ISOLATED_DEEPSEEK_SEARCHES\"}]}");
        packet.getJSONArray("claims").getJSONObject(0).put("statement", statement);
        packet.put("requestId", requestId);
        packet.put("question", question);
        packet.put("asOf", asOf);
        return MeetingReviewedEvidenceService.acceptPacket(packet, requestId, question);
    }

    private static MeetingReviewedEvidenceService.ReviewedEvidence provisional(
            String requestId, String question, String asOf, String statement) {
        JSONObject packet = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"status\":\"UNVERIFIED\",\"claims\":[],"
                + "\"provisionalClaims\":[{\"id\":\"candidate\","
                + "\"sourceUrls\":[\"https://example.org/candidate\"],"
                + "\"reviewVerdict\":\"UNKNOWN\",\"confidenceBand\":\"LOW\","
                + "\"confidenceScore\":0.25,"
                + "\"confidenceBasis\":\"UNCALIBRATED_POLICY_SCORE\","
                + "\"limitation\":\"缺少独立来源\"}],"
                + "\"audit\":{\"searchCalls\":1,\"reviewCalls\":1,\"trail\":["
                + "{\"phase\":\"search\",\"status\":\"FOUND\",\"searchCount\":1,"
                + "\"ids\":[\"candidate\"],\"links\":[\"https://example.org/candidate\"]},"
                + "{\"phase\":\"review\",\"id\":\"candidate\",\"verdict\":\"UNKNOWN\","
                + "\"reviewerVerdict\":\"UNKNOWN\",\"searchCount\":1}]}}");
        packet.getJSONArray("provisionalClaims").getJSONObject(0).put("statement", statement);
        packet.put("requestId", requestId);
        packet.put("question", question);
        packet.put("asOf", asOf);
        return MeetingReviewedEvidenceService.acceptPacket(packet, requestId, question);
    }

    /** An API search packet with a company figure both models checked, held as a lead while company figures are on trial. */
    private static MeetingReviewedEvidenceService.ReviewedEvidence apiHeld(
            String requestId, String question, String asOf, String statement) {
        JSONObject packet = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"status\":\"UNVERIFIED\",\"claims\":[],"
                + "\"audit\":{\"method\":\"API_TWO_MODEL_SOURCE_QUOTES\",\"searchCalls\":2,\"fetchCalls\":4},"
                + "\"provisionalClaims\":[{\"id\":\"C1\",\"reviewMethod\":\"TWO_MODEL_HELD\",\"agreement\":\"SHARED_PAGE_REVIEWED\","
                + "\"sourceUrls\":[\"https://example.org/a\"],\"reviewLinks\":[\"https://example.org/b\"],"
                + "\"quotes\":[{\"side\":\"A\",\"url\":\"https://example.org/a\",\"text\":\"订单约80亿元\"},"
                + "{\"side\":\"B\",\"url\":\"https://example.org/b\",\"text\":\"在手订单80亿元\"}],"
                + "\"reviewVerdict\":\"UNKNOWN\",\"confidenceBand\":\"LOW\",\"confidenceScore\":0.5,"
                + "\"confidenceBasis\":\"UNCALIBRATED_POLICY_SCORE\",\"limitation\":\"公司和行业类数据在验证期，先作线索\"}]}");
        packet.getJSONArray("provisionalClaims").getJSONObject(0).put("statement", statement);
        packet.put("requestId", requestId);
        packet.put("question", question);
        packet.put("asOf", asOf);
        return MeetingReviewedEvidenceService.acceptPacket(packet, requestId, question);
    }

    /** An API search packet where only one model's quote checked out against the original page. */
    private static MeetingReviewedEvidenceService.ReviewedEvidence apiLead(
            String requestId, String question, String asOf, String statement) {
        JSONObject packet = JSON.parseObject("{\"schemaVersion\":\"general.evidence-search.v1\","
                + "\"status\":\"UNVERIFIED\",\"claims\":[],"
                + "\"audit\":{\"method\":\"API_TWO_MODEL_SOURCE_QUOTES\",\"searchCalls\":2,\"fetchCalls\":4},"
                + "\"provisionalClaims\":[{\"id\":\"L1\",\"reviewMethod\":\"SINGLE_MODEL_SOURCE_QUOTES\","
                + "\"sourceUrls\":[\"https://example.org/one-model\"],"
                + "\"quotes\":[{\"side\":\"B\",\"url\":\"https://example.org/one-model\",\"text\":\"订单约80亿元\"}],"
                + "\"reviewVerdict\":\"UNKNOWN\",\"confidenceBand\":\"LOW\",\"confidenceScore\":0.25,"
                + "\"confidenceBasis\":\"UNCALIBRATED_POLICY_SCORE\",\"limitation\":\"只有一个模型从原文核实\"}]}");
        packet.getJSONArray("provisionalClaims").getJSONObject(0).put("statement", statement);
        packet.put("requestId", requestId);
        packet.put("question", question);
        packet.put("asOf", asOf);
        return MeetingReviewedEvidenceService.acceptPacket(packet, requestId, question);
    }
}
