package com.aimeeting.room.service;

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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "ai.scheduling.enabled=false")
@ActiveProfiles("smoketest")
@Transactional
class RoundtableV2ResearchCheckpointViewTest {
    private static final String SHARED_FACTS = "[{\"id\":\"F-1\",\"tier\":\"F\",\"statement\":\"营收100亿元，其中海外收入40亿元\"},"
            + "{\"id\":\"F-2\",\"tier\":\"F\",\"statement\":\"订单80亿元，其中海外订单30亿元\"}]";
    private static final String OWN_FACT = "{\"id\":\"F-3\",\"tier\":\"F\","
            + "\"question\":\"最新季度出货同比增速是多少？\",\"statement\":\"最新季度出货同比增长20%\","
            + "\"source\":\"公司季度公告\",\"askedBy\":\"甲\"}";
    private static final String NEWER_FACT = "{\"id\":\"F-4\",\"tier\":\"F\","
            + "\"question\":\"海外订单规模是多少？\",\"statement\":\"最新海外订单35亿元\","
            + "\"source\":\"公司订单公告\",\"askedBy\":\"甲\"}";
    private static final String FINISHED_ROUND = "{\"round\":1,\"questions\":["
            + "{\"question\":\"最新营收是多少？\",\"reused\":[\"F-1\"]},"
            + "{\"question\":\"最新订单规模是多少？\",\"reused\":[\"F-2\"]}]}";
    private static final String DONE_LINE = "{\"question\":\"最新季度出货同比增速是多少？\",\"searched\":[\"F-3\"]}";
    private static final String REMAINING_LINES = "{\"question\":\"海外收入是多少？\",\"reused\":[\"F-1\"]},"
            + "{\"question\":\"海外订单规模是多少？\",\"reused\":[\"F-2\"]}";

    @Autowired private RoundtableV2Service service;
    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingMemberMapper members;
    @Autowired private AiMeetingV2RecordMapper records;

    private Long meetingId;
    private AiMeetingMember member;

    @BeforeEach
    void insertPausedMeetingAndMember() {
        AiMeetingRoom room = new AiMeetingRoom();
        room.setTitle("暂停会议的取证进度");
        room.setCreatorId(1L);
        room.setStatus(MeetingStatusEnum.PAUSED.getCode());
        room.setMaxRounds(3);
        room.setCurrentRound(1);
        rooms.insert(room);
        meetingId = room.getId();

        member = new AiMeetingMember();
        member.setMeetingId(meetingId);
        member.setMemberName("甲");
        member.setModelType("deepseek-chat");
        member.setPersona("根据公告核查事实");
        member.setRole(0);
        member.setTotalScore(0);
        members.insert(member);

        assertFalse(liveResearch().containsKey(meetingId), "a fresh meeting has no in-memory snapshot");
        store("FACT_BASE", 0L, SHARED_FACTS);
    }

    @AfterEach
    void removeLiveSnapshot() {
        if (meetingId != null) liveResearch().remove(meetingId);
    }

    @Test
    void pausedResearchIsRestoredFromCheckpointWithoutLiveSnapshot() {
        store("RESEARCH_PROGRESS", member.getId(), checkpoint().toJSONString());

        RoundtableV2ViewVO view = service.view(meetingId);

        JSONObject research = onlyResearch(view);
        assertEquals(Set.of("memberId", "memberName", "rounds", "facts", "visibleFactIds", "inProgress"),
                research.keySet());
        assertEquals(member.getId(), research.getLong("memberId"));
        assertEquals("甲", research.getString("memberName"));
        assertEquals(Boolean.TRUE, research.getBoolean("inProgress"));
        assertEquals(List.of("F-1", "F-2", "F-3"), research.getJSONArray("visibleFactIds").toJavaList(String.class));
        JSONArray rounds = research.getJSONArray("rounds");
        assertEquals(2, rounds.size(), "the finished round and the planned round in flight are both visible");
        assertEquals(JSON.parseObject(FINISHED_ROUND), rounds.getJSONObject(0));
        JSONObject current = rounds.getJSONObject(1);
        assertEquals(2, current.getIntValue("round"));
        assertEquals(JSON.parseArray("[" + DONE_LINE + "]"), current.getJSONArray("questions"));
        assertEquals(JSON.parseArray("[\"海外收入是多少？\",\"海外订单规模是多少？\"]"), current.getJSONArray("pending"));
        assertEquals(JSON.parseArray("[" + OWN_FACT + "]"), research.getJSONArray("facts"));
        assertEquals(factsIncluding(OWN_FACT), view.getFacts(), "checkpoint facts also appear in the shared view");
    }

    @Test
    void checkpointWithEveryPlannedQuestionDoneHasAnEmptyPendingArray() {
        JSONObject progress = checkpoint();
        progress.getJSONArray("lines").addAll(JSON.parseArray("[" + REMAINING_LINES + "]"));
        store("RESEARCH_PROGRESS", member.getId(), progress.toJSONString());

        JSONObject research = onlyResearch(service.view(meetingId));

        assertTrue(research.getBooleanValue("inProgress"), "only a RESEARCH record marks research as finished");
        JSONArray rounds = research.getJSONArray("rounds");
        assertEquals(2, rounds.size());
        assertEquals(JSON.parseObject(FINISHED_ROUND), rounds.getJSONObject(0));
        JSONObject current = rounds.getJSONObject(1);
        assertEquals(2, current.getIntValue("round"));
        assertEquals(JSON.parseArray("[" + DONE_LINE + "," + REMAINING_LINES + "]"), current.getJSONArray("questions"));
        assertEquals(new JSONArray(), current.getJSONArray("pending"), "pending is an empty array, not absent or null");
    }

    @Test
    void checkpointWithoutARoundPlanDoesNotInventAnInFlightRound() {
        JSONObject progress = checkpoint();
        progress.getJSONArray("rounds").add(JSON.parseObject("{\"round\":2,\"questions\":["
                + DONE_LINE + "," + REMAINING_LINES + "]}"));
        progress.put("round", 3);
        progress.put("questions", null);
        progress.put("toMatch", null);
        progress.remove("matched");
        progress.put("lines", new JSONArray());
        store("RESEARCH_PROGRESS", member.getId(), progress.toJSONString());

        RoundtableV2ViewVO view = service.view(meetingId);

        JSONObject research = onlyResearch(view);
        assertTrue(research.getBooleanValue("inProgress"));
        assertEquals(progress.getJSONArray("rounds"), research.getJSONArray("rounds"),
                "without a plan, only the two finished rounds are shown");
        assertEquals(JSON.parseArray("[" + OWN_FACT + "]"), research.getJSONArray("facts"));
        assertEquals(factsIncluding(OWN_FACT), view.getFacts());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void finishedResearchWinsOverStaleCheckpointWithoutDuplicates(boolean checkpointFirst) {
        JSONObject finished = newerResearch();
        if (checkpointFirst) store("RESEARCH_PROGRESS", member.getId(), checkpoint().toJSONString());
        store("RESEARCH", member.getId(), finished.toJSONString());
        if (!checkpointFirst) store("RESEARCH_PROGRESS", member.getId(), checkpoint().toJSONString());

        RoundtableV2ViewVO view = service.view(meetingId);

        assertEquals(finished, onlyResearch(view), "the finished record wins regardless of insertion order");
        assertFalse(view.getResearch().getJSONObject(0).getBooleanValue("inProgress"));
        assertEquals(factsIncluding(OWN_FACT, NEWER_FACT), view.getFacts(), "stale checkpoint facts are not appended again");
    }

    @Test
    void liveResearchWinsOverOlderCheckpointWithoutDuplicates() {
        store("RESEARCH_PROGRESS", member.getId(), checkpoint().toJSONString());
        JSONObject snapshot = newerResearch();
        snapshot.put("inProgress", true);
        JSONObject expected = JSON.parseObject(snapshot.toJSONString());
        liveResearch().computeIfAbsent(meetingId, id -> new ConcurrentHashMap<>()).put(member.getId(), snapshot);

        RoundtableV2ViewVO view = service.view(meetingId);

        assertEquals(expected, onlyResearch(view), "the live snapshot includes questions and facts newer than the checkpoint");
        assertEquals(factsIncluding(OWN_FACT, NEWER_FACT), view.getFacts(), "facts come from the winning snapshot only");
    }

    private JSONObject checkpoint() {
        // ResearchProgress.toJson stores member identity in the row, not in this payload.
        return JSON.parseObject("{\"round\":2,\"rounds\":[" + FINISHED_ROUND + "],"
                + "\"own\":[" + OWN_FACT + "],\"visible\":[\"F-1\",\"F-2\",\"F-3\"],"
                + "\"asked\":[\"最新营收是多少？\",\"最新订单规模是多少？\",\"最新季度出货同比增速是多少？\","
                + "\"海外收入是多少？\",\"海外订单规模是多少？\"],\"leads\":{},\"next\":[3,0,0],"
                + "\"questions\":[\"最新季度出货同比增速是多少？\",\"海外收入是多少？\",\"海外订单规模是多少？\"],"
                + "\"toMatch\":[\"最新季度出货同比增速是多少？\",\"海外收入是多少？\",\"海外订单规模是多少？\"],"
                + "\"matched\":{\"2\":[\"F-1\"],\"3\":[\"F-2\"]},\"lines\":[" + DONE_LINE + "]}");
    }

    private JSONObject newerResearch() {
        JSONObject research = new JSONObject(true);
        research.put("memberId", member.getId());
        research.put("memberName", member.getMemberName());
        research.put("rounds", JSON.parseArray("[" + FINISHED_ROUND + ","
                + "{\"round\":2,\"questions\":[" + DONE_LINE + "," + REMAINING_LINES + "]},"
                + "{\"round\":3,\"questions\":[{\"question\":\"海外订单规模是多少？\",\"searched\":[\"F-4\"]}]}]"));
        research.put("facts", JSON.parseArray("[" + OWN_FACT + "," + NEWER_FACT + "]"));
        research.put("visibleFactIds", JSON.parseArray("[\"F-1\",\"F-2\",\"F-3\",\"F-4\"]"));
        return JSON.parseObject(research.toJSONString());
    }

    private JSONObject onlyResearch(RoundtableV2ViewVO view) {
        assertEquals(1, view.getResearch().size(),
                "the paused member must appear exactly once even when only its checkpoint survives");
        return view.getResearch().getJSONObject(0);
    }

    private static JSONArray factsIncluding(String... own) {
        JSONArray facts = JSON.parseArray(SHARED_FACTS);
        for (String fact : own) facts.add(JSON.parseObject(fact));
        return facts;
    }

    private void store(String kind, Long memberId, String payload) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(kind);
        record.setMemberId(memberId);
        record.setPayload(payload);
        record.setRunEpoch(0L);
        records.insert(record);
    }

    @SuppressWarnings("unchecked")
    private Map<Long, Map<Long, JSONObject>> liveResearch() {
        Object live = ReflectionTestUtils.getField(service, "liveResearch");
        assertNotNull(live);
        return (Map<Long, Map<Long, JSONObject>>) live;
    }
}
