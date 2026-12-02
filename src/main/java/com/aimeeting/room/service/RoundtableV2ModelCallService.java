package com.aimeeting.room.service;

import com.aimeeting.room.config.RoundtableV2ModelCallSchemaInitializer;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2ModelCallMapper;
import com.aimeeting.room.entity.AiMeetingRoom;
import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/** Durable attempt history; model I/O never holds the sequence allocation transaction open. */
@Service
public class RoundtableV2ModelCallService {
    private final AiMeetingV2ModelCallMapper mapper;
    private final AiMeetingRoomMapper rooms;
    private final RoundtableV2ModelCallSchemaInitializer schema;
    private final TransactionTemplate transaction;
    private final ThreadLocal<Run> current = new ThreadLocal<>();
    @Value("${ai.meeting.crux.max-peer-calls:60}")
    private int maxPeerCalls = 60;

    public RoundtableV2ModelCallService(AiMeetingV2ModelCallMapper mapper, AiMeetingRoomMapper rooms,
                                       RoundtableV2ModelCallSchemaInitializer schema, PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.rooms = rooms;
        this.schema = schema;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public MeetingCallContext.Scope enter(Long meetingId, Long epoch) {
        Run previous = current.get();
        if (epoch == null) {
            AiMeetingRoom room = rooms.selectById(meetingId);
            epoch = room == null || room.getRunEpoch() == null ? 0L : room.getRunEpoch();
        }
        current.set(new Run(meetingId, epoch));
        return () -> {
            if (previous == null) current.remove();
            else current.set(previous);
        };
    }

    /** Continuation is explicit: a new round or a source reader starts its own attempt chain. */
    public String call(String model, String system, String prompt, boolean continuation, Supplier<String> request) {
        return call(model, system, prompt, continuation, request, Function.identity());
    }

    public <T> T call(String model, String system, String prompt, boolean continuation,
                      Supplier<T> request, Function<T, String> rawReply) {
        Run run = current.get();
        MeetingCallContext.Frame frame = MeetingCallContext.current();
        if (run == null) return request.get();
        if (frame == null || !Objects.equals(frame.meetingId, run.meetingId)) {
            throw new IllegalStateException("圆桌模型调用缺少会议归属");
        }
        if (!run.ready) {
            schema.requireReady();
            run.ready = true;
        }
        AiMeetingV2ModelCall row = new AiMeetingV2ModelCall();
        row.setMeetingId(run.meetingId);
        row.setRunEpoch(run.epoch);
        row.setMemberId(frame.memberId);
        row.setStage(frame.stage);
        row.setModel(model);
        row.setSystemText(system);
        row.setPromptText(prompt);
        row.setAttempt(1);
        if (continuation && run.previous != null) {
            if (!Objects.equals(frame.memberId, run.previous.getMemberId())) {
                throw new IllegalStateException("重写调用与前次调用的议员不一致");
            }
            row.setParentCallId(run.previous.getId());
            row.setAttempt(run.previous.getAttempt() + 1);
        }
        row.setStatus("running");
        row.setDurationMs(0L);
        transaction.executeWithoutResult(status -> {
            if (mapper.lockMeeting(run.meetingId) == null) throw new IllegalStateException("会议不存在");
            // The meeting lock makes the budget check and attempt reservation atomic across runs.
            if (frame.stage.startsWith("crux-peer-") && mapper.countPeerCalls(run.meetingId) >= maxPeerCalls) {
                throw new PeerCallLimitExceeded(maxPeerCalls);
            }
            row.setSequenceNumber(mapper.nextSequence(run.meetingId));
            mapper.insert(row);
        });
        run.previous = row;
        long started = System.nanoTime();
        try {
            T reply = request.get();
            row.setRawReply(rawReply.apply(reply));
            row.setStatus("ok");
            return reply;
        } catch (RuntimeException failure) {
            row.setStatus("failed");
            String note = failure instanceof ModelCallFailed ? ((ModelCallFailed) failure).getNote() : null;
            row.setErrorMessage(note == null ? failure.getMessage() : note);
            throw failure;
        } finally {
            row.setDurationMs((System.nanoTime() - started) / 1_000_000L);
            transaction.executeWithoutResult(status -> {
                if (mapper.complete(row) != 1) throw new IllegalStateException("圆桌模型调用结果未能保存");
            });
        }
    }

    public List<AiMeetingV2ModelCall> modelCalls(Long meetingId, Long memberId, String stage) {
        return schema.hasTable() ? mapper.selectCalls(meetingId, memberId, stage) : List.of();
    }

    public void deleteByMeetingId(Long meetingId) {
        if (schema.hasTable()) mapper.deleteByMeetingId(meetingId);
    }

    /** A checkpointed first reply can be rewritten after a cold restart. */
    public void continueFrom(Long callId) {
        Run run = current.get();
        if (run == null || callId == null) return;
        run.previous = modelCalls(run.meetingId, null, null).stream()
                .filter(call -> callId.equals(call.getId())).findFirst()
                .orElseThrow(() -> new IllegalStateException("重写的原始调用记录不存在"));
    }

    static final class PeerCallLimitExceeded extends RuntimeException {
        private PeerCallLimitExceeded(int limit) { super("超出调用上限（" + limit + "次）"); }
    }

    private static final class Run {
        final Long meetingId;
        final Long epoch;
        boolean ready;
        AiMeetingV2ModelCall previous;

        Run(Long meetingId, Long epoch) {
            this.meetingId = meetingId;
            this.epoch = epoch;
        }
    }
}
