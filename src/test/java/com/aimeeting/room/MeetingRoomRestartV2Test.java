package com.aimeeting.room;

import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.entity.AiMeetingRoom;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.aimeeting.room.service.MeetingRoomService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Restarting a roundtable v2 meeting runs it again from the issue card; only a review's own input survives. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "AI_MEETING_REVIEWED_SEARCH_ENABLED=true")
@ActiveProfiles("smoketest")
class MeetingRoomRestartV2Test {
    @Autowired private AiMeetingRoomMapper rooms;
    @Autowired private AiMeetingV2RecordMapper records;
    @Autowired private MeetingRoomService roomService;

    private void record(Long meetingId, String kind) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(kind);
        record.setMemberId(0L);
        record.setPayload("{}");
        records.insert(record);
    }

    @Test
    void aRestartClearsTheIssueCardFactsAndAnswersButKeepsAReviewsInput() {
        AiMeetingRoom room = new AiMeetingRoom();
        room.setTitle("v2 restart");
        room.setCreatorId(1L);
        room.setStatus(MeetingStatusEnum.PAUSED.getCode());
        room.setMaxRounds(1);
        room.setCurrentRound(1);
        rooms.insert(room);
        try {
            record(room.getId(), "ISSUE_CARD");
            record(room.getId(), "FACT_BASE");
            record(room.getId(), "LEDGER_MARK_abc");
            record(room.getId(), "REVIEW_SOURCE");

            roomService.restartMeeting(room.getId());

            List<String> left = records.selectByMeetingId(room.getId()).stream()
                    .map(AiMeetingV2Record::getKind).collect(Collectors.toList());
            assertEquals(List.of("REVIEW_SOURCE"), left);
        } finally {
            records.deleteByMeetingId(room.getId());
            rooms.deleteById(room.getId());
        }
    }
}
