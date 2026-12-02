package com.aimeeting.room.entity;

import lombok.Data;

import java.util.Date;

/** One provider attempt, with unmodified input and output, independent of stage checkpoints. */
@Data
public class AiMeetingV2ModelCall {
    private Long id;
    private Long meetingId;
    private Long runEpoch;
    private Long sequenceNumber;
    private String stage;
    private Long memberId;
    private String model;
    private String systemText;
    private String promptText;
    private String rawReply;
    private String status;
    private String errorMessage;
    private Long durationMs;
    private Integer attempt;
    private Long parentCallId;
    private Date gmtCreate;
}
