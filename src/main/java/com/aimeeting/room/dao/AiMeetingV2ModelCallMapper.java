package com.aimeeting.room.dao;

import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface AiMeetingV2ModelCallMapper {
    Long lockMeeting(@Param("meetingId") Long meetingId);

    Long nextSequence(@Param("meetingId") Long meetingId);

    long countPeerCalls(@Param("meetingId") Long meetingId);

    int insert(AiMeetingV2ModelCall call);

    int complete(AiMeetingV2ModelCall call);

    List<AiMeetingV2ModelCall> selectCalls(@Param("meetingId") Long meetingId,
                                         @Param("memberId") Long memberId, @Param("stage") String stage);

    int deleteByMeetingId(@Param("meetingId") Long meetingId);
}
