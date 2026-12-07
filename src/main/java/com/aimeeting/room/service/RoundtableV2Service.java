package com.aimeeting.room.service;

import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.dao.AiMeetingMemberMapper;
import com.aimeeting.room.dao.AiMeetingRoomMapper;
import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.dto.MeetingDetailVO;
import com.aimeeting.room.dto.ProgramTrackingItemSpec;
import com.aimeeting.room.dto.RoundtableV2ViewVO;
import com.aimeeting.room.entity.AiMeetingMember;
import com.aimeeting.room.entity.AiMeetingRoom;
import com.aimeeting.room.entity.AiMeetingV2ModelCall;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.aimeeting.room.entity.MeetingReviewedSearchGap;
import com.aimeeting.room.enums.MeetingStatusEnum;
import com.aimeeting.room.service.batchsearch.BatchFact;
import com.aimeeting.room.service.batchsearch.BatchFinder;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executor;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Roundtable v2 skeleton: the moderator writes an issue card with sub-questions and options, the
 * fact base is gathered once through reviewed search, every member answers back-to-back, and the
 * program — not a model — sorts sub-questions into conclusions and disputes. Each stage is stored
 * as a checkpoint so a resumed run continues without repeating model calls or searches.
 */
@Slf4j
@Service
public class RoundtableV2Service {

    static final String ISSUE_CARD = "ISSUE_CARD";
    static final String CARD_GATE = "CARD_GATE";
    static final String MEETING_MODE = "MEETING_MODE";
    static final String CARD_ANSWER = "CARD_ANSWER";
    private static final String CARD_GATE_REASON = "问题卡待确认，确认后开始取证";
    static final String FACT_BASE = "FACT_BASE";
    static final String ANSWER = "ANSWER";
    static final String RESULT = "RESULT";
    static final String AGENDA = "AGENDA";
    static final String CROSS_EXAM = "CROSS_EXAM_";
    static final String RED_TEAM = "RED_TEAM";
    static final String FINAL_ANSWER = "FINAL_ANSWER";
    static final String REESTIMATE_INPUT = "REESTIMATE_INPUT";
    static final String SECOND_ROUND = "_2";
    static final String SECOND_CROSS_EXAM = "CROSS_EXAM_R2_";
    static final String CLASSIFY = "CLASSIFY";
    static final String TOP_UP = "TOP_UP";
    static final String OUTCOME = "OUTCOME_Q";
    static final String SOLO = "SOLO";
    static final String SOURCE_CHECK = "SOURCE_CHECK";
    static final String APPEAL = "APPEAL";
    static final String DISPUTED = "DISPUTED";
    /** Only one model's quote was checked against the page: it may support a reason only together with another fact. */
    static final String SINGLE_MODEL = "SINGLE_MODEL";
    /** A company figure on trial: like a single model's, it may support a reason only together with another fact. */
    static final String HELD = "HELD";
    static final String REVIEW_SOURCE = "REVIEW_SOURCE";
    /** Stored on the parent, one per review, with the review meeting id as member id. */
    static final String REVIEW_CHILD = "REVIEW_CHILD";
    static final String INFORMED = "INFORMED";
    /** Why a review may be worth it: member id 0 for a price move, the tracking item id for a key change. */
    static final String REVIEW_HINT = "REVIEW_HINT";
    static final String RESEARCH = "RESEARCH";
    /** A member's research while it is still going, rewritten after each planned round and each finished question. */
    static final String RESEARCH_PROGRESS = "RESEARCH_PROGRESS";
    static final String HUMAN = "HUMAN_";
    static final String LEDGER_MARK = "LEDGER_MARK_";
    static final String FACT_CHECK = "FACT_CHECK_";
    private static final List<String> FACT_VERDICTS = List.of("CORRECT", "WRONG");
    static final String SUPPORT = "依据";
    static final String REBUT = "反驳";
    /** How a cross-examination response opens: 【接受】, 【部分接受】 or 【反驳】. */
    private static final java.util.regex.Pattern STANCE = java.util.regex.Pattern.compile("^\\s*【(接受|部分接受|反驳)】");
    private static final List<String> LEDGER_MARKS = List.of("CONFIRMED", "RESTORED");
    private static final List<String> LEDGER_SNAPSHOT_FIELDS = List.of("kind", "subject", "by", "verdict", "claim");
    /** A line in a cross-examination question that doubts a fact itself: 【事实质疑】F-3、L-2：what looks wrong. */
    private static final java.util.regex.Pattern FACT_CHALLENGE = java.util.regex.Pattern.compile(
            "【事实质疑】\\s*([FLG]-\\d+(?:\\s*[、,，]\\s*[FLG]-\\d+)*)\\s*[:：]\\s*(.+)");
    private static final String QUEUED = "QUEUED";
    private static final String APPLIED = "APPLIED";
    private static final String EXPIRED = "EXPIRED";
    private static final String CHALLENGE_FACT = "CHALLENGE_FACT";
    private static final String CHALLENGE = "CHALLENGE";
    private final Set<Long> scheduledChallenges = ConcurrentHashMap.newKeySet();
    @Autowired(required = false)
    @Qualifier("challengeExecutor")
    private Executor challengeExecutor = java.util.concurrent.ForkJoinPool.commonPool();
    /** A safety stop against endless follow-ups; the number of questions per round is not limited. */
    private static final int MAX_RESEARCH_ROUNDS = 3;
    /** Waits before re-asking reviewed search after an outage; then the meeting pauses. Tests set zeros. */
    private long[] evidenceRetryWaitsMs = {60_000L, 180_000L, 300_000L};
    /** Waits before asking a model again after a passing failure; tests set zero. */
    private long modelRetryWaitMs = 30_000L;
    private static final String RETRY_EXHAUSTED = "RETRY_EXHAUSTED:";
    /**
     * Research still running, per meeting and member, so the page can follow it question by question. Only
     * a view aid: the stored RESEARCH record is the truth and replaces it once the member is done.
     */
    private final Map<Long, Map<Long, JSONObject>> liveResearch = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.regex.Pattern NON_ANSWER_OPTION =
            java.util.regex.Pattern.compile("信息不足|难以判断|无法判断|无法确定");
    /** Marks a skipped answer that is not stored until all members have been asked. */
    private static final String UNSETTLED = "unsettled";
    private static final String PROBABILITY = "PROBABILITY";
    private static final int DEFAULT_HORIZON_TRADING_DAYS = 60;
    /** A member is in the minority when any interval differs from the pooled probability by this much. */
    private static final double MINORITY_DEVIATION = 0.25;
    /** Evidence top-up for fact disputes is capped per meeting. */
    private static final int TOP_UP_BUDGET = 3;
    private static final Set<String> DISPUTE_TYPES = Set.of("FACT", "INTERPRETATION", "ASSUMPTION", "RISK_PREFERENCE");
    /** At most this many of the most split sub-questions are cross-examined. */
    private static final int MAX_CROSS_EXAMS = 2;

    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");
    /** Gap reason of a question Neon searched and did not find. */
    static final String NEON_NOT_FOUND = "NEON_NOT_FOUND";
    private static final String NEON_JUDGE_SYSTEM = "你是资料核对员，只按提示里的要求输出。";
    private static final String NEON_ROUTER_SYSTEM = "你是取数路由员，只按提示里的要求输出。";
    private static final String NEON_REVIEWER_SYSTEM = "你是取数复核员，只按提示里的要求输出。";
    private static final java.util.regex.Pattern FIRST_URL = java.util.regex.Pattern.compile("https?://[^\\s；;，,）)】]+");
    private static final long SEARCH_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(20);
    /** Pre-meeting facts live in round 0 of the reviewed-search ledger. */
    private static final int FACT_BASE_ROUND = 0;
    /** Which trial a hand check counts toward; changing what is held or accepted starts a new trial with a fresh count. */
    @org.springframework.beans.factory.annotation.Value("${AI_MEETING_FACT_CHECK_TRIAL:2026-10-26-company}")
    private String factCheckTrial = "2026-10-26-company";
    /** The search checks a figure's date by the question's type, so each evidence question names it. */
    static final String QUESTION_TYPES = "每道题开头标明题型：【当日】某一天的数值（写明哪一天，如“截至2026-10-23收盘”）；"
            + "【区间】两天之间的变化（写明起止日）；【最新】截至日期前已公布的最新一期数据；【预测】某一期发布的预测或指引（写明哪一期）。"
            + "题型后再标类别：【公司】公司或所在行业的经营、财务、分红回购和行业统计数据；【市场】指数、股价、利率、汇率、商品价格和宏观统计。"
            + "例如“【最新】【公司】截至2026-10-25，……”。";
    private static final long MEETING_LEVEL = 0L;

    @Autowired private AiMeetingRoomMapper roomMapper;
    @Autowired private AiMeetingMemberMapper memberMapper;
    @Autowired private MeetingOrchestratorService orchestrator;
    @Autowired private MeetingReviewedEvidenceService reviewedEvidenceService;
    @Autowired private MeetingReviewedSearchLedgerService reviewedSearchLedgerService;
    @Autowired private AiMeetingV2RecordMapper recordMapper;
    @Autowired private MeetingReviewedFinalizationWriter reviewedFinalizationWriter;
    @Autowired private MeetingWorkflowService workflowService;
    @Autowired private AiModelProperties aiModelProperties;
    @Autowired(required = false) private List<MeetingDomain> domains;
    @Autowired(required = false) private CodexSourceVerifier sourceVerifier;
    @Autowired(required = false) private RoundtableV2ModelCallService modelCallService;
    @Autowired(required = false) private NeonResearchSearch neonResearchSearch;

    public void run(Long meetingId, Long expectedEpoch) {
        try (MeetingCallContext.Scope calls = modelCallScope(meetingId, expectedEpoch);
             MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, null, MeetingCallContext.OTHER)) {
            runStages(meetingId, expectedEpoch);
        } catch (Blocked blocked) {
            pause(meetingId, expectedEpoch, blocked.getMessage());
        } catch (RuntimeException failure) {
            log.error("Roundtable v2 run failed, meetingId={}", meetingId, failure);
            pause(meetingId, expectedEpoch, "圆桌 v2 执行失败：" + failure.getMessage());
        }
    }

    /**
     * On request, a single analyst answers the same card and pre-meeting fact base in one pass with the
     * moderator's model: a control for whether the roundtable adds anything. It never changes the meeting.
     * Only a valid answer is stored; failures are reported so the request can simply be repeated.
     */
    public JSONObject solo(Long meetingId) {
        try (MeetingCallContext.Scope calls = modelCallScope(meetingId, null)) {
            return createSolo(meetingId);
        }
    }

    private JSONObject createSolo(Long meetingId) {
        JSONObject stored = loadObject(meetingId, SOLO, MEETING_LEVEL);
        if (stored != null) return stored;
        AiMeetingV2Record summary = recordMapper.selectOne(meetingId, RESULT, MEETING_LEVEL);
        AiMeetingV2Record factBase = recordMapper.selectOne(meetingId, FACT_BASE, MEETING_LEVEL);
        if (summary == null || factBase == null) throw new IllegalStateException("会议还没有结束，暂不能生成单人对照");
        JSONObject card = withOutcome(loadObject(meetingId, ISSUE_CARD, MEETING_LEVEL),
                loadObject(meetingId, OUTCOME, MEETING_LEVEL));
        JSONArray facts = JSON.parseArray(factBase.getPayload());
        String model = orchestrator.resolveMeetingModelType(meetingId);
        String system = "你是一位综合分析师，独立完成这份研判：同时考虑基本面、估值、资金与技术、行业与宏观和主要风险，"
                + "自己权衡正反两面后给出结论。你只能依据问题卡和事实底稿作答。只输出 JSON。";
        String prompt = answerPrompt(card, facts);
        String[] corpora = corpora(facts, card);
        Set<String> factIds = factIds(facts);
        Map<String, String> standing = factStanding(facts);
        Answer parsed;
        String rewriteReason = null;
        try {
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, null, MeetingCallContext.SOLO)) {
                parsed = parseAnswer(call(model, "单人分析", system, prompt), card, factIds, standing, corpora);
            }
            if (parsed.error != null) {
                rewriteReason = parsed.error;
                try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                        meetingId, 1, null, MeetingCallContext.SOLO_REWRITE)) {
                    parsed = parseAnswer(rewriteCall(model, "单人分析", system,
                            prompt + "\n\n【上一版作答不合格】" + parsed.error + "。请按要求重新输出完整 JSON。"), card, factIds, standing, corpora);
                }
            }
        } catch (ModelUnavailable unavailable) {
            throw new IllegalStateException(unavailable.getMessage());
        }
        if (parsed.error != null) throw new IllegalStateException("单人答卷重写后仍不合格：" + parsed.error);
        JSONObject record = new JSONObject(true);
        record.put("memberName", "单人分析");
        record.put("modelType", model);
        record.put("skipped", false);
        record.put("answers", parsed.answers);
        if (rewriteReason != null) record.put("rewriteReason", rewriteReason);
        record.put("generatedAt", java.time.Instant.now().toString());
        return save(meetingId, SOLO, MEETING_LEVEL, summary.getRunEpoch(), record);
    }

    /**
     * Queues a user intervention: a fact (trusted as verified), a question for reviewed search, or a question
     * to one member. Facts and searches apply after the current research question; calls in flight finish first.
     */
    public JSONObject intervene(Long meetingId, JSONObject request) {
        AiMeetingRoom room = roomMapper.selectById(meetingId);
        if (room == null) throw new IllegalStateException("会议不存在");
        String type = request == null || request.getString("type") == null ? "" : request.getString("type").trim().toUpperCase();
        Integer status = room.getStatus();
        if (!CHALLENGE_FACT.equals(type) && status != null && (status == MeetingStatusEnum.CONCLUDED.getCode()
                || status == MeetingStatusEnum.VERIFIED_VALID.getCode()
                || status == MeetingStatusEnum.VERIFIED_INVALID.getCode()
                || status == MeetingStatusEnum.CANCELLED.getCode())) {
            throw new IllegalStateException("会议已结束，暂不支持介入");
        }
        String content = request == null ? null : request.getString("content");
        if (!List.of("FACT", "SEARCH", "ASK", CHALLENGE_FACT, CHALLENGE).contains(type)) {
            throw new IllegalStateException("介入类型只能是补充资料、追加取证、向议员提问或质疑");
        }
        if (blank(content)) throw new IllegalStateException("介入内容不能为空");
        JSONObject item = new JSONObject(true);
        item.put("type", type);
        item.put("content", content.trim());
        if ("FACT".equals(type) && !blank(request.getString("source"))) item.put("source", request.getString("source").trim());
        if (CHALLENGE_FACT.equals(type)) {
            String factId = request.getString("factId");
            if (findFact(view(meetingId), factId) == null) throw new IllegalStateException("这条事实不存在于本场会议中");
            item.put("factId", factId);
        }
        if ("ASK".equals(type) || CHALLENGE.equals(type)) {
            Long target = request.getLong("targetMemberId");
            AiMeetingMember member = null;
            for (AiMeetingMember candidate : memberMapper.selectByMeetingId(meetingId)) {
                if (candidate.getId().equals(target)) member = candidate;
            }
            if (member == null) throw new IllegalStateException("请选择本场会议里要提问的议员");
            item.put("targetMemberId", member.getId());
            item.put("targetName", member.getMemberName());
        }
        if (CHALLENGE.equals(type)) {
            JSONObject target = request.getJSONObject("target");
            if (target == null || blank(target.getString("quote"))
                    || !List.of("blind", "informed", "r1", "r2", "cross-exam").contains(target.getString("stage"))) {
                throw new IllegalStateException("请选择要质疑的发言并保留原话");
            }
            item.put("target", JSON.parseObject(target.toJSONString()));
        }
        if (CHALLENGE.equals(type) || CHALLENGE_FACT.equals(type)) {
            item.put("submittedAtBoundary", currentBoundary(meetingId));
        }
        item.put("status", QUEUED);
        item.put("createdAt", java.time.Instant.now().toString());
        String kind = HUMAN + UUID.randomUUID().toString().substring(0, 8);
        item.put("kind", kind);
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(kind);
        record.setMemberId(MEETING_LEVEL);
        record.setPayload(JSON.toJSONString(item));
        record.setRunEpoch(room.getRunEpoch());
        recordMapper.insert(record);
        if (CHALLENGE_FACT.equals(type)) scheduleChallenge(record);
        return item;
    }

    /** Recovery runs after the schema and all collaborators are ready, including in a child context. */
    @EventListener(ContextRefreshedEvent.class)
    public void recoverFactChallenges() {
        List<AiMeetingV2Record> records = recordMapper.selectByKindPrefix(HUMAN);
        for (AiMeetingV2Record record : records == null ? List.<AiMeetingV2Record>of() : records) {
            JSONObject item = JSON.parseObject(record.getPayload());
            if (CHALLENGE_FACT.equals(item.getString("type")) && QUEUED.equals(item.getString("status"))) {
                scheduleChallenge(record);
            }
        }
    }

    private void scheduleChallenge(AiMeetingV2Record record) {
        if (!scheduledChallenges.add(record.getId())) return;
        try {
            challengeExecutor.execute(() -> {
                try { processFactChallenge(record); }
                finally { scheduledChallenges.remove(record.getId()); }
            });
        } catch (RuntimeException e) {
            scheduledChallenges.remove(record.getId());
            // Leave the durable queue intact for recovery if the executor is shutting down.
            log.warn("Fact challenge {} remains queued: {}", record.getId(), e.getMessage());
        }
    }

    private synchronized void processFactChallenge(AiMeetingV2Record queued) {
        AiMeetingV2Record record = recordMapper.selectOne(queued.getMeetingId(), queued.getKind(), MEETING_LEVEL);
        if (record == null) return;
        JSONObject item = JSON.parseObject(record.getPayload());
        if (!QUEUED.equals(item.getString("status"))) return;
        Long meetingId = record.getMeetingId();
        try (MeetingCallContext.Scope calls = modelCallScope(meetingId, record.getRunEpoch());
             MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, null, MeetingCallContext.SOURCE_CHECK)) {
            RoundtableV2ViewVO snapshot = view(meetingId);
            JSONObject fact = findFact(snapshot, item.getString("factId"));
            if (fact == null) throw new IllegalStateException("这条事实已不存在");
            JSONObject previous = fact.getJSONObject("challengeCheck");
            if (previous == null) previous = fact.getJSONObject("sourceCheck");
            JSONObject check;
            if (sourceVerifier == null) {
                check = new JSONObject(true);
                check.put("status", CodexSourceVerifier.UNAVAILABLE);
                check.put("explanation", "未配置原文核对服务，未能核对这条事实");
            } else {
                String asOf = snapshot.getIssueCard().getString("asOf");
                check = previous == null ? sourceVerifier.check(asOf, fact)
                        : sourceVerifier.recheck(asOf, fact, previous, item.getString("content"));
                if (check == null) throw new IllegalStateException("核对服务未返回判定");
                check = JSON.parseObject(check.toJSONString());
            }
            check.put("factId", item.getString("factId"));
            check.put("userChallenge", true);
            check.put("challengeReason", item.getString("content"));
            check.put("checkedAt", java.time.Instant.now().toString());
            item.put("sourceCheck", check);
            item.put("status", APPLIED);
            if (CodexSourceVerifier.UNAVAILABLE.equals(check.getString("status"))) {
                item.put("note", "未能核对这条事实：" + firstNonBlank(check.getString("explanation"), "原文核对暂不可用"));
            }
        } catch (RuntimeException e) {
            item.put("status", "FAILED");
            item.put("note", "原文复核失败：" + firstNonBlank(e.getMessage(), "服务暂不可用"));
        }
        item.put("appliedAt", java.time.Instant.now().toString());
        item.put("appliedAtBoundary", currentBoundary(meetingId));
        recordMapper.updatePayload(record.getId(), item.toJSONString());
    }

    private static JSONObject findFact(RoundtableV2ViewVO view, String id) {
        for (Object item : viewFacts(view)) {
            JSONObject fact = (JSONObject) item;
            if (Objects.equals(id, fact.getString("id"))) return fact;
        }
        return null;
    }

    private static JSONArray viewFacts(RoundtableV2ViewVO view) {
        JSONArray facts = concat(view.getFacts(), new JSONArray());
        JSONArray added = view.getTopUp() == null ? null : view.getTopUp().getJSONArray("added");
        if (added != null) facts.addAll(added);
        return facts;
    }

    private JSONObject currentBoundary(Long meetingId) {
        List<AiMeetingV2Record> records = recordMapper.selectByMeetingId(meetingId);
        boolean reestimated = records.stream().anyMatch(r -> FINAL_ANSWER.equals(r.getKind()));
        for (int i = records.size() - 1; i >= 0; i--) {
            AiMeetingV2Record record = records.get(i);
            String kind = record.getKind();
            AiMeetingMember member = record.getMemberId() == 0 ? null : memberMapper.selectById(record.getMemberId());
            if (RESULT.equals(kind)) return interventionBoundary("end", null, "会议收尾之后");
            if ((FINAL_ANSWER + SECOND_ROUND).equals(kind)) return interventionBoundary("r2", member, "第二轮再估之后");
            if (FINAL_ANSWER.equals(kind)) return interventionBoundary("r1", member, "第一轮再估之后");
            if (SOURCE_CHECK.equals(kind) && reestimated) return interventionBoundary("checks", null, "原文核对之后");
            if (kind.startsWith(CROSS_EXAM)) {
                JSONObject exam = JSON.parseObject(record.getPayload());
                JSONObject b = exam.getJSONObject("b");
                AiMeetingMember respondent = b == null ? null : memberMapper.selectById(b.getLong("memberId"));
                JSONObject boundary = interventionBoundary(kind.startsWith(SECOND_CROSS_EXAM) ? "r2" : "debate", respondent, "质询回应之后");
                boundary.put("afterKind", "reply");
                boundary.put("questionId", exam.getString("questionId"));
                return boundary;
            }
            if (RED_TEAM.equals(kind)) return interventionBoundary("debate", null, "红队论证之后");
            if (INFORMED.equals(kind)) return interventionBoundary("informed", member, "对照定稿之后");
            if (ANSWER.equals(kind)) return interventionBoundary("blind", member, "独立作答之后");
            if (RESEARCH_PROGRESS.equals(kind)) {
                ResearchProgress progress = ResearchProgress.from(JSON.parseObject(record.getPayload()));
                if (progress != null && member != null) return progress.boundary(member);
            }
            if (FACT_BASE.equals(kind)) return interventionBoundary("base", null, "公共资料之后");
            if (ISSUE_CARD.equals(kind)) return interventionBoundary("card", null, "问题卡之后");
        }
        return interventionBoundary("card", null, "会议开始前");
    }

    /**
     * Applies queued interventions at a stage boundary and returns the facts they added. Questions to members
     * wait until everyone has answered back to back, so a hint never breaks the independent first answers.
     */
    private JSONArray applyInterventions(Long meetingId, Long epoch, JSONObject card, JSONArray pool,
                                         Map<Long, AiMeetingMember> membersById, boolean afterAnswers, JSONObject boundary) {
        JSONArray added = new JSONArray();
        List<AiMeetingV2Record> records = recordMapper.selectByMeetingId(meetingId);
        if (records == null) return added;
        JSONArray allocated = concat(pool, new JSONArray());
        List<Long> answered = new ArrayList<>();
        for (AiMeetingV2Record record : records) {
            if (RESEARCH.equals(record.getKind()) || RESEARCH_PROGRESS.equals(record.getKind())) {
                JSONObject research = JSON.parseObject(record.getPayload());
                JSONArray own = research.getJSONArray(RESEARCH_PROGRESS.equals(record.getKind()) ? "own" : "facts");
                if (own != null) allocated.addAll(own);
            } else if (ANSWER.equals(record.getKind()) && !JSON.parseObject(record.getPayload()).getBooleanValue("skipped")) {
                answered.add(record.getMemberId());
            }
        }
        // Checkpoints can contain ids not yet returned to the pool when a meeting resumes.
        int[] next = {maxIndex(allocated, "F"), maxIndex(allocated, "L"), maxIndex(allocated, "G")};
        for (AiMeetingV2Record record : records == null ? List.<AiMeetingV2Record>of() : records) {
            if (!record.getKind().startsWith(HUMAN)) continue;
            JSONObject item = JSON.parseObject(record.getPayload());
            if (!QUEUED.equals(item.getString("status"))) continue;
            String type = item.getString("type");
            if (CHALLENGE_FACT.equals(type)) continue;
            if (("ASK".equals(type) || CHALLENGE.equals(type)) && !afterAnswers) continue;
            if (activeRoom(meetingId, epoch) == null) return added;
            JSONArray now = currentFacts(meetingId, concat(pool, added));
            if ("FACT".equals(type)) {
                JSONObject fact = new JSONObject(true);
                fact.put("id", "F-" + (++next[0]));
                fact.put("tier", "F");
                fact.put("question", "用户补充");
                fact.put("statement", item.getString("content"));
                fact.put("source", firstNonBlank(item.getString("source"), "用户提供"));
                fact.put("userProvided", true);
                fact.put("askedBy", "你");
                added.add(fact);
                item.put("facts", List.of(fact));
                item.put("factIds", List.of(fact.getString("id")));
            } else if ("SEARCH".equals(type)) {
                JSONArray found = searchFor(meetingId, card, item.getString("content"), "你", null, next);
                added.addAll(found);
                item.put("facts", found);
                List<String> ids = new ArrayList<>();
                for (Object fact : found) ids.add(((JSONObject) fact).getString("id"));
                item.put("factIds", ids);
            } else {
                AiMeetingMember member = membersById.get(item.getLong("targetMemberId"));
                if (member == null) {
                    item.put("status", EXPIRED);
                    item.put("note", "这位议员不在本场会议中");
                    recordMapper.updatePayload(record.getId(), JSON.toJSONString(item));
                    continue;
                }
                String question = CHALLENGE.equals(type)
                        ? "\n【用户质疑你的理由】" + item.getJSONObject("target").toJSONString()
                                + "\n用户的质疑：" + item.getString("content")
                        : "\n【用户向你提问】" + item.getString("content");
                String reply = gatedText(meetingId, member, MeetingCallContext.HUMAN_REPLY,
                        MeetingCallContext.HUMAN_REPLY_REWRITE, memberSystem(member),
                        cardAndFacts(card, now) + question
                                + "\n请正面回答：承认、修正或反驳，并说明依据，不超过 250 字。数字只能来自事实底稿。直接输出回答。",
                        corpora(now, card));
                if (reply != null) item.put("reply", reply);
                else item.put("note", "回答含有资料里找不到来源的数字，重写后仍不合格");
            }
            item.put("status", APPLIED);
            item.put("appliedAt", java.time.Instant.now().toString());
            item.put("stage", afterAnswers ? "议员作答之后" : "议员作答之前");
            JSONObject appliedAtBoundary = new JSONObject(true);
            appliedAtBoundary.putAll(boundary);
            appliedAtBoundary.put("answeredMemberIds", answered);
            item.put("appliedAtBoundary", appliedAtBoundary);
            recordMapper.updatePayload(record.getId(), JSON.toJSONString(item));
        }
        return added;
    }

    private static JSONObject interventionBoundary(String phase, AiMeetingMember member, String label) {
        JSONObject boundary = new JSONObject(true);
        boundary.put("phase", phase);
        if (member != null) {
            boundary.put("memberId", member.getId());
            boundary.put("memberName", member.getMemberName());
        }
        boundary.put("label", label);
        return boundary;
    }

    private Set<String> factsAddedAfterAnswer(Long meetingId, Long memberId) {
        Set<String> ids = new HashSet<>();
        for (AiMeetingV2Record record : recordMapper.selectByMeetingId(meetingId)) {
            if (!record.getKind().startsWith(HUMAN)) continue;
            JSONObject item = JSON.parseObject(record.getPayload());
            JSONObject boundary = item.getJSONObject("appliedAtBoundary");
            if (!APPLIED.equals(item.getString("status")) || boundary == null || item.getJSONArray("factIds") == null) continue;
            JSONArray answered = boundary.getJSONArray("answeredMemberIds");
            if (answered != null && answered.toJavaList(Long.class).contains(memberId)) {
                ids.addAll(item.getJSONArray("factIds").toJavaList(String.class));
            }
        }
        return ids;
    }

    /** Facts added by interventions applied in an earlier run, so a resumed meeting keeps them. */
    private JSONArray appliedInterventionFacts(Long meetingId) {
        JSONArray facts = new JSONArray();
        List<AiMeetingV2Record> records = recordMapper.selectByMeetingId(meetingId);
        for (AiMeetingV2Record record : records == null ? List.<AiMeetingV2Record>of() : records) {
            if (!record.getKind().startsWith(HUMAN)) continue;
            JSONObject item = JSON.parseObject(record.getPayload());
            if (APPLIED.equals(item.getString("status")) && item.getJSONArray("facts") != null) {
                facts.addAll(item.getJSONArray("facts"));
            }
        }
        return facts;
    }

    /** Questions the user put to members and their answers, for everyone's anonymous re-estimate. */
    private String humanNotes(Long meetingId) {
        StringBuilder sb = new StringBuilder();
        List<AiMeetingV2Record> records = recordMapper.selectByMeetingId(meetingId);
        for (AiMeetingV2Record record : records == null ? List.<AiMeetingV2Record>of() : records) {
            if (!record.getKind().startsWith(HUMAN)) continue;
            JSONObject item = JSON.parseObject(record.getPayload());
            if (!("ASK".equals(item.getString("type")) || CHALLENGE.equals(item.getString("type")))
                    || !APPLIED.equals(item.getString("status"))) continue;
            if (CHALLENGE.equals(item.getString("type"))) {
                sb.append("用户质疑的原话：").append(item.getJSONObject("target").toJSONString()).append("\n");
            }
            sb.append("用户问「").append(item.getString("targetName")).append("」：").append(item.getString("content"))
                    .append("\n「").append(item.getString("targetName")).append("」答：")
                    .append(firstNonBlank(item.getString("reply"), "（未能给出合格回答）")).append("\n");
        }
        return sb.length() == 0 ? "" : "\n【用户的提问与议员回应】\n" + sb;
    }

    /** Interventions still queued when the meeting concludes are kept visible but marked as not applied. */
    private void expireInterventions(Long meetingId) {
        List<AiMeetingV2Record> records = recordMapper.selectByMeetingId(meetingId);
        for (AiMeetingV2Record record : records == null ? List.<AiMeetingV2Record>of() : records) {
            if (!record.getKind().startsWith(HUMAN)) continue;
            JSONObject item = JSON.parseObject(record.getPayload());
            if (!QUEUED.equals(item.getString("status"))) continue;
            if (CHALLENGE_FACT.equals(item.getString("type"))) continue;
            item.put("status", EXPIRED);
            item.put("note", "会议已收尾，未及处理");
            recordMapper.updatePayload(record.getId(), JSON.toJSONString(item));
        }
    }

    /**
     * A person's verdict on one row of the rejected ledger once the meeting is over: rightly set aside (CONFIRMED)
     * or wrongly (RESTORED), with a note. Every mark is a new record, so a change of mind keeps its history and the
     * page's version stamp moves. The row's own text is kept with the mark in case the ledger is built differently later.
     */
    /**
     * A person's check of one company figure held during its trial: right or wrong, whether a wrong one turned a
     * conclusion, and a note. Every check is a new record, so a change of mind keeps its history; the trial counts
     * the latest check of each figure across meetings.
     */
    public JSONObject checkFact(Long meetingId, JSONObject request) {
        if (recordMapper.selectOne(meetingId, FACT_BASE, MEETING_LEVEL) == null) throw new IllegalStateException("会议还没有事实底稿");
        String factId = request == null ? null : request.getString("factId");
        if (blank(factId)) throw new IllegalStateException("请指明要核对哪条事实");
        JSONObject fact = null;
        for (Object item : view(meetingId).getFacts()) {
            if (factId.trim().equals(((JSONObject) item).getString("id"))) fact = (JSONObject) item;
        }
        if (fact == null) throw new IllegalStateException("找不到事实 " + factId.trim());
        if (!fact.getBooleanValue("heldForReview")) throw new IllegalStateException(factId.trim() + " 不在验证期，不计入核对");
        String verdict = request.getString("verdict") == null ? "" : request.getString("verdict").trim().toUpperCase();
        if (!FACT_VERDICTS.contains(verdict)) throw new IllegalStateException("只能标为“对”或“错”");
        String note = request.getString("note") == null ? "" : request.getString("note").trim();
        if (note.length() > 1000) throw new IllegalStateException("备注不能超过 1000 字");
        JSONObject check = new JSONObject(true);
        check.put("factId", factId.trim());
        check.put("verdict", verdict);
        check.put("turnedConclusion", "WRONG".equals(verdict) && request.getBooleanValue("turnedConclusion"));
        check.put("note", note);
        for (String key : List.of("statement", "question", "period")) check.put(key, fact.getString(key));
        check.put("trial", factCheckTrial);
        check.put("checkedAt", java.time.Instant.now().toString());
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(FACT_CHECK + UUID.randomUUID().toString().substring(0, 8));
        record.setMemberId(MEETING_LEVEL);
        record.setPayload(JSON.toJSONString(check));
        recordMapper.insert(record);
        JSONObject result = new JSONObject(true);
        result.put("check", check);
        result.put("tally", factCheckTally());
        return result;
    }

    /** The latest check of each held figure in the current trial, across meetings, and what the sequential test says. */
    public JSONObject factCheckTally() {
        Map<String, JSONObject> latest = new LinkedHashMap<>();
        java.time.Instant first = null;
        for (AiMeetingV2Record record : recordMapper.selectByKindPrefix(FACT_CHECK)) {
            JSONObject check = JSON.parseObject(record.getPayload());
            if (check == null || !factCheckTrial.equals(check.getString("trial"))) continue;
            latest.put(record.getMeetingId() + ":" + check.getString("factId"), check);
            java.time.Instant at = java.time.Instant.parse(check.getString("checkedAt"));
            if (first == null || at.isBefore(first)) first = at;
        }
        int wrong = 0;
        boolean turned = false;
        for (JSONObject check : latest.values()) {
            if ("WRONG".equals(check.getString("verdict"))) {
                wrong++;
                turned |= check.getBooleanValue("turnedConclusion");
            }
        }
        long days = first == null ? 0 : java.time.Duration.between(first, java.time.Instant.now()).toDays();
        JSONObject tally = trialDecision(latest.size(), wrong, turned, days);
        tally.put("trial", factCheckTrial);
        return tally;
    }

    /**
     * The sequential test the 2026-10-26 roundtable fixed before any check: 3% wrong is acceptable, 12% is not,
     * with 10% risk each way. A wrong figure that turned a conclusion stops the trial at once; at 60 checks or 30
     * days without a decision the trial ends and company figures stay leads.
     */
    static JSONObject trialDecision(int checked, int wrong, boolean turnedConclusion, long days) {
        double acceptable = 0.03;
        double unacceptable = 0.12;
        double risk = 0.10;
        double evidence = wrong * Math.log(unacceptable / acceptable)
                + (checked - wrong) * Math.log((1 - unacceptable) / (1 - acceptable));
        String decision;
        if (turnedConclusion || evidence >= Math.log((1 - risk) / risk)) decision = "STOP";
        else if (evidence <= Math.log(risk / (1 - risk))) decision = "ACCEPT";
        else if (checked >= 60 || days >= 30) decision = "CAPPED";
        else decision = "CONTINUE";
        JSONObject tally = new JSONObject(true);
        tally.put("checked", checked);
        tally.put("wrong", wrong);
        tally.put("decision", decision);
        tally.put("evidence", Math.round(evidence * 1000) / 1000.0);
        return tally;
    }

    public JSONObject markLedger(Long meetingId, JSONObject request) {
        if (loadObject(meetingId, RESULT, MEETING_LEVEL) == null) throw new IllegalStateException("会议结束后才能核对账本");
        String key = request == null ? null : request.getString("key");
        if (blank(key) || key.trim().length() > 200) throw new IllegalStateException("请指明要核对账本里的哪一行");
        String status = request.getString("status") == null ? "" : request.getString("status").trim().toUpperCase();
        if (!LEDGER_MARKS.contains(status)) throw new IllegalStateException("只能标为“确认否定”或“恢复”");
        String note = request.getString("note") == null ? "" : request.getString("note").trim();
        if (note.length() > 1000) throw new IllegalStateException("备注不能超过 1000 字");
        JSONObject mark = new JSONObject(true);
        mark.put("key", key.trim());
        mark.put("status", status);
        mark.put("note", note);
        JSONObject given = request.getJSONObject("snapshot");
        if (given != null) {
            JSONObject snapshot = new JSONObject(true);
            for (String field : LEDGER_SNAPSHOT_FIELDS) {
                String value = given.getString(field);
                if (value != null) snapshot.put(field, value.length() > 500 ? value.substring(0, 500) : value);
            }
            mark.put("snapshot", snapshot);
        }
        mark.put("markedAt", java.time.Instant.now().toString());
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(LEDGER_MARK + UUID.randomUUID().toString().substring(0, 8));
        record.setMemberId(MEETING_LEVEL);
        record.setPayload(JSON.toJSONString(mark));
        recordMapper.insert(record);
        return mark;
    }

    // ---- S9a review: a child meeting that reopens chosen questions with new information ----

    /**
     * A review needs a finished meeting whose outcome is not judged yet, real sub-questions and new information:
     * without anything new there is nothing to reconsider. Throws with the reason when it cannot be done.
     */
    public void checkReview(Long parentId, JSONObject request) {
        if (loadObject(parentId, RESULT, MEETING_LEVEL) == null || loadObject(parentId, ISSUE_CARD, MEETING_LEVEL) == null) {
            throw new IllegalStateException("会议还没结束，不能复议：结论出来以后再复议");
        }
        JSONObject judged = loadObject(parentId, RoundtableV2OutcomeJudge.OUTCOME_JUDGEMENT, MEETING_LEVEL);
        if (judged != null && "JUDGED".equals(judged.getString("status"))) {
            throw new IllegalStateException("结果题已经到期判定，复议没有意义；到期后请开新会议（续会）");
        }
        Set<String> known = new LinkedHashSet<>();
        for (Object item : loadObject(parentId, ISSUE_CARD, MEETING_LEVEL).getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            if (!isProbability(question)) known.add(question.getString("id"));
        }
        List<String> chosen = reviewQuestionIds(request);
        for (String questionId : chosen) {
            if (!known.contains(questionId)) throw new IllegalStateException("原会议没有子问题 " + questionId);
        }
        if (chosen.isEmpty() && loadObject(parentId, OUTCOME, MEETING_LEVEL) == null) {
            throw new IllegalStateException("至少选一道要复议的子问题");
        }
        if (reviewFacts(request).isEmpty()) {
            throw new IllegalStateException("请写下自上次会议以来的新情况：复议要有新信息才有意义");
        }
    }

    /**
     * Stores in the child everything it needs from the parent — card, facts as members last saw them, each
     * member's latest answers, the cruxes and the result — so the child never reads or changes the parent again.
     * The parent only gains a link to the child.
     */
    public void prepareReview(Long parentId, Long childId, JSONObject request) {
        checkReview(parentId, request);
        RoundtableV2ViewVO parent = view(parentId);
        JSONArray parentFacts = new JSONArray();
        parentFacts.addAll(parent.getFacts());
        if (parent.getTopUp() != null && parent.getTopUp().getJSONArray("added") != null) {
            parentFacts.addAll(withSourceChecks(parent.getTopUp().getJSONArray("added"), parent.getSourceCheck()));
        }
        JSONArray latest = !parent.getSecondFinalAnswers().isEmpty() ? parent.getSecondFinalAnswers()
                : !parent.getFinalAnswers().isEmpty() ? parent.getFinalAnswers() : parent.getAnswers();
        JSONObject cruxes = new JSONObject(true);
        for (String list : List.of("disputes", "conclusions")) {
            for (Object item : parent.getResult().getJSONArray(list)) {
                JSONObject line = (JSONObject) item;
                if (!blank(line.getString("crux"))) cruxes.put(line.getString("questionId"), line.getString("crux"));
            }
        }
        JSONObject source = new JSONObject(true);
        source.put("parentMeetingId", parentId);
        source.put("parentTitle", parent.getIssueCard().getString("topic"));
        source.put("parentAsOf", parent.getIssueCard().getString("asOf"));
        source.put("questionIds", reviewQuestionIds(request));
        source.put("facts", reviewFacts(request));
        source.put("parentCard", parent.getIssueCard());
        source.put("parentOutcomeQuestion", parent.getOutcomeQuestion());
        source.put("parentFacts", parentFacts);
        source.put("parentAnswers", latest);
        source.put("parentCruxes", cruxes);
        source.put("parentResult", parent.getResult());
        source.put("createdAt", new Date());
        save(childId, REVIEW_SOURCE, MEETING_LEVEL, null, source);
        JSONObject link = new JSONObject(true);
        link.put("childMeetingId", childId);
        link.put("questionIds", reviewQuestionIds(request));
        link.put("facts", reviewFacts(request));
        link.put("createdAt", source.get("createdAt"));
        save(parentId, REVIEW_CHILD, childId, null, link);
    }

    private static List<String> reviewQuestionIds(JSONObject request) {
        List<String> ids = new ArrayList<>();
        JSONArray list = request == null ? null : request.getJSONArray("questionIds");
        for (int i = 0; list != null && i < list.size(); i++) {
            String id = list.getString(i);
            if (!blank(id) && !ids.contains(id.trim())) ids.add(id.trim());
        }
        return ids;
    }

    private static JSONArray reviewFacts(JSONObject request) {
        JSONArray facts = new JSONArray();
        JSONArray list = request == null ? null : request.getJSONArray("facts");
        for (int i = 0; list != null && i < list.size(); i++) {
            JSONObject item = list.getJSONObject(i);
            if (item == null || blank(item.getString("content"))) continue;
            JSONObject fact = new JSONObject(true);
            fact.put("content", item.getString("content").trim());
            fact.put("source", blank(item.getString("source")) ? "用户提供" : item.getString("source").trim());
            facts.add(fact);
        }
        return facts;
    }

    /** The parent's card with only the chosen questions, dated today; the outcome question is rebuilt from today. */
    private static JSONObject reviewCard(JSONObject review) {
        JSONObject parentCard = review.getJSONObject("parentCard");
        JSONObject card = new JSONObject(true);
        card.putAll(parentCard);
        card.put("asOf", LocalDate.now(MARKET_ZONE).toString());
        List<String> chosen = review.getJSONArray("questionIds").toJavaList(String.class);
        JSONArray questions = new JSONArray();
        for (Object item : parentCard.getJSONArray("subQuestions")) {
            if (chosen.contains(((JSONObject) item).getString("id"))) questions.add(item);
        }
        card.put("subQuestions", questions);
        card.put("evidenceQuestions", new JSONArray());
        JSONObject outcome = review.getJSONObject("parentOutcomeQuestion");
        if (outcome != null) {
            JSONObject reviewOf = new JSONObject(true);
            reviewOf.put("meetingId", review.get("parentMeetingId"));
            reviewOf.put("baseDate", outcome.getString("baseDate"));
            reviewOf.put("horizonTradingDays", outcome.getIntValue("horizonTradingDays"));
            card.put("reviewOf", reviewOf);
        }
        return card;
    }

    /**
     * After the domain's fresh facts: every fact the parent's members saw, renumbered into this meeting and
     * dated, then the new information as facts the user provided.
     */
    private static void addReviewFacts(JSONArray facts, JSONObject review, int[] next) {
        String asOf = review.getString("parentAsOf");
        for (Object item : review.getJSONArray("parentFacts")) {
            JSONObject parentFact = (JSONObject) item;
            String tier = parentFact.getString("tier");
            JSONObject fact = new JSONObject(true);
            fact.putAll(parentFact);
            fact.put("id", "G".equals(tier) ? "G-" + (++next[2]) : "L".equals(tier) ? "L-" + (++next[1]) : "F-" + (++next[0]));
            fact.put("parentFactId", parentFact.getString("id"));
            fact.put("fromParent", true);
            String field = "G".equals(tier) ? "question" : "statement";
            fact.put(field, "（截至" + asOf + "）" + parentFact.getString(field));
            facts.add(fact);
        }
        for (Object item : review.getJSONArray("facts")) {
            JSONObject given = (JSONObject) item;
            JSONObject fact = new JSONObject(true);
            fact.put("id", "F-" + (++next[0]));
            fact.put("tier", "F");
            fact.put("question", "复议：自上次会议以来的新情况");
            fact.put("statement", given.getString("content"));
            fact.put("source", given.getString("source"));
            fact.put("userProvided", true);
            fact.put("askedBy", "你");
            fact.put("reviewNew", true);
            facts.add(fact);
        }
    }

    /**
     * The second step of a review answer: after answering blind, the member sees its own answer in the parent,
     * the cruxes written then and what is new, and settles its answer, naming what changed its mind. If the
     * settled answer is still invalid after one rewrite, the blind answer stands.
     */
    private JSONObject informedAnswer(Long meetingId, Long epoch, JSONObject card, JSONArray facts,
                                      AiMeetingMember member, JSONObject blind, JSONObject review) {
        JSONObject stored = loadObject(meetingId, INFORMED, member.getId());
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        String system = memberSystem(member) + "这是复议：你刚刚在看不到旧判断的情况下作答，现在对照你在上一版会议里的判断定稿。只输出 JSON。";
        String prompt = answerPrompt(card, facts) + "\n\n【你刚才的作答（没看旧判断）】\n" + choicesText(blind, card, null)
                + "\n【你在上一版会议（截至 " + review.getString("parentAsOf") + "）的判断】\n"
                + parentChoicesText(review, member.getMemberName(), card)
                + parentCruxesText(review, card) + newInformationText(facts)
                + "\n请对照上一版重新作答全部子问题，格式同上；凡与上一版的选项或概率不同，在该题加 changeReason，"
                + "说明是哪条新事实或上一版的哪个条件被触发；与你刚才的盲答不同时也一样要写 changeReason，"
                + "说明是什么让你改变了刚才的判断。";
        String[] corpora = corpora(facts, card);
        Set<String> factIds = factIds(facts);
        Map<String, String> standing = factStanding(facts);
        Answer parsed;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, member.getId(), MeetingCallContext.REVIEW_INFORMED)) {
            parsed = parseAnswer(call(member.getModelType(), member.getMemberName(), system, prompt), card, factIds, standing, corpora);
        }
        if (parsed.error == null) {
            List<String> unexplained = unexplainedChanges(blind.getJSONArray("answers"), parsed.answers);
            if (!unexplained.isEmpty()) {
                parsed = new Answer(parsed.answers, unexplained + " 与你刚才的盲答不同，却没有写 changeReason：请说明是哪条事实或哪个条件"
                        + "改变了刚才的判断；说不出来就保留盲答");
            }
        }
        String rewriteReason = parsed.error;
        if (parsed.error != null) {
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                    meetingId, 1, member.getId(), MeetingCallContext.REVIEW_INFORMED_REWRITE)) {
                parsed = parseAnswer(rewriteCall(member.getModelType(), member.getMemberName(), system,
                        prompt + "\n\n【上一版作答不合格】" + parsed.error + "。请按要求重新输出完整 JSON。"), card, factIds, standing, corpora);
            }
        }
        // A change from the blind answer that is still unexplained is not taken: the blind answer stands there.
        JSONArray settled = parsed.error != null ? blind.getJSONArray("answers") : parsed.answers;
        List<String> reverted = parsed.error != null ? List.of()
                : unexplainedChanges(blind.getJSONArray("answers"), parsed.answers);
        if (!reverted.isEmpty()) settled = keepBlind(blind.getJSONArray("answers"), parsed.answers, reverted);
        JSONObject record = new JSONObject(true);
        record.put("memberId", member.getId());
        record.put("memberName", member.getMemberName());
        record.put("skipped", false);
        record.put("fallback", parsed.error != null);
        if (parsed.error != null) record.put("reason", parsed.error);
        if (!reverted.isEmpty()) record.put("revertedToBlind", reverted);
        record.put("answers", settled);
        if (rewriteReason != null) record.put("rewriteReason", rewriteReason);
        return save(meetingId, INFORMED, member.getId(), epoch, record);
    }

    /** Probability changes this large (on any interval) count as a change that needs a reason. */
    private static final double UNEXPLAINED_PROBABILITY_SHIFT = 0.10;

    /** Questions whose settled answer differs from the blind one without a changeReason. */
    private static List<String> unexplainedChanges(JSONArray blind, JSONArray settled) {
        Map<String, JSONObject> before = new HashMap<>();
        for (Object item : blind) before.put(((JSONObject) item).getString("questionId"), (JSONObject) item);
        List<String> unexplained = new ArrayList<>();
        for (Object item : settled) {
            JSONObject after = (JSONObject) item;
            JSONObject earlier = before.get(after.getString("questionId"));
            if (earlier == null || !blank(after.getString("changeReason"))) continue;
            boolean changed;
            JSONObject probabilities = after.getJSONObject("probabilities");
            if (probabilities != null && earlier.getJSONObject("probabilities") != null) {
                changed = false;
                for (String id : probabilities.keySet()) {
                    double shift = Math.abs(probabilities.getDoubleValue(id)
                            - earlier.getJSONObject("probabilities").getDoubleValue(id));
                    if (shift >= UNEXPLAINED_PROBABILITY_SHIFT - 1e-9) changed = true;
                }
            } else {
                changed = !Objects.equals(after.getString("optionId"), earlier.getString("optionId"));
            }
            if (changed) unexplained.add(after.getString("questionId"));
        }
        return unexplained;
    }

    private static JSONArray keepBlind(JSONArray blind, JSONArray settled, List<String> questionIds) {
        Map<String, Object> before = new HashMap<>();
        for (Object item : blind) before.put(((JSONObject) item).getString("questionId"), item);
        JSONArray merged = new JSONArray();
        for (Object item : settled) {
            String questionId = ((JSONObject) item).getString("questionId");
            merged.add(questionIds.contains(questionId) ? before.get(questionId) : item);
        }
        return merged;
    }

    /** One line per answered question: the option or the probabilities, then the reasons' text. */
    private static String choicesText(JSONObject answer, JSONObject card, JSONObject outcomeQuestion) {
        StringBuilder sb = new StringBuilder();
        Map<String, JSONObject> questions = new HashMap<>();
        for (Object item : card.getJSONArray("subQuestions")) questions.put(((JSONObject) item).getString("id"), (JSONObject) item);
        if (outcomeQuestion != null) questions.put(outcomeQuestion.getString("id"), outcomeQuestion);
        for (Object item : answer.getJSONArray("answers")) {
            JSONObject choice = (JSONObject) item;
            JSONObject question = questions.get(choice.getString("questionId"));
            sb.append(choice.getString("questionId"));
            if (question != null) sb.append(" ").append(question.getString("title"));
            JSONObject probabilities = choice.getJSONObject("probabilities");
            if (probabilities != null) {
                List<String> parts = new ArrayList<>();
                for (String id : probabilities.keySet()) {
                    String label = question == null ? id : optionLabel(question, id);
                    parts.add(label + " " + Math.round(probabilities.getDoubleValue(id) * 100) + "%");
                }
                sb.append("：").append(String.join(" / ", parts));
            } else {
                sb.append("：").append(question == null ? choice.getString("optionId") : optionLabel(question, choice.getString("optionId")));
            }
            JSONArray reasons = choice.getJSONArray("reasons");
            List<String> texts = new ArrayList<>();
            for (int i = 0; reasons != null && i < reasons.size(); i++) texts.add(reasons.getJSONObject(i).getString("text"));
            if (!texts.isEmpty()) sb.append("（理由：").append(String.join("；", texts)).append("）");
            sb.append("\n");
        }
        return sb.toString();
    }

    private static String parentChoicesText(JSONObject review, String memberName, JSONObject card) {
        Set<String> wanted = new HashSet<>();
        for (Object item : card.getJSONArray("subQuestions")) wanted.add(((JSONObject) item).getString("id"));
        wanted.add("OUTCOME");
        for (Object item : review.getJSONArray("parentAnswers")) {
            JSONObject answer = (JSONObject) item;
            if (!memberName.equals(answer.getString("memberName")) || answer.getBooleanValue("skipped")) continue;
            JSONObject kept = new JSONObject(true);
            JSONArray choices = new JSONArray();
            for (Object choice : answer.getJSONArray("answers")) {
                if (wanted.contains(((JSONObject) choice).getString("questionId"))) choices.add(choice);
            }
            kept.put("answers", choices);
            String text = choicesText(kept, review.getJSONObject("parentCard"), review.getJSONObject("parentOutcomeQuestion"));
            JSONObject outcome = review.getJSONObject("parentOutcomeQuestion");
            return text + (outcome == null ? "" : "（上一版结果题以 " + outcome.getString("baseDate") + " 为起点、展望 "
                    + outcome.getIntValue("horizonTradingDays") + " 个交易日；本次结果题的起点和区间已按今天重算）\n");
        }
        return "上一版没有你的有效作答。\n";
    }

    private static String parentCruxesText(JSONObject review, JSONObject card) {
        JSONObject cruxes = review.getJSONObject("parentCruxes");
        StringBuilder sb = new StringBuilder();
        for (Object item : card.getJSONArray("subQuestions")) {
            String id = ((JSONObject) item).getString("id");
            if (cruxes != null && !blank(cruxes.getString(id))) sb.append(id).append("：").append(cruxes.getString(id)).append("\n");
        }
        return sb.length() == 0 ? "" : "【上一版写下的关键分歧点】\n" + sb;
    }

    private static String newInformationText(JSONArray facts) {
        StringBuilder sb = new StringBuilder();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            if (fact.getBooleanValue("reviewNew")) sb.append(fact.getString("id")).append(" ").append(fact.getString("statement")).append("\n");
        }
        return sb.length() == 0 ? "" : "【自上一版以来的新情况】\n" + sb;
    }

    /** A tracking item reported a key change: the meeting is marked as worth a review, with the latest note. */
    public void suggestReview(Long meetingId, Long trackingItemId, String title, String note) {
        JSONObject hint = new JSONObject(true);
        hint.put("kind", "TRACKING");
        hint.put("trackingItemId", trackingItemId);
        hint.put("text", "追踪项「" + title + "」有关键变化" + (blank(note) ? "" : "：" + note.trim()));
        hint.put("at", new Date());
        long memberId = trackingItemId == null ? -1L : trackingItemId;
        AiMeetingV2Record existing = recordMapper.selectOne(meetingId, REVIEW_HINT, memberId);
        if (existing != null) {
            recordMapper.updatePayload(existing.getId(), hint.toJSONString());
        } else {
            save(meetingId, REVIEW_HINT, memberId, null, hint);
        }
    }

    /**
     * A cheap stamp of everything the view shows: the stored records plus research still in progress. The page
     * polls this and fetches the full view only when it changes.
     */
    public String version(Long meetingId) {
        Map<Long, JSONObject> live = liveResearch.get(meetingId);
        return recordMapper.selectVersion(meetingId) + "-" + (live == null ? 0 : JSON.toJSONString(live).hashCode());
    }

    /** Large prompt snapshots are read on demand, separately from the polled view. */
    public JSONObject reestimateInput(Long meetingId, Long memberId, int round) {
        if (round != 1 && round != 2) throw new IllegalArgumentException("复估轮次只能是 1 或 2");
        JSONObject stored = loadObject(meetingId, round == 1 ? REESTIMATE_INPUT : REESTIMATE_INPUT + SECOND_ROUND, memberId);
        JSONObject result = stored == null ? new JSONObject(true) : stored;
        result.put("recorded", stored != null);
        if (stored == null) result.put("message", "未记录");
        // Persistence omits null map values; the API keeps the absent red team explicit.
        JSONObject summary = result.getJSONObject("summary");
        if (summary != null && !summary.containsKey("redTeam")) summary.put("redTeam", null);
        return result;
    }

    public List<AiMeetingV2ModelCall> modelCalls(Long meetingId, Long memberId, String stage) {
        return modelCallService == null ? List.of() : modelCallService.modelCalls(meetingId, memberId, stage);
    }

    public RoundtableV2ViewVO view(Long meetingId) {
        RoundtableV2ViewVO view = new RoundtableV2ViewVO();
        view.setDiscussionMode(isCruxMode(meetingId) ? "CRUX" : "CARD");
        List<AiMeetingV2Record> stored = recordMapper.selectByMeetingId(meetingId);
        if (stored == null) return view;
        for (AiMeetingV2Record record : stored) {
            if (ISSUE_CARD.equals(record.getKind())) view.setIssueCard(JSON.parseObject(record.getPayload()));
            else if (CARD_GATE.equals(record.getKind())) view.setCardGate(JSON.parseObject(record.getPayload()));
            else if (FACT_BASE.equals(record.getKind())) view.setFacts(JSON.parseArray(record.getPayload()));
            else if (ANSWER.equals(record.getKind())) view.getAnswers().add(JSON.parseObject(record.getPayload()));
            else if (record.getKind().matches("PEER_REVIEW_[ME]\\d+")) view.getPeerReviews().add(JSON.parseObject(record.getPayload()));
            else if (CruxPeerDiscussion.RESPONSE.equals(record.getKind())) view.getPeerResponses().add(JSON.parseObject(record.getPayload()));
            else if (CruxPeerDiscussion.ESTIMATE.equals(record.getKind())) view.getPeerReestimates().add(JSON.parseObject(record.getPayload()));
            else if (record.getKind().matches("PEER_REPLY_(?:[ME]\\d+|R)")) view.getPeerReplies().add(JSON.parseObject(record.getPayload()));
            else if (CruxPeerDiscussion.RED_TEAM.equals(record.getKind())) view.setRedTeam(JSON.parseObject(record.getPayload()));
            else if (RESULT.equals(record.getKind())) view.setResult(JSON.parseObject(record.getPayload()));
            else if (AGENDA.equals(record.getKind())) view.setAgenda(JSON.parseObject(record.getPayload()));
            else if (record.getKind().startsWith(SECOND_CROSS_EXAM)) view.getSecondCrossExams().add(JSON.parseObject(record.getPayload()));
            else if (record.getKind().startsWith(CROSS_EXAM)) view.getCrossExams().add(JSON.parseObject(record.getPayload()));
            else if (RED_TEAM.equals(record.getKind())) view.setRedTeam(JSON.parseObject(record.getPayload()));
            else if ((FINAL_ANSWER + SECOND_ROUND).equals(record.getKind())) view.getSecondFinalAnswers().add(JSON.parseObject(record.getPayload()));
            else if (FINAL_ANSWER.equals(record.getKind())) view.getFinalAnswers().add(JSON.parseObject(record.getPayload()));
            else if (CLASSIFY.equals(record.getKind())) view.setClassification(JSON.parseObject(record.getPayload()));
            else if (TOP_UP.equals(record.getKind())) view.setTopUp(JSON.parseObject(record.getPayload()));
            else if (OUTCOME.equals(record.getKind())) view.setOutcomeQuestion(JSON.parseObject(record.getPayload()));
            else if (SOLO.equals(record.getKind())) view.setSolo(JSON.parseObject(record.getPayload()));
            else if (RESEARCH.equals(record.getKind())) view.getResearch().add(JSON.parseObject(record.getPayload()));
            else if (record.getKind().startsWith(HUMAN)) view.getInterventions().add(JSON.parseObject(record.getPayload()));
            else if (record.getKind().startsWith(LEDGER_MARK)) view.getLedgerMarks().add(JSON.parseObject(record.getPayload()));
            else if (record.getKind().startsWith(FACT_CHECK)) view.getFactChecks().add(JSON.parseObject(record.getPayload()));
            else if (SOURCE_CHECK.equals(record.getKind())) view.setSourceCheck(JSON.parseObject(record.getPayload()));
            else if (REVIEW_SOURCE.equals(record.getKind())) view.setReview(JSON.parseObject(record.getPayload()));
            else if (REVIEW_CHILD.equals(record.getKind())) view.getReviews().add(JSON.parseObject(record.getPayload()));
            else if (INFORMED.equals(record.getKind())) view.getInformedAnswers().add(JSON.parseObject(record.getPayload()));
            else if (REVIEW_HINT.equals(record.getKind())) view.getReviewHints().add(JSON.parseObject(record.getPayload()));
            else if (RoundtableV2OutcomeJudge.OUTCOME_JUDGEMENT.equals(record.getKind())) {
                view.setOutcomeJudgement(JSON.parseObject(record.getPayload()));
            }
        }
        if (view.getCardGate() != null) {
            view.getCardGate().put("pending", cardConfirmationPending(view.getCardGate(), view.getIssueCard()));
        }
        for (AiMeetingV2Record record : stored) {
            String kind = record.getKind();
            if (!kind.startsWith("PEER_") || !kind.endsWith("_ERROR")) continue;
            String stageKind = kind.substring(0, kind.length() - "_ERROR".length());
            if (recordMapper.selectOne(meetingId, stageKind, record.getMemberId()) != null) continue;
            JSONObject failure = JSON.parseObject(record.getPayload());
            if (stageKind.startsWith(CruxPeerDiscussion.REVIEW)) view.getPeerReviews().add(failure);
            else if (CruxPeerDiscussion.RESPONSE.equals(stageKind)) view.getPeerResponses().add(failure);
            else if (CruxPeerDiscussion.ESTIMATE.equals(stageKind)) view.getPeerReestimates().add(failure);
            else if (stageKind.startsWith(CruxPeerDiscussion.REPLY)) view.getPeerReplies().add(failure);
            else if (CruxPeerDiscussion.RED_TEAM.equals(stageKind)) view.setRedTeam(failure);
        }
        // Finished records win over live snapshots, then checkpoints recover any remaining members.
        Set<Long> shown = new HashSet<>();
        for (Object item : view.getResearch()) shown.add(((JSONObject) item).getLong("memberId"));
        Map<Long, JSONObject> live = liveResearch.get(meetingId);
        if (live != null) {
            for (Map.Entry<Long, JSONObject> entry : live.entrySet()) {
                if (shown.add(entry.getKey())) view.getResearch().add(entry.getValue());
            }
        }
        for (AiMeetingV2Record record : stored) {
            if (!RESEARCH_PROGRESS.equals(record.getKind()) || shown.contains(record.getMemberId())) continue;
            ResearchProgress progress = ResearchProgress.from(JSON.parseObject(record.getPayload(), Feature.OrderedField));
            if (progress == null) continue;
            AiMeetingMember member = memberMapper.selectById(record.getMemberId());
            if (member == null) continue;
            view.getResearch().add(progress.toResearchRecord(member));
            shown.add(record.getMemberId());
        }
        // The fact list shows every fact: the shared base, what the user added, then each member's research.
        for (Object item : view.getInterventions()) {
            JSONArray fromUser = ((JSONObject) item).getJSONArray("facts");
            if (fromUser != null) view.getFacts().addAll(fromUser);
        }
        for (Object item : view.getResearch()) {
            JSONArray own = ((JSONObject) item).getJSONArray("facts");
            if (own != null) view.getFacts().addAll(own);
        }
        JSONObject checks = effectiveSourceChecks(view);
        view.setFacts(withChallengeChecks(view.getFacts(), checks, view.getInterventions()));
        if (view.getTopUp() != null && view.getTopUp().getJSONArray("added") != null) {
            view.getTopUp().put("added", withChallengeChecks(view.getTopUp().getJSONArray("added"), checks, view.getInterventions()));
        }
        if (view.getRedTeam() == null && "CRUX".equals(view.getDiscussionMode())) {
            JSONObject mode = loadObject(meetingId, MEETING_MODE, MEETING_LEVEL);
            view.setRedTeam(CruxPeerDiscussion.redTeamState(mode.getString("redTeamModelType")));
        }
        CruxPeerDiscussion.project(meetingId, view);
        return view;
    }

    private static JSONObject effectiveSourceChecks(RoundtableV2ViewVO view) {
        Map<String, JSONObject> checks = new LinkedHashMap<>();
        JSONArray stageChecks = view.getSourceCheck() == null ? null : view.getSourceCheck().getJSONArray("checks");
        for (Object raw : stageChecks == null ? new JSONArray() : stageChecks) {
            JSONObject check = (JSONObject) raw;
            checks.put(check.getString("factId"), check);
        }
        for (Object raw : view.getInterventions()) {
            JSONObject item = (JSONObject) raw;
            JSONObject check = item.getJSONObject("sourceCheck");
            if (CHALLENGE_FACT.equals(item.getString("type")) && APPLIED.equals(item.getString("status"))
                    && check != null && !CodexSourceVerifier.UNAVAILABLE.equals(check.getString("status"))) {
                checks.put(item.getString("factId"), check);
            }
        }
        JSONObject record = new JSONObject(true);
        record.put("checks", new JSONArray(new ArrayList<>(checks.values())));
        return record;
    }

    private static JSONArray withChallengeChecks(JSONArray facts, JSONObject checks, JSONArray interventions) {
        JSONArray merged = withSourceChecks(facts, checks);
        Map<String, JSONObject> latest = new HashMap<>();
        for (Object raw : interventions) {
            JSONObject item = (JSONObject) raw;
            if (CHALLENGE_FACT.equals(item.getString("type")) && APPLIED.equals(item.getString("status"))) {
                latest.put(item.getString("factId"), item.getJSONObject("sourceCheck"));
            }
        }
        for (Object raw : merged) {
            JSONObject fact = (JSONObject) raw;
            JSONObject check = latest.get(fact.getString("id"));
            if (check != null) fact.put("challengeCheck", check);
        }
        return merged;
    }

    /** Refresh only facts already visible to this member; other members' research stays private. */
    private JSONArray currentFacts(Long meetingId, JSONArray visible) {
        RoundtableV2ViewVO snapshot = view(meetingId);
        Set<String> challenged = new HashSet<>();
        for (Object raw : snapshot.getInterventions()) {
            JSONObject item = (JSONObject) raw;
            if (CHALLENGE_FACT.equals(item.getString("type")) && APPLIED.equals(item.getString("status"))) {
                challenged.add(item.getString("factId"));
            }
        }
        if (challenged.isEmpty()) return visible;
        JSONArray latest = viewFacts(snapshot);
        Set<String> visibleIds = factIds(visible);
        JSONArray refreshed = new JSONArray();
        for (Object raw : visible) {
            JSONObject fact = (JSONObject) raw;
            String id = fact.getString("id");
            if (challenged.contains(fact.getString("corrects"))) continue;
            if (!challenged.contains(id)) {
                refreshed.add(fact);
                continue;
            }
            JSONObject replacement = findFact(snapshot, id);
            refreshed.add(replacement == null ? fact : replacement);
        }
        for (Object raw : latest) {
            JSONObject fact = (JSONObject) raw;
            String original = fact.getString("corrects");
            if (challenged.contains(original) && visibleIds.contains(original)) refreshed.add(fact);
        }
        return refreshed;
    }

    public void deleteByMeetingId(Long meetingId) {
        liveResearch.remove(meetingId);
        if (modelCallService != null) modelCallService.deleteByMeetingId(meetingId);
        recordMapper.deleteByMeetingId(meetingId);
    }

    /** A restart runs the meeting again from its issue card; a review keeps the input it was opened with. */
    public void clearForRestart(Long meetingId) {
        liveResearch.remove(meetingId);
        recordMapper.deleteByMeetingIdExceptKinds(meetingId, List.of(REVIEW_SOURCE, CARD_GATE, MEETING_MODE));
        AiMeetingV2Record gate = recordMapper.selectOne(meetingId, CARD_GATE, MEETING_LEVEL);
        if (gate != null) {
            JSONObject reset = new JSONObject(true);
            reset.put("enabled", JSON.parseObject(gate.getPayload()).getBooleanValue("enabled"));
            recordMapper.updatePayload(gate.getId(), reset.toJSONString());
        }
    }

    public void enableCardGate(Long meetingId) {
        JSONObject gate = new JSONObject(true);
        gate.put("enabled", true);
        save(meetingId, CARD_GATE, MEETING_LEVEL, 0L, gate);
    }

    public void enableCruxMode(Long meetingId) {
        enableCruxMode(meetingId, List.of());
    }

    public void enableCruxMode(Long meetingId, List<String> externalReviewerModelTypes) {
        enableCruxMode(meetingId, externalReviewerModelTypes, "");
    }

    public void enableCruxMode(Long meetingId, List<String> externalReviewerModelTypes, String redTeamModelType) {
        JSONObject mode = new JSONObject(true);
        mode.put("discussionMode", "CRUX");
        mode.put("externalReviewerModelTypes", externalReviewerModelTypes == null ? List.of() : externalReviewerModelTypes);
        mode.put("redTeamModelType", redTeamModelType == null ? "" : redTeamModelType.strip());
        save(meetingId, MEETING_MODE, MEETING_LEVEL, 0L, mode);
    }

    private boolean isCruxMode(Long meetingId) {
        JSONObject mode = loadObject(meetingId, MEETING_MODE, MEETING_LEVEL);
        return mode != null && "CRUX".equals(mode.getString("discussionMode"));
    }

    public boolean isCardConfirmationPending(Long meetingId) {
        return cardConfirmationPending(loadObject(meetingId, CARD_GATE, MEETING_LEVEL),
                loadObject(meetingId, ISSUE_CARD, MEETING_LEVEL));
    }

    private static boolean cardConfirmationPending(JSONObject gate, JSONObject card) {
        return gate != null && gate.getBooleanValue("enabled") && gate.get("confirmedAt") == null && card != null;
    }

    @Transactional
    public void confirmIssueCard(Long meetingId, JSONObject request) {
        // Serialize confirmation with another confirmation or a restart.
        AiMeetingRoom room = roomMapper.selectByIdForUpdate(meetingId);
        AiMeetingV2Record gateRecord = recordMapper.selectOne(meetingId, CARD_GATE, MEETING_LEVEL);
        AiMeetingV2Record cardRecord = recordMapper.selectOne(meetingId, ISSUE_CARD, MEETING_LEVEL);
        JSONObject gate = gateRecord == null ? null : JSON.parseObject(gateRecord.getPayload());
        JSONObject original = cardRecord == null ? null : JSON.parseObject(cardRecord.getPayload());
        if (room == null || !MeetingStatusEnum.PAUSED.getCode().equals(room.getStatus())
                || !cardConfirmationPending(gate, original)) {
            throw new IllegalStateException("没有待确认的问题卡");
        }
        JSONObject confirmed = JSON.parseObject(original.toJSONString());
        if (request != null && request.containsKey("card")) {
            JSONObject edited;
            String error;
            try {
                edited = request.getJSONObject("card");
                error = validateIssueCard(edited);
            } catch (RuntimeException malformed) {
                throw new IllegalArgumentException("问题卡不合格：不是有效的问题卡结构");
            }
            if (error != null) throw new IllegalArgumentException("问题卡不合格：" + error);
            // Only editable fields cross this boundary; domain metadata and the outcome stay intact.
            JSONArray questions = new JSONArray();
            Map<String, JSONObject> originals = cardItemsById(original.getJSONArray("subQuestions"));
            JSONArray editedQuestions = edited.getJSONArray("subQuestions");
            for (int i = 0; i < editedQuestions.size(); i++) {
                JSONObject question = editedQuestions.getJSONObject(i);
                JSONObject before = originals.get(question.getString("id"));
                JSONObject next = before == null ? new JSONObject(true) : JSON.parseObject(before.toJSONString());
                next.put("id", question.getString("id"));
                next.put("title", question.getString("title"));
                JSONArray options = new JSONArray();
                Map<String, JSONObject> oldOptions = cardItemsById(before == null ? null : before.getJSONArray("options"));
                JSONArray editedOptions = question.getJSONArray("options");
                for (int j = 0; j < editedOptions.size(); j++) {
                    JSONObject option = editedOptions.getJSONObject(j);
                    JSONObject oldOption = oldOptions.get(option.getString("id"));
                    JSONObject value = oldOption == null ? new JSONObject(true) : JSON.parseObject(oldOption.toJSONString());
                    value.put("id", option.getString("id"));
                    value.put("label", option.getString("label"));
                    options.add(value);
                }
                next.put("options", options);
                questions.add(next);
            }
            confirmed.put("subQuestions", questions);
            confirmed.put("evidenceQuestions", edited.getJSONArray("evidenceQuestions") == null
                    ? new JSONArray() : edited.getJSONArray("evidenceQuestions"));
        }
        gate.put("originalCard", original);
        gate.put("confirmedAt", System.currentTimeMillis());
        gate.put("changeCount", cardChangeCount(original, confirmed));
        recordMapper.updatePayload(cardRecord.getId(), confirmed.toJSONString());
        recordMapper.updatePayload(gateRecord.getId(), gate.toJSONString());
    }

    private static Map<String, JSONObject> cardItemsById(JSONArray items) {
        Map<String, JSONObject> indexed = new LinkedHashMap<>();
        if (items != null) for (Object raw : items) {
            JSONObject item = (JSONObject) raw;
            indexed.put(item.getString("id"), item);
        }
        return indexed;
    }

    private static int cardChangeCount(JSONObject original, JSONObject edited) {
        int changes = cardItemChanges(original.getJSONArray("subQuestions"), edited.getJSONArray("subQuestions"), true);
        JSONArray before = original.getJSONArray("evidenceQuestions");
        JSONArray after = edited.getJSONArray("evidenceQuestions");
        if (before == null) before = new JSONArray();
        if (after == null) after = new JSONArray();
        // Insertions and removals count once instead of shifting every later evidence question.
        int[][] distance = new int[before.size() + 1][after.size() + 1];
        for (int i = 0; i <= before.size(); i++) distance[i][0] = i;
        for (int j = 0; j <= after.size(); j++) distance[0][j] = j;
        for (int i = 1; i <= before.size(); i++) for (int j = 1; j <= after.size(); j++) {
            int replacement = Objects.equals(before.get(i - 1), after.get(j - 1)) ? 0 : 1;
            distance[i][j] = Math.min(distance[i - 1][j - 1] + replacement,
                    Math.min(distance[i - 1][j] + 1, distance[i][j - 1] + 1));
        }
        return changes + distance[before.size()][after.size()];
    }

    private static int cardItemChanges(JSONArray before, JSONArray after, boolean questions) {
        Map<String, JSONObject> originals = cardItemsById(before);
        Map<String, JSONObject> edits = cardItemsById(after);
        Set<String> ids = new HashSet<>(originals.keySet());
        ids.addAll(edits.keySet());
        int changes = 0;
        for (String id : ids) {
            JSONObject oldItem = originals.get(id);
            JSONObject newItem = edits.get(id);
            if (oldItem == null || newItem == null) {
                changes++;
                continue;
            }
            String field = questions ? "title" : "label";
            if (!Objects.equals(oldItem.getString(field), newItem.getString(field))) changes++;
            if (questions) changes += cardItemChanges(oldItem.getJSONArray("options"), newItem.getJSONArray("options"), false);
        }
        return changes;
    }

    private void runStages(Long meetingId, Long epoch) {
        AiMeetingRoom room = activeRoom(meetingId, epoch);
        if (room == null) return;
        validateSearchConfiguration();
        JSONObject card = issueCard(meetingId, epoch, room);
        if (activeRoom(meetingId, epoch) == null) return;
        if (isCardConfirmationPending(meetingId)) throw new Blocked(CARD_GATE_REASON);
        JSONArray facts = factBase(meetingId, epoch, card);
        if (facts == null) return;
        JSONObject reviewSource = loadObject(meetingId, REVIEW_SOURCE, MEETING_LEVEL);
        boolean isReview = reviewSource != null;
        card = withOutcome(card, loadObject(meetingId, OUTCOME, MEETING_LEVEL));
        boolean crux = isCruxMode(meetingId);
        if (crux) requirePriceOutcome(card);
        List<AiMeetingMember> members = memberMapper.selectByMeetingId(meetingId);
        Map<Long, AiMeetingMember> membersById = new LinkedHashMap<>();
        JSONArray answers = new JSONArray();
        List<JSONObject> unsettled = new ArrayList<>();
        // Every fact found so far: the shared base, then each member's own research in member order.
        JSONArray pool = new JSONArray();
        facts = concat(facts, appliedInterventionFacts(meetingId));
        pool.addAll(facts);
        JSONObject boundary = interventionBoundary("base", null, "共享底稿完成之后");
        for (AiMeetingMember member : members) {
            if (activeRoom(meetingId, epoch) == null) return;
            membersById.put(member.getId(), member);
            // What the user added so far is shared with every member who has not answered yet.
            ResearchProgress progress = loadProgress(meetingId, member.getId());
            JSONObject beforeResearch = progress != null && loadObject(meetingId, RESEARCH, member.getId()) == null
                    ? progress.boundary(member) : boundary;
            JSONArray fromUser = loadObject(meetingId, ANSWER, member.getId()) != null ? new JSONArray()
                    : applyInterventions(meetingId, epoch, card, pool, membersById, false, beforeResearch);
            facts.addAll(fromUser);
            pool.addAll(fromUser);
            // A review starts from everything the parent found plus the new information; members do not research.
            JSONObject research = isReview ? researchRecord(member, new JSONArray(), new JSONArray(), List.of())
                    : research(meetingId, epoch, card, facts, pool, member);
            if (research == null) return;
            pool.addAll(research.getJSONArray("facts"));
            JSONObject answer = crux
                    ? cruxAnswer(meetingId, epoch, card, visibleFacts(facts, pool, research), member)
                    : answer(meetingId, epoch, card, visibleFacts(facts, pool, research), member);
            if (answer.getBooleanValue(UNSETTLED)) unsettled.add(answer);
            answers.add(answer);
            boundary = interventionBoundary("blind", member, member.getMemberName() + "背靠背作答之后");
        }
        settleSkipped(meetingId, epoch, answers, unsettled);
        if (crux) {
            finishCrux(meetingId, epoch, card, facts, pool, members, answers);
            return;
        }
        // From the cross-examination on, everyone works from every fact anyone found.
        facts = pool;
        if (isReview) {
            JSONArray informed = new JSONArray();
            for (Object item : answers) {
                JSONObject blind = (JSONObject) item;
                if (blind.getBooleanValue("skipped")) {
                    informed.add(blind);
                    continue;
                }
                if (activeRoom(meetingId, epoch) == null) return;
                informed.add(informedAnswer(meetingId, epoch, card, facts, membersById.get(blind.getLong("memberId")),
                        blind, reviewSource));
                AiMeetingMember member = membersById.get(blind.getLong("memberId"));
                boundary = interventionBoundary("informed", member, member.getMemberName() + "对照作答之后");
            }
            answers = informed;
        }
        facts.addAll(applyInterventions(meetingId, epoch, card, facts, membersById, true, boundary));
        if (activeRoom(meetingId, epoch) == null) return;
        JSONArray firstCrossExams = new JSONArray();
        JSONArray finalAnswers = deliberate(meetingId, epoch, 1, card, facts, answers, membersById, null, firstCrossExams,
                "", false);
        if (finalAnswers == null) return;

        JSONArray remaining = summarize(card, finalAnswers).getJSONArray("disputes");
        JSONObject classification = null;
        JSONObject topUp = null;
        JSONArray allFacts = facts;
        int loops = 1;
        if (!remaining.isEmpty()) {
            if (activeRoom(meetingId, epoch) == null) return;
            facts.addAll(applyInterventions(meetingId, epoch, card, facts, membersById, true,
                    interventionBoundary("r1", null, "第一轮匿名再估之后")));
            classification = classify(meetingId, epoch, CLASSIFY, card, facts, remaining, firstCrossExams);
            topUp = topUp(meetingId, epoch, card, facts, classification);
            if (topUp == null) return;
            allFacts = new JSONArray();
            allFacts.addAll(facts);
            allFacts.addAll(topUp.getJSONArray("added"));
        }
        JSONObject sourceCheck = sourceCheck(meetingId, epoch, card, allFacts, finalAnswers, firstCrossExams);
        if (sourceCheck == null) return;
        sourceCheck = appeals(meetingId, epoch, card, allFacts, finalAnswers, sourceCheck, membersById);
        if (sourceCheck == null) return;
        allFacts = withSourceChecks(allFacts, sourceCheck);
        // Disputes whose cited facts the source settled get a second round; so does any agreed answer whose
        // cited fact was corrected or whose cited gap was filled.
        Set<String> disputed = new LinkedHashSet<>();
        for (Object item : remaining) disputed.add(((JSONObject) item).getString("questionId"));
        Set<String> reopened = topUp == null ? new LinkedHashSet<>() : reopenedByEvidence(topUp);
        for (String questionId : questionsCiting(finalAnswers, changedFactIds(sourceCheck, false))) {
            if (disputed.contains(questionId)) reopened.add(questionId);
        }
        Set<String> agreedButChanged = questionsCiting(finalAnswers, changedFactIds(sourceCheck, true));
        agreedButChanged.removeAll(disputed);
        boolean consensusChanged = !agreedButChanged.isEmpty();
        if (!reopened.isEmpty() || consensusChanged) {
            JSONArray secondCrossExams = new JSONArray();
            JSONArray secondRound = deliberate(meetingId, epoch, 2, card, allFacts, finalAnswers, membersById,
                    reopened, secondCrossExams, sourceCheckNotes(sourceCheck, allFacts), consensusChanged);
            if (secondRound == null) return;
            finalAnswers = secondRound;
            loops = 2;
            // A dispute that split only in the second round was never sent to classification: classify those once.
            JSONArray unclassified = notYetClassified(summarize(card, finalAnswers).getJSONArray("disputes"), classification);
            if (!unclassified.isEmpty()) {
                if (activeRoom(meetingId, epoch) == null) return;
                classification = withLateClassification(classification, classify(meetingId, epoch, CLASSIFY + SECOND_ROUND,
                        card, allFacts, unclassified, concat(firstCrossExams, secondCrossExams)));
            }
        }
        JSONObject result = result(meetingId, epoch, card, allFacts, finalAnswers, answers, classification, topUp, loops);
        conclude(meetingId, epoch, card, allFacts, result);
    }

    /**
     * One deliberation round: agenda, paired cross-examination, (first round only) the consensus red team,
     * then the anonymous re-estimate. Returns the answers after the round, or null if the meeting stopped.
     * With nothing to cross-examine the round ends without a re-estimate, unless {@code reestimateAnyway}
     * (an agreed answer rested on a fact the source check changed).
     */
    private JSONArray deliberate(Long meetingId, Long epoch, int round, JSONObject card, JSONArray facts,
                                 JSONArray previous, Map<Long, AiMeetingMember> membersById,
                                 Set<String> onlyQuestions, JSONArray crossExamsOut, String roundNotes,
                                 boolean reestimateAnyway) {
        JSONObject agenda = agenda(meetingId, epoch, round, card, previous, onlyQuestions);
        JSONArray disputes = agenda.getJSONArray("disputes");
        for (int i = 0; i < disputes.size(); i++) {
            if (activeRoom(meetingId, epoch) == null) return null;
            String kind = (round == 1 ? CROSS_EXAM : SECOND_CROSS_EXAM) + (i + 1);
            crossExamsOut.add(crossExam(meetingId, epoch, kind, card, facts, disputes.getJSONObject(i), membersById));
        }
        JSONObject redTeam = null;
        if (agenda.getJSONObject("redTeam") != null) {
            if (activeRoom(meetingId, epoch) == null) return null;
            redTeam = redTeam(meetingId, epoch, card, facts, agenda.getJSONObject("redTeam"), membersById);
        }
        if (disputes.isEmpty() && redTeam == null && !reestimateAnyway) return previous;
        JSONObject boundary = interventionBoundary(round == 1 ? "debate" : "r2", null,
                round == 1 ? "第一轮交锋之后" : "第二轮交锋之后");
        boundary.put("beforeKind", "reestimate");
        JSONArray after = new JSONArray();
        String kind = round == 1 ? FINAL_ANSWER : FINAL_ANSWER + SECOND_ROUND;
        for (Object item : previous) {
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject before = (JSONObject) item;
            AiMeetingMember member = membersById.get(before.getLong("memberId"));
            if (loadObject(meetingId, kind, member.getId()) == null) {
                facts.addAll(applyInterventions(meetingId, epoch, card, facts, membersById, true, boundary));
            }
            if (activeRoom(meetingId, epoch) == null) return null;
            after.add(finalAnswer(meetingId, epoch, kind, card, facts, previous, crossExamsOut, redTeam,
                    before, member, roundNotes, humanNotes(meetingId)));
            boundary = interventionBoundary(round == 1 ? "r1" : "r2", member,
                    member.getMemberName() + "第 " + round + " 轮匿名再估之后");
        }
        return after;
    }

    // ---- P0 issue card ----

    private JSONObject issueCard(Long meetingId, Long epoch, AiMeetingRoom room) {
        JSONObject stored = loadObject(meetingId, ISSUE_CARD, MEETING_LEVEL);
        if (stored != null) return stored;
        JSONObject review = loadObject(meetingId, REVIEW_SOURCE, MEETING_LEVEL);
        if (review != null) return save(meetingId, ISSUE_CARD, MEETING_LEVEL, epoch, reviewCard(review));
        String model = orchestrator.resolveMeetingModelType(meetingId);
        String system = "你是中立的会议主持人，只负责把议题拆成可以选边的子问题并列出取证题，"
                + "不表达立场、不打分。只输出 JSON。";
        String asOf = LocalDate.now(MARKET_ZONE).toString();
        String prompt = issueCardPrompt(room, asOf, domainHints(), domainFields());
        String error;
        JSONObject card;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.ISSUE_CARD)) {
            String reply = strictCall(model, system, prompt);
            card = parseObject(reply);
            error = validateIssueCard(card);
            if (error != null) {
                reply = strictCall(model, system, prompt + "\n\n【上一版问题卡不合格】" + error
                        + "。请按要求重新输出完整 JSON。", true);
                card = parseObject(reply);
                error = validateIssueCard(card);
            }
        }
        if (error != null) throw new Blocked("问题卡不合格：" + error);
        JSONObject normalized = new JSONObject(true);
        normalized.put("topic", firstNonBlank(card.getString("topic"), room.getTitle()));
        normalized.put("horizon", card.getString("horizon"));
        int horizonDays = card.getIntValue("horizonTradingDays");
        normalized.put("horizonTradingDays", horizonDays >= 20 && horizonDays <= 250
                ? horizonDays : DEFAULT_HORIZON_TRADING_DAYS);
        normalized.put("asOf", asOf);
        normalized.put("subQuestions", card.getJSONArray("subQuestions"));
        JSONArray evidenceQuestions = card.getJSONArray("evidenceQuestions");
        normalized.put("evidenceQuestions", evidenceQuestions == null ? new JSONArray() : evidenceQuestions);
        normalized.put("referenceClass", card.get("referenceClass"));
        for (MeetingDomain domain : domains()) domain.normalizeIssueCard(card, normalized);
        return save(meetingId, ISSUE_CARD, MEETING_LEVEL, epoch, normalized);
    }

    private static String issueCardPrompt(AiMeetingRoom room, String asOf, String domainHints, String domainFields) {
        StringBuilder sb = new StringBuilder();
        sb.append("【议题】").append(room.getTitle()).append("\n");
        if (room.getDescription() != null && !room.getDescription().isBlank()) {
            sb.append("【背景】").append(room.getDescription()).append("\n");
        }
        if (room.getProjectContext() != null && !room.getProjectContext().isBlank()) {
            sb.append("【项目背景】").append(room.getProjectContext()).append("\n");
        }
        sb.append("【截至日期】").append(asOf).append("\n\n");
        sb.append("请把议题拆成 2–4 个子问题（推动结论的关键驱动因素），每个子问题给 2–4 个互斥选项，")
                .append("选项要能让议员明确选边。不要设置“信息不足”“难以判断”之类的选项：")
                .append("证据不足时由议员在理由里说明，程序会标出证据不足的共识。\n");
        sb.append("再列出不超过 8 道需要联网核实的取证题，每题只问一个可以核实的事实，多空两方面都要覆盖；")
                .append("只问截至日期前已经公开的信息，不要问尚未发布的数据（例如还没披露的财报）。\n")
                .append(QUESTION_TYPES).append("\n").append(EvidenceCaliber.QUESTION_HINT);
        sb.append("如果有合适的参照类（过去的类似情况），写在 referenceClass，否则写 null。\n");
        sb.append(domainHints);
        sb.append("把展望期折算成交易日数写在 horizonTradingDays（20–250，三个月约 60）。\n");
        sb.append("只输出 JSON：{\"topic\":\"\",\"horizon\":\"\",\"horizonTradingDays\":60,\"subQuestions\":[{\"id\":\"Q1\",\"title\":\"\",")
                .append("\"options\":[{\"id\":\"A\",\"label\":\"\"}]}],\"evidenceQuestions\":[")
                .append(EvidenceCaliber.QUESTION_FORMAT).append("],\"referenceClass\":null")
                .append(domainFields).append("}");
        return sb.toString();
    }

    static String validateIssueCard(JSONObject card) {
        if (card == null) return "不是 JSON 对象";
        JSONArray subQuestions = card.getJSONArray("subQuestions");
        if (subQuestions == null || subQuestions.size() < 2 || subQuestions.size() > 4) {
            return "子问题必须是 2–4 个";
        }
        Set<String> questionIds = new HashSet<>();
        for (int i = 0; i < subQuestions.size(); i++) {
            JSONObject question = subQuestions.getJSONObject(i);
            if (question == null || blank(question.getString("id")) || blank(question.getString("title"))
                    || !questionIds.add(question.getString("id"))) {
                return "第 " + (i + 1) + " 个子问题缺少唯一的 id 或标题";
            }
            JSONArray options = question.getJSONArray("options");
            if (options == null || options.size() < 2 || options.size() > 4) {
                return "子问题 " + question.getString("id") + " 的选项必须是 2–4 个";
            }
            Set<String> optionIds = new HashSet<>();
            for (int j = 0; j < options.size(); j++) {
                JSONObject option = options.getJSONObject(j);
                if (option == null || blank(option.getString("id")) || blank(option.getString("label"))
                        || !optionIds.add(option.getString("id"))) {
                    return "子问题 " + question.getString("id") + " 的选项缺少唯一的 id 或说明";
                }
                if (NON_ANSWER_OPTION.matcher(option.getString("label")).find()) {
                    return "子问题 " + question.getString("id") + " 的选项「" + option.getString("label")
                            + "」不是一个可以选边的判断，不要设置信息不足、难以判断之类的选项";
                }
            }
        }
        JSONArray evidenceQuestions = card.getJSONArray("evidenceQuestions");
        if (evidenceQuestions != null) {
            if (evidenceQuestions.size() > 8) return "取证题不能超过 8 道";
            for (Object question : evidenceQuestions) {
                if (blank(EvidenceCaliber.questionText(EvidenceCaliber.request(question)))) return "取证题不能为空";
            }
        }
        return null;
    }

    // ---- P1 fact base ----

    /** Returns null when the meeting stopped while facts were being gathered. */
    private JSONArray factBase(Long meetingId, Long epoch, JSONObject card) {
        AiMeetingV2Record stored = recordMapper.selectOne(meetingId, FACT_BASE, MEETING_LEVEL);
        if (stored != null) return JSON.parseArray(stored.getPayload());
        String asOf = card.getString("asOf");
        JSONArray facts = new JSONArray();
        int verified = 0;
        int provisional = 0;
        int gaps = 0;
        // The domain's structured source comes first; reviewed search covers what it cannot.
        MeetingDomain domain = domainFor(card);
        if (domain != null) {
            MeetingDomain.DomainEvidence evidence = domain.evidence(card);
            if (evidence.outcomeQuestion != null) save(meetingId, OUTCOME, MEETING_LEVEL, epoch, evidence.outcomeQuestion);
            for (JSONObject structured : evidence.facts) {
                String tier = structured.getString("tier");
                JSONObject fact = new JSONObject(true);
                fact.put("id", "G".equals(tier) ? "G-" + (++gaps) : "F-" + (++verified));
                fact.putAll(structured);
                facts.add(fact);
            }
        }
        JSONObject review = loadObject(meetingId, REVIEW_SOURCE, MEETING_LEVEL);
        if (review != null) {
            int[] next = {verified, provisional, gaps};
            addReviewFacts(facts, review, next);
            verified = next[0];
            provisional = next[1];
            gaps = next[2];
        }
        if (neonOn()) {
            if (activeRoom(meetingId, epoch) == null) return null;
            List<String> questions = new ArrayList<>();
            for (Object item : card.getJSONArray("evidenceQuestions")) questions.add(EvidenceCaliber.request(item));
            int[] next = {verified, provisional, gaps};
            for (JSONArray found : neonSearch(meetingId, null, card, questions, null, next)) facts.addAll(found);
            return save(meetingId, FACT_BASE, MEETING_LEVEL, epoch, facts);
        }
        for (Object item : card.getJSONArray("evidenceQuestions")) {
            if (activeRoom(meetingId, epoch) == null) return null;
            String question = EvidenceCaliber.request(item);
            MeetingReviewedEvidenceService.ReviewedEvidence evidence;
            try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.EVIDENCE_SEARCH)) {
                evidence = resolveEvidence(meetingId, asOf, question);
            } catch (MeetingReviewedEvidenceService.EvidenceRejected rejected) {
                facts.add(gapFact(++gaps, question, rejected.getMessage()));
                continue;
            }
            JSONArray claims = evidence.packet.getJSONArray("claims");
            JSONArray candidates = evidence.packet.getJSONArray("provisionalClaims");
            boolean any = false;
            for (int i = 0; claims != null && i < claims.size(); i++) {
                facts.add(fact("F-" + (++verified), "F", question, claims.getJSONObject(i)));
                any = true;
            }
            for (int i = 0; candidates != null && i < candidates.size(); i++) {
                facts.add(fact("L-" + (++provisional), "L", question, candidates.getJSONObject(i)));
                any = true;
            }
            if (!any) facts.add(gapFact(++gaps, question, "N8N_" + evidence.packet.getString("status")));
        }
        return save(meetingId, FACT_BASE, MEETING_LEVEL, epoch, facts);
    }

    /**
     * An outage of the search service (review error, unknown outcome, HTTP error) is never recorded as "not
     * found": the question is re-asked after a wait, then the meeting pauses and a resume searches it again.
     * Only if it still fails after a resume is it given up as a gap. "Searched but not verified" is a gap at once.
     */
    private MeetingReviewedEvidenceService.ReviewedEvidence resolveEvidence(Long meetingId, String asOf,
                                                                            String question) {
        for (int attempt = 0; ; attempt++) {
            try {
                return resolveEvidenceOnce(meetingId, asOf, question);
            } catch (MeetingReviewedEvidenceService.EvidenceRejected rejected) {
                String code = rejected.getMessage();
                if ("REVIEWED_SEARCH_DISABLED".equals(code) || "REVIEWED_SEARCH_TOKEN_MISSING".equals(code)
                        || "API_SEARCH_MODEL_MISSING".equals(code)) {
                    throw new Blocked("审核搜索没有启用或配置不全（" + code + "），会议暂停");
                }
                // Waiting does not refill an account, and the question stays queued for the resume.
                if (MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED.equals(code)) {
                    throw new Blocked("检索 API 余额不足（" + code + "），会议暂停；充值后恢复会重新查询「" + question + "」");
                }
                if (!isSearchOutage(code)) throw rejected;
                if (attempt < evidenceRetryWaitsMs.length) {
                    pauseQuietly(evidenceRetryWaitsMs[attempt]);
                    continue;
                }
                MeetingReviewedSearchGap gap = reviewedSearchLedgerService.findOrCreateGap(
                        meetingId, FACT_BASE_ROUND, asOf, question);
                if (gap.getStatusReason() != null && gap.getStatusReason().startsWith(RETRY_EXHAUSTED)) {
                    reviewedSearchLedgerService.claimPendingGap(gap.getId());
                    reviewedSearchLedgerService.markRejected(gap.getId(), "RETRIES_EXHAUSTED_" + code);
                    throw new MeetingReviewedEvidenceService.EvidenceRejected("RETRIES_EXHAUSTED_" + code);
                }
                reviewedSearchLedgerService.requeue(gap.getId(), RETRY_EXHAUSTED + code);
                throw new Blocked("审核搜索暂时不可用（" + code + "），重试 " + attempt + " 次仍失败，会议暂停；"
                        + "恢复后会重新查询「" + question + "」");
            }
        }
    }

    private static boolean isSearchOutage(String code) {
        return code != null && (code.equals("N8N_REVIEW_ERROR") || code.equals("N8N_OUTCOME_UNKNOWN")
                || code.equals("PROVIDER_OUTCOME_UNKNOWN") || code.startsWith("N8N_HTTP_")
                || code.equals(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED)
                || code.equals("API_OUTCOME_UNKNOWN") || code.startsWith("API_HTTP_"));
    }

    private static void pauseQuietly(long millis) {
        if (millis <= 0) return;
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Blocked("等待审核搜索恢复时被中断，会议暂停");
        }
    }

    private void validateSearchConfiguration() {
        if (neonOn()) {
            String problem = neonResearchSearch.configurationProblem();
            if (problem != null) throw new Blocked("Neon 搜索配置不全（" + problem + "），会议暂停");
            return;
        }
        try {
            reviewedEvidenceService.validateConfiguration();
        } catch (MeetingReviewedEvidenceService.ConfigurationRejected rejected) {
            throw new Blocked(rejected.getPauseReason());
        }
    }

    private MeetingReviewedEvidenceService.ReviewedEvidence resolveEvidenceOnce(Long meetingId, String asOf,
                                                                                String question) {
        validateSearchConfiguration();
        MeetingReviewedSearchGap gap = reviewedSearchLedgerService.findOrCreateGap(
                meetingId, FACT_BASE_ROUND, asOf, question);
        if (isAccepted(gap)) return accepted(gap, question);
        // An outage recorded by an earlier run (or older code) is retried, not treated as an answer.
        if (!MeetingReviewedSearchLedgerService.PENDING.equals(gap.getStatus()) && gap.getStatusReason() != null
                && isSearchOutage(gap.getStatusReason())) {
            reviewedSearchLedgerService.requeue(gap.getId(), gap.getStatusReason());
            gap = reviewedSearchLedgerService.findGapById(gap.getId());
        }
        if (!MeetingReviewedSearchLedgerService.PENDING.equals(gap.getStatus())) {
            throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_GAP_" + gap.getStatus());
        }
        if (!reviewedSearchLedgerService.claimPendingGap(gap.getId())) {
            MeetingReviewedSearchGap latest = reviewedSearchLedgerService.findGapById(gap.getId());
            if (isAccepted(latest)) return accepted(latest, question);
            throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_GAP_ALREADY_CLAIMED");
        }
        MeetingReviewedEvidenceService.ReviewedEvidence reviewed;
        try {
            reviewed = reviewedEvidenceService.search(gap.getRequestId(), question, asOf, SEARCH_TIMEOUT_MS);
        } catch (MeetingReviewedEvidenceService.ConfigurationRejected rejected) {
            // The registry can change after preflight; no request was dispatched by this refusal.
            reviewedSearchLedgerService.requeue(gap.getId(), rejected.getMessage());
            throw new Blocked(rejected.getPauseReason());
        } catch (MeetingReviewedEvidenceService.EvidenceRejected rejected) {
            if (isSearchOutage(rejected.getMessage())) {
                reviewedSearchLedgerService.requeue(gap.getId(), keepExhaustedMarker(gap, rejected.getMessage()));
            } else {
                reviewedSearchLedgerService.markRejected(gap.getId(), rejected.getMessage());
            }
            throw rejected;
        } catch (RuntimeException unknown) {
            reviewedSearchLedgerService.requeue(gap.getId(), keepExhaustedMarker(gap, "N8N_OUTCOME_UNKNOWN"));
            throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_OUTCOME_UNKNOWN", unknown);
        }
        boolean persisted = "CROSS_CHECKED".equals(reviewed.packet.getString("status"))
                ? reviewedSearchLedgerService.markCrossChecked(gap.getId(), reviewed.packet.toJSONString())
                : reviewedSearchLedgerService.markLowConfidence(gap.getId(), reviewed.packet.toJSONString());
        if (!persisted) throw new MeetingReviewedEvidenceService.EvidenceRejected("N8N_PACKET_NOT_PERSISTED");
        return reviewed;
    }

    /** A question that already used up its retries once keeps that mark, so the next exhaustion gives it up. */
    private static String keepExhaustedMarker(MeetingReviewedSearchGap gap, String code) {
        String previous = gap.getStatusReason();
        return previous != null && previous.startsWith(RETRY_EXHAUSTED) ? previous : code;
    }

    private static boolean isAccepted(MeetingReviewedSearchGap gap) {
        return gap != null && (MeetingReviewedSearchLedgerService.CROSS_CHECKED.equals(gap.getStatus())
                || MeetingReviewedSearchLedgerService.LOW_CONFIDENCE.equals(gap.getStatus()));
    }

    private static MeetingReviewedEvidenceService.ReviewedEvidence accepted(MeetingReviewedSearchGap gap,
                                                                            String question) {
        return MeetingReviewedEvidenceService.acceptPacket(JSON.parseObject(gap.getPacketJson()),
                gap.getRequestId(), question);
    }

    private static JSONObject fact(String id, String tier, String question, JSONObject claim) {
        JSONObject fact = new JSONObject(true);
        fact.put("id", id);
        fact.put("tier", tier);
        fact.put("question", EvidenceCaliber.questionText(question));
        if (EvidenceCaliber.questionCaliber(question) != null) fact.put("questionCaliber", EvidenceCaliber.questionCaliber(question));
        fact.put("statement", claim.getString("statement"));
        for (String key : List.of("value", "unit", "period", "scope", "limitation", "confidenceScore", "agreement",
                "caliber", "components", "rejectedComponents", "originalStatement", "operation")) {
            if (claim.get(key) != null) fact.put(key, claim.get(key));
        }
        JSONArray sources = claim.getJSONArray("sourceUrls");
        if (sources != null && !sources.isEmpty()) fact.put("source", sources.getString(0));
        if (MeetingReviewedEvidenceService.API_ONE_MODEL.equals(claim.getString("reviewMethod"))) fact.put("singleModel", true);
        if (MeetingReviewedEvidenceService.API_HELD.equals(claim.getString("reviewMethod"))) fact.put("heldForReview", true);
        return fact;
    }

    private static JSONObject gapFact(int index, String question, String reason) {
        JSONObject fact = new JSONObject(true);
        fact.put("id", "G-" + index);
        fact.put("tier", "G");
        EvidenceCaliber.putQuestion(fact, question);
        fact.put("reason", reason);
        return fact;
    }

    private List<MeetingDomain> domains() {
        return domains == null ? List.of() : domains;
    }

    private MeetingDomain domainFor(JSONObject card) {
        for (MeetingDomain domain : domains()) {
            if (domain.appliesTo(card)) return domain;
        }
        return null;
    }

    /** Extra output fields the domains read, shown in the JSON template so models do not drop them. */
    private String domainFields() {
        StringBuilder fields = new StringBuilder();
        for (MeetingDomain domain : domains()) {
            String field = domain.issueCardField();
            if (!blank(field)) fields.append(",").append(field);
        }
        return fields.toString();
    }

    private String domainHints() {
        StringBuilder hints = new StringBuilder();
        for (MeetingDomain domain : domains()) {
            String hint = domain.issueCardHint();
            if (!blank(hint)) hints.append(hint).append("\n");
        }
        return hints.toString();
    }

    // ---- P2 back-to-back answers ----

    // ---- P2a each member's own research ----

    /**
     * Each planned member question goes through reviewed search, for up to three rounds.
     * Returns null when the meeting stopped.
     */
    private JSONObject research(Long meetingId, Long epoch, JSONObject card, JSONArray shared, JSONArray pool,
                                AiMeetingMember member) {
        JSONObject stored = loadObject(meetingId, RESEARCH, member.getId());
        if (stored != null) return stored;
        // A member paused mid-research goes on from its checkpoint: the round it was in, the questions it had planned
        // for it, the lines already done and everything they found. Planning again would lose what was found and ask
        // the failing question again in new words, so a question that keeps failing could pause the meeting forever.
        ResearchProgress progress = loadProgress(meetingId, member.getId());
        if (progress == null) progress = ResearchProgress.start(maxIndex(pool, "F"), maxIndex(pool, "L"), maxIndex(pool, "G"));
        JSONArray own = progress.own;
        List<String> visible = progress.visible;
        List<String> asked = progress.asked;
        JSONArray rounds = progress.rounds;
        int[] next = progress.next;
        for (int round = progress.round; round <= MAX_RESEARCH_ROUNDS; round++) {
            if (activeRoom(meetingId, epoch) == null) return null;
            applyResearchInterventions(meetingId, epoch, card, shared, pool, member, progress);
            if (progress.questions == null) {
                JSONArray seen = new JSONArray();
                seen.addAll(shared);
                for (Object item : concat(pool, own)) {
                    JSONObject fact = (JSONObject) item;
                    if (visible.contains(fact.getString("id")) && !seen.contains(fact)) seen.add(fact);
                }
                List<String> questions;
                try {
                    questions = researchQuestions(meetingId, card, seen, asked, member);
                } catch (ModelUnavailable unavailable) {
                    // Not stored: answering will hit the same failure and the meeting decides there; a resume retries.
                    return researchRecord(member, rounds, own, visible);
                }
                if (questions.isEmpty()) {
                    applyResearchInterventions(meetingId, epoch, card, shared, pool, member, progress);
                    break;
                }
                asked.addAll(questions);
                progress.plan(round, questions);
                checkpoint(meetingId, epoch, member.getId(), progress);
                applyResearchInterventions(meetingId, epoch, card, shared, pool, member, progress);
            }
            List<String> questions = progress.questions;
            JSONArray lines = progress.lines;
            JSONObject roundRecord = new JSONObject(true);
            roundRecord.put("round", round);
            roundRecord.put("questions", lines);
            publishLive(meetingId, member, progress);
            if (neonOn() && lines.size() < questions.size()) {
                // The round's remaining questions go to Neon together; they are stored only once all came back, so
                // an outage pauses with none of them stored and a resume asks the same ones again.
                if (activeRoom(meetingId, epoch) == null) return null;
                List<String> pending = new ArrayList<>(questions.subList(lines.size(), questions.size()));
                List<JSONArray> found = neonSearch(meetingId, member.getId(), card, pending,
                        member.getMemberName(), next);
                for (int i = 0; i < pending.size(); i++) {
                    JSONObject line = new JSONObject(true);
                    EvidenceCaliber.putQuestion(line, pending.get(i));
                    own.addAll(found.get(i));
                    JSONArray ids = new JSONArray();
                    for (Object item : found.get(i)) {
                        ids.add(((JSONObject) item).getString("id"));
                        visible.add(((JSONObject) item).getString("id"));
                    }
                    line.put("searched", ids);
                    lines.add(line);
                }
                checkpoint(meetingId, epoch, member.getId(), progress);
                publishLive(meetingId, member, progress);
                applyResearchInterventions(meetingId, epoch, card, shared, pool, member, progress);
            }
            for (int i = lines.size(); i < questions.size(); i++) {
                String question = questions.get(i);
                JSONObject line = new JSONObject(true);
                EvidenceCaliber.putQuestion(line, question);
                if (activeRoom(meetingId, epoch) == null) return null;
                JSONArray found = searchFor(meetingId, card, question, member.getMemberName(), member.getId(), next);
                own.addAll(found);
                JSONArray ids = new JSONArray();
                for (Object item : found) {
                    ids.add(((JSONObject) item).getString("id"));
                    visible.add(((JSONObject) item).getString("id"));
                }
                line.put("searched", ids);
                lines.add(line);
                checkpoint(meetingId, epoch, member.getId(), progress);
                publishLive(meetingId, member, progress);
                applyResearchInterventions(meetingId, epoch, card, shared, pool, member, progress);
            }
            rounds.add(roundRecord);
            progress.finishRound();
        }
        JSONObject saved = save(meetingId, RESEARCH, member.getId(), epoch, researchRecord(member, rounds, own, visible));
        Map<Long, JSONObject> live = liveResearch.get(meetingId);
        if (live != null) live.remove(member.getId());
        return saved;
    }

    private void applyResearchInterventions(Long meetingId, Long epoch, JSONObject card, JSONArray shared,
                                            JSONArray pool, AiMeetingMember member, ResearchProgress progress) {
        JSONArray added = applyInterventions(meetingId, epoch, card, concat(pool, progress.own),
                Map.of(), false, progress.boundary(member));
        shared.addAll(added);
        pool.addAll(added);
        JSONArray allocated = concat(pool, progress.own);
        progress.next[0] = Math.max(progress.next[0], maxIndex(allocated, "F"));
        progress.next[1] = Math.max(progress.next[1], maxIndex(allocated, "L"));
        progress.next[2] = Math.max(progress.next[2], maxIndex(allocated, "G"));
        if (!added.isEmpty()) checkpoint(meetingId, epoch, member.getId(), progress);
    }

    private ResearchProgress loadProgress(Long meetingId, long memberId) {
        AiMeetingV2Record stored = recordMapper.selectOne(meetingId, RESEARCH_PROGRESS, memberId);
        return stored == null ? null : ResearchProgress.from(JSON.parseObject(stored.getPayload(), Feature.OrderedField));
    }

    /** Stores where a member's research stands, unless a newer run of the meeting has taken over since. */
    private void checkpoint(Long meetingId, Long epoch, long memberId, ResearchProgress progress) {
        AiMeetingRoom room = roomMapper.selectById(meetingId);
        if (room == null) return;
        long current = room.getRunEpoch() == null ? 0L : room.getRunEpoch();
        if (epoch != null && current != epoch) return;
        AiMeetingV2Record stored = recordMapper.selectOne(meetingId, RESEARCH_PROGRESS, memberId);
        if (stored == null) save(meetingId, RESEARCH_PROGRESS, memberId, epoch, progress.toJson());
        else recordMapper.updatePayload(stored.getId(), JSON.toJSONString(progress.toJson()));
    }

    private void publishLive(Long meetingId, AiMeetingMember member, ResearchProgress progress) {
        // Detach the published view from the next question's mutations.
        JSONObject snapshot = JSON.parseObject(JSON.toJSONString(progress.toResearchRecord(member)));
        liveResearch.computeIfAbsent(meetingId, id -> new java.util.concurrent.ConcurrentHashMap<>())
                .put(member.getId(), snapshot);
    }

    private static JSONObject researchRecord(AiMeetingMember member, JSONArray rounds, JSONArray own, List<String> visible) {
        JSONObject record = new JSONObject(true);
        record.put("memberId", member.getId());
        record.put("memberName", member.getMemberName());
        record.put("rounds", rounds);
        record.put("facts", own);
        record.put("visibleFactIds", visible);
        return record;
    }

    private List<String> researchQuestions(Long meetingId, JSONObject card, JSONArray seen, List<String> asked,
                                           AiMeetingMember member) {
        seen = currentFacts(meetingId, seen);
        String system = memberSystem(member) + "作答之前，你可以按自己的分析视角自行查资料。只输出 JSON。";
        boolean crux = isCruxMode(meetingId);
        StringBuilder prompt = new StringBuilder(crux ? cruxCardAndFacts(card, seen) : cardAndFacts(card, seen));
        if (!asked.isEmpty()) prompt.append("\n【你已经查过的问题】\n").append(String.join("\n", asked)).append("\n");
        prompt.append(crux ? "\n【查资料】从你的分析视角出发，为了预测上面的结果题，你还需要查哪些资料？需要多少就列多少；"
                : "\n【查资料】从你的分析视角出发，为了回答上面的子问题，你还需要查哪些资料？需要多少就列多少；")
                .append("每题只问一个可以核实的事实，只问截至日期前已经公开的信息，不要重复上面已有的资料和你查过的问题。")
                .append(QUESTION_TYPES).append(EvidenceCaliber.QUESTION_HINT)
                .append("已经足够就返回空数组。只输出 JSON：{\"questions\":[")
                .append(EvidenceCaliber.QUESTION_FORMAT).append("]}");
        String reply;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, member.getId(), MeetingCallContext.RESEARCH_PLAN)) {
            reply = call(member.getModelType(), member.getMemberName(), system, prompt.toString());
        }
        JSONObject root = parseObject(reply);
        JSONArray list = root == null ? null : root.getJSONArray("questions");
        List<String> questions = new ArrayList<>();
        for (int i = 0; list != null && i < list.size(); i++) {
            String question = EvidenceCaliber.request(list.get(i));
            if (!blank(question) && !asked.contains(question.trim()) && !questions.contains(question.trim())) {
                questions.add(question.trim());
            }
        }
        return questions;
    }

    /** Reviewed search for one member question; new facts continue the meeting's F/L/G numbering. */
    private JSONArray searchFor(Long meetingId, JSONObject card, String question, String askedBy, Long memberId, int[] next) {
        if (neonOn()) return neonSearch(meetingId, memberId, card, List.of(question), askedBy, next).get(0);
        JSONArray found = new JSONArray();
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, memberId, MeetingCallContext.EVIDENCE_SEARCH)) {
            MeetingReviewedEvidenceService.ReviewedEvidence evidence = resolveEvidence(meetingId, card.getString("asOf"), question);
            JSONArray claims = evidence.packet.getJSONArray("claims");
            JSONArray candidates = evidence.packet.getJSONArray("provisionalClaims");
            for (int i = 0; claims != null && i < claims.size(); i++) {
                found.add(fact("F-" + (++next[0]), "F", question, claims.getJSONObject(i)));
            }
            for (int i = 0; candidates != null && i < candidates.size(); i++) {
                found.add(fact("L-" + (++next[1]), "L", question, candidates.getJSONObject(i)));
            }
            if (found.isEmpty()) found.add(gapFact(++next[2], question, "N8N_" + evidence.packet.getString("status")));
        } catch (MeetingReviewedEvidenceService.EvidenceRejected rejected) {
            found.add(gapFact(++next[2], question, rejected.getMessage()));
        }
        for (Object item : found) ((JSONObject) item).put("askedBy", askedBy);
        return found;
    }

    private boolean neonOn() {
        return neonResearchSearch != null && neonResearchSearch.enabled();
    }

    /**
     * Neon batch search for these questions in one call; each question gets one fact continuing the meeting's F/L/G
     * numbering (askedBy set when given). An outage pauses the meeting: nothing is returned, so the caller stores
     * nothing for these questions and a resume asks them again.
     */
    private List<JSONArray> neonSearch(Long meetingId, Long memberId, JSONObject card, List<String> questions,
                                       String askedBy, int[] next) {
        List<BatchFact> found;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, memberId, MeetingCallContext.EVIDENCE_SEARCH)) {
            found = neonResearchSearch.resolve(questions, card.getString("asOf"), neonJudge(), neonPlan(card));
        } catch (NeonResearchSearch.Unavailable outage) {
            throw new Blocked("Neon 搜索暂时不可用（" + outage.getMessage() + "），重试 1 次仍失败，会议暂停；恢复后会重新查询这 "
                    + questions.size() + " 个问题");
        }
        List<JSONArray> facts = new ArrayList<>(questions.size());
        for (int i = 0; i < questions.size(); i++) {
            JSONObject fact = neonFact(questions.get(i), i < found.size() ? found.get(i) : null, next);
            if (askedBy != null) fact.put("askedBy", askedBy);
            JSONArray one = new JSONArray();
            one.add(fact);
            facts.add(one);
        }
        return facts;
    }

    /**
     * The plan path's meeting side: the router and reviewer are registry models asked like any meeting call (a failed
     * call leaves the questions to search), and the series is the domain's own settled daily series. Null when no
     * router or reviewer is configured.
     */
    private NeonResearchSearch.Plan neonPlan(JSONObject card) {
        String router = neonResearchSearch.routerModel();
        String reviewer = neonResearchSearch.reviewerModel();
        if (blank(router) || blank(reviewer)) return null;
        MeetingDomain domain = domainFor(card);
        return new NeonResearchSearch.Plan(prompt -> strictCall(router, NEON_ROUTER_SYSTEM, prompt),
                prompt -> strictCall(reviewer, NEON_REVIEWER_SYSTEM, prompt),
                domain == null ? null : domain.planSeries(card));
    }

    /** The judge of found answers against their pages, a registry model asked like any meeting call; null when none. */
    private BatchFinder neonJudge() {
        String model = neonResearchSearch.judgeModel();
        if (blank(model)) return null;
        return prompt -> strictCall(model, NEON_JUDGE_SYSTEM, prompt);
    }

    private static JSONObject neonFact(String question, BatchFact found, int[] next) {
        if (found == null || !("F".equals(found.tier()) || "L".equals(found.tier()))) {
            JSONObject gap = gapFact(++next[2], question, NEON_NOT_FOUND);
            if (found != null && !blank(found.note())) gap.put("note", found.note());
            return gap;
        }
        boolean verified = "F".equals(found.tier());
        JSONObject fact = new JSONObject(true);
        fact.put("id", verified ? "F-" + (++next[0]) : "L-" + (++next[1]));
        fact.put("tier", verified ? "F" : "L");
        fact.put("question", EvidenceCaliber.questionText(question));
        if (EvidenceCaliber.questionCaliber(question) != null) fact.put("questionCaliber", EvidenceCaliber.questionCaliber(question));
        StringBuilder statement = new StringBuilder(EvidenceCaliber.questionText(question)).append("——").append(found.value());
        if (!blank(found.unit()) && !found.value().contains(found.unit().trim())) statement.append(' ').append(found.unit().trim());
        if (!blank(found.period())) statement.append("（时期：").append(found.period().trim()).append("）");
        fact.put("statement", statement.toString());
        fact.put("value", found.value());
        if (!blank(found.unit())) fact.put("unit", found.unit().trim());
        if (!blank(found.period())) fact.put("period", found.period().trim());
        String url = firstUrl(found.source());
        if (url != null) fact.put("source", url);
        else if (!blank(found.source())) fact.put("sourceText", found.source());
        if (!blank(found.publishedDate())) fact.put("publishedAt", found.publishedDate());
        fact.put("method", found.method());
        if (!blank(found.note())) fact.put("checkNote", found.note());
        fact.put("searchEngine", NeonResearchSearch.ENGINE_NEON);
        return fact;
    }

    private static String firstUrl(String text) {
        if (text == null) return null;
        java.util.regex.Matcher url = FIRST_URL.matcher(text);
        return url.find() ? url.group() : null;
    }

    /** Shared facts and the member's research, including visibility stored by older meetings. */
    private static JSONArray visibleFacts(JSONArray shared, JSONArray pool, JSONObject research) {
        JSONArray visible = new JSONArray();
        visible.addAll(shared);
        JSONArray ids = research.getJSONArray("visibleFactIds");
        for (Object item : pool) {
            JSONObject fact = (JSONObject) item;
            if (ids != null && ids.contains(fact.getString("id")) && !visible.contains(fact)) visible.add(fact);
        }
        return visible;
    }

    private static JSONArray concat(JSONArray first, JSONArray second) {
        JSONArray all = new JSONArray();
        all.addAll(first);
        all.addAll(second);
        return all;
    }

    private static void requirePriceOutcome(JSONObject card) {
        JSONObject outcome = outcomeOf(card);
        if (outcome == null || !"OUTCOME".equals(outcome.getString("id"))
                || outcome.getBigDecimal("baseClose") == null || outcome.getBigDecimal("baseClose").signum() <= 0
                || blank(outcome.getString("baseDate")) || outcome.getIntValue("horizonTradingDays") <= 0
                || outcome.getJSONArray("options") == null || outcome.getJSONArray("options").size() != 5) {
            throw new Blocked("CRUX 模式需要可按价格序列判定的结果题 OUTCOME，请确认议题和价格资料后继续");
        }
    }

    private static JSONObject outcomeCard(JSONObject card) {
        JSONObject projected = new JSONObject(true);
        projected.putAll(card);
        JSONArray questions = new JSONArray();
        questions.add(outcomeOf(card));
        projected.put("subQuestions", questions);
        return projected;
    }

    private static String cruxCardAndFacts(JSONObject card, JSONArray facts) {
        return cardAndFacts(outcomeCard(card), facts, Set.of(), true);
    }

    /** Separates what the member was shown (card and facts) from how to answer; a resume compares only the former. */
    private static final String CRUX_ANSWER_REQUIREMENTS = "\n【作答要求】";
    /**
     * The prompt described the format but never said its markers must be copied: Sonnet wrote its own Markdown
     * headings (meeting 110 seat 乙). 2026-12-07 experiment 2: with this sentence 10/10 Sonnet answers kept the
     * markers (110 and out-of-sample 108 prompts), 0/13 without it, and the mean distribution moved 0.8 pp.
     */
    static final String COPY_MARKERS =
            "下面带【】的标题和“字段名：”是程序读取用的标记，请逐字照抄，不要改写，也不要用 Markdown 标题或加粗代替。";

    private static String cruxAnswerPrompt(JSONObject card, JSONArray facts) {
        StringBuilder prompt = new StringBuilder(cruxCardAndFacts(card, facts));
        prompt.append(CRUX_ANSWER_REQUIREMENTS).append("用分节中文独立表达判断，不使用 JSON。先给结果题五档百分比，每档在 0–100% 之间，合计 100%（允许舍入误差 ±1）。")
                .append(COPY_MARKERS).append("\n【结果题】");
        for (Object raw : outcomeOf(card).getJSONArray("options")) {
            prompt.append(((JSONObject) raw).getString("label")).append("：x%　");
        }
        prompt.append("\n理由：说明概率判断并引用可见的事实编号。\n")
                .append("然后给 3–5 个驱动，编号从 1 连续递增，每个都用以下格式，所有字段必须填写：\n")
                .append("【驱动 N】主张\n依据：引用上面可见的事实编号（F-、L-、G-），说明证据及限制。\n")
                .append("我的预测：可核验的未来预测，明确范围和期限；预测数字要明确为假设，不冒充已知事实。\n")
                .append("什么情况说明我错了：可以推翻判断的具体信号。\n对结果题的影响：说明哪些区间概率会改变以及方向。\n")
                .append("重要性：1–5 的整数\n低置信资料和缺口应保留其限制，不要杜撰事实编号。");
        return prompt.toString();
    }

    /**
     * One blind answer, rewritten at most once for its format. An answer still malformed after the rewrite pauses
     * the meeting with nothing stored (user decision 2026-12-07; before, it was voided when two others answered).
     * A resume then continues from the member's latest stored reply on the same card and facts, rewriting it once
     * more with the full error, instead of asking for a new first answer.
     */
    private JSONObject cruxAnswer(Long meetingId, Long epoch, JSONObject card, JSONArray facts, AiMeetingMember member) {
        JSONObject stored = loadObject(meetingId, ANSWER, member.getId());
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        facts = save(meetingId, "CRUX_FACTS", member.getId(), epoch, facts);
        Set<String> visible = factIds(facts);
        JSONObject outcome = outcomeOf(card);
        String system = memberSystem(member) + "你独立预测结果题，看不到其他议员的观点。请用分节中文作答。";
        String prompt = cruxAnswerPrompt(card, facts);
        AiMeetingV2ModelCall earlier = latestBlindReply(meetingId, member, system, cruxCardAndFacts(card, facts));
        String reply;
        String rewriteReply = null;
        String rewriteReason = null;
        SectionedChineseAnswerParser.Parsed parsed;
        if (earlier != null) {
            reply = earlier.getRawReply();
            parsed = SectionedChineseAnswerParser.blind(reply, outcome, visible, member.getId());
        } else {
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                    meetingId, 1, member.getId(), MeetingCallContext.CRUX_BLIND_ANSWER)) {
                reply = call(member.getModelType(), member.getMemberName(), system, prompt);
                parsed = SectionedChineseAnswerParser.blind(reply, outcome, visible, member.getId());
            }
        }
        if (parsed.error != null) {
            rewriteReason = parsed.error;
            if (earlier != null && modelCallService != null) modelCallService.continueFrom(earlier.getId());
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                    meetingId, 1, member.getId(), MeetingCallContext.CRUX_BLIND_REWRITE)) {
                rewriteReply = rewriteCall(member.getModelType(), member.getMemberName(), system,
                        keepAndFixPrompt(prompt, reply, rewriteReason));
                parsed = SectionedChineseAnswerParser.blind(rewriteReply, outcome, visible, member.getId());
            }
        }
        if (parsed.error != null) {
            throw new Blocked("「" + member.getMemberName() + "」盲答格式重写后仍不合格，会议已暂停：" + parsed.defects
                    + "。继续会议时，程序会把这一版和完整报错交给议员再改一次");
        }
        JSONObject record = new JSONObject(true);
        record.put("memberId", member.getId());
        record.put("memberName", member.getMemberName());
        record.put("skipped", false);
        if (rewriteReason != null) record.put("rewriteReason", rewriteReason);
        if (earlier != null) record.put("continuedFromCallId", earlier.getId());
        record.put("answers", parsed.answers);
        record.put("drivers", parsed.drivers);
        record.put("rawText", rewriteReply == null ? reply : rewriteReply);
        return save(meetingId, ANSWER, member.getId(), epoch, record);
    }

    /**
     * The member's latest reply asked on exactly these card and facts, by the same model and system prompt. The
     * answer requirements may differ, so a prompt change between runs does not throw away a reply already paid for.
     */
    private AiMeetingV2ModelCall latestBlindReply(Long meetingId, AiMeetingMember member, String system,
                                                  String cardAndFacts) {
        if (modelCallService == null) return null;
        String shown = cardAndFacts + CRUX_ANSWER_REQUIREMENTS;
        AiMeetingV2ModelCall latest = null;
        for (String stage : List.of(MeetingCallContext.CRUX_BLIND_ANSWER, MeetingCallContext.CRUX_BLIND_REWRITE)) {
            for (AiMeetingV2ModelCall call : modelCallService.modelCalls(meetingId, member.getId(), stage)) {
                boolean same = "ok".equals(call.getStatus()) && call.getRawReply() != null
                        && !call.getRawReply().isBlank()
                        && Objects.equals(member.getModelType(), call.getModel())
                        && Objects.equals(system, call.getSystemText())
                        && call.getPromptText() != null && call.getPromptText().startsWith(shown);
                if (same && (latest == null || call.getSequenceNumber() > latest.getSequenceNumber())) latest = call;
            }
        }
        return latest;
    }

    private JSONArray peerDiscussion(Long meetingId, Long epoch, JSONObject card, JSONArray shared, JSONArray pool,
                                     List<AiMeetingMember> members) {
        JSONObject mode = loadObject(meetingId, MEETING_MODE, MEETING_LEVEL);
        JSONArray external = mode == null ? null : mode.getJSONArray("externalReviewerModelTypes");
        String redModel = mode == null ? "" : Objects.toString(mode.get("redTeamModelType"), "").strip();
        JSONArray reviews = new JSONArray();
        JSONArray blindAnswers = new JSONArray();
        JSONObject outcome = outcomeOf(card);
        for (int a = 0; a < members.size(); a++) {
            AiMeetingMember author = members.get(a);
            JSONObject answer = loadObject(meetingId, ANSWER, author.getId());
            blindAnswers.add(answer);
            if (answer.getBooleanValue("skipped")) continue;
            JSONArray facts = peerFacts(meetingId, author, shared, pool);
            String prompt = CruxPeerDiscussion.reviewPrompt(answer, outcome, cruxCardAndFacts(card, facts));
            int count = members.size() <= 3 ? members.size() - 1 : 2;
            for (int offset = 1; offset <= count; offset++) {
                if (activeRoom(meetingId, epoch) == null) return null;
                int reviewerIndex = (a + offset) % members.size();
                AiMeetingMember reviewer = members.get(reviewerIndex);
                reviews.add(peerReview(meetingId, epoch, CruxPeerDiscussion.REVIEW + "M" + reviewerIndex, author,
                        reviewer.getId(), reviewer.getModelType(), reviewer.getMemberName(), memberSystem(reviewer), prompt, answer));
            }
            for (int e = 0; external != null && e < external.size(); e++) {
                if (activeRoom(meetingId, epoch) == null) return null;
                reviews.add(peerReview(meetingId, epoch, CruxPeerDiscussion.REVIEW + "E" + e, author,
                        null, external.getString(e), "独立审查员", "你是独立审查员，不是议员。请独立核对事实与推理，明确不确定性。", prompt, answer));
            }
        }
        if (!redModel.isEmpty()) {
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject redTeam = peerRedTeam(meetingId, epoch, redModel, card, shared, blindAnswers);
            if (redTeam == null) return null;
            reviews.addAll(CruxPeerDiscussion.redTeamReviews(redTeam, blindAnswers));
        }
        JSONArray responses = new JSONArray();
        for (AiMeetingMember author : members) {
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject answer = loadObject(meetingId, ANSWER, author.getId());
            if (answer.getBooleanValue("skipped")) continue;
            JSONArray opinions = CruxPeerDiscussion.opinions(meetingId, author.getId(), reviews);
            if (opinions.isEmpty()) continue;
            JSONObject response = loadObject(meetingId, CruxPeerDiscussion.RESPONSE, author.getId());
            if (response == null) {
                JSONArray facts = peerFacts(meetingId, author, shared, pool);
                JSONObject record = peerAuthor(author);
                record.put("opinions", opinions);
                record.put("replyStances", CruxPeerDiscussion.REPLY_STANCES);
                response = peerStage(meetingId, epoch, CruxPeerDiscussion.RESPONSE, author.getId(), author.getId(),
                        MeetingCallContext.CRUX_PEER_RESPONSE, author.getModelType(), author.getMemberName(), memberSystem(author),
                        CruxPeerDiscussion.responsePrompt(answer, outcome, opinions, cruxCardAndFacts(card, facts)), record,
                        raw -> CruxPeerParser.response(raw, opinions, factIds(facts)), value -> null);
                if (response == null) return null;
                if (response.getBooleanValue("failed")) {
                    JSONArray unanswered = new JSONArray();
                    for (Object raw : opinions) {
                        JSONObject item = new JSONObject(true);
                        item.put("number", ((JSONObject) raw).get("number"));
                        item.put("response", "未回应");
                        unanswered.add(item);
                    }
                    response.put("items", unanswered);
                }
                response = save(meetingId, CruxPeerDiscussion.RESPONSE, author.getId(), epoch, response);
            }
            responses.add(response);
        }
        JSONArray estimates = new JSONArray();
        for (AiMeetingMember author : members) {
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject answer = loadObject(meetingId, ANSWER, author.getId());
            if (answer.getBooleanValue("skipped")) continue;
            JSONObject estimate = loadObject(meetingId, CruxPeerDiscussion.ESTIMATE, author.getId());
            if (estimate == null) {
                JSONObject response = CruxPeerDiscussion.byAuthor(responses, author.getId());
                if (response == null) {
                    estimate = peerAuthor(author);
                    estimate.put("reason", "无意见，沿用盲答");
                    estimate.put("answers", answer.getJSONArray("answers"));
                    estimate.put("influences", new JSONArray());
                } else {
                    JSONArray facts = peerFacts(meetingId, author, shared, pool);
                    estimate = peerStage(meetingId, epoch, CruxPeerDiscussion.ESTIMATE, author.getId(), author.getId(),
                            MeetingCallContext.CRUX_PEER_REESTIMATE, author.getModelType(), author.getMemberName(), memberSystem(author),
                            CruxPeerDiscussion.estimatePrompt(answer, outcome, response, cruxCardAndFacts(card, facts)), peerAuthor(author),
                            raw -> CruxPeerParser.estimate(raw, outcome, response.getJSONArray("items"), factIds(facts)),
                            value -> peerResidual(outcome, answer, value));
                    if (estimate == null) return null;
                    boolean fallback = estimate.getBooleanValue("failed");
                    estimate.put("fallback", fallback);
                    if (fallback) {
                        estimate.put("answers", answer.getJSONArray("answers"));
                        estimate.put("influences", new JSONArray());
                    }
                }
                estimate = save(meetingId, CruxPeerDiscussion.ESTIMATE, author.getId(), epoch, estimate);
            }
            estimates.add(estimate);
        }
        for (AiMeetingMember author : members) {
            JSONObject response = CruxPeerDiscussion.byAuthor(responses, author.getId());
            if (response == null || response.getBooleanValue("failed")) continue;
            JSONObject answer = loadObject(meetingId, ANSWER, author.getId());
            JSONArray facts = peerFacts(meetingId, author, shared, pool);
            for (int r = 0; r < members.size(); r++) {
                if (activeRoom(meetingId, epoch) == null) return null;
                AiMeetingMember reviewer = members.get(r);
                if (!peerReply(meetingId, epoch, CruxPeerDiscussion.REPLY + "M" + r, author, reviewer.getId(),
                        reviewer.getModelType(), reviewer.getMemberName(), memberSystem(reviewer), response, answer, card, facts, null)) return null;
            }
            Set<String> repliedModels = new HashSet<>();
            for (int e = 0; external != null && e < external.size(); e++) {
                if (activeRoom(meetingId, epoch) == null) return null;
                String model = external.getString(e);
                if (!repliedModels.add(model)) continue;
                if (!peerReply(meetingId, epoch, CruxPeerDiscussion.REPLY + "E" + e, author, null, model, "独立审查员",
                        "你是独立审查员，不是议员。请独立核对事实与推理，明确不确定性。", response, answer, card, facts, null)) return null;
            }
            if (!redModel.isEmpty()) {
                if (activeRoom(meetingId, epoch) == null) return null;
                if (!peerReply(meetingId, epoch, CruxPeerDiscussion.REPLY + "R", author, null, redModel, "红队审查员",
                        CruxPeerDiscussion.RED_SYSTEM, response, answer, card, peerSharedFacts(meetingId, epoch, shared),
                        CruxPeerDiscussion.RED_SOURCE)) return null;
            }
        }
        return estimates;
    }

    private boolean peerReply(Long meetingId, Long epoch, String kind, AiMeetingMember author, Long reviewerId,
                              String model, String who, String system, JSONObject response, JSONObject answer,
                              JSONObject card, JSONArray facts, String source) {
        if (loadObject(meetingId, kind, author.getId()) != null) return true;
        JSONArray opinions = CruxPeerDiscussion.replyOpinions(response, reviewerId, model, source);
        if (opinions.isEmpty()) return true;
        JSONObject record = peerAuthor(author);
        record.put("reviewerMemberId", reviewerId);
        record.put("reviewerModel", model);
        if (source != null) record.put("source", source);
        record.put("opinions", opinions);
        try {
            record = peerStage(meetingId, epoch, kind, author.getId(), reviewerId, MeetingCallContext.CRUX_PEER_REPLY,
                    model, who, system, CruxPeerDiscussion.replyPrompt(answer, outcomeOf(card), opinions, cruxCardAndFacts(card, facts)),
                    record, raw -> CruxPeerParser.reply(raw, opinions, factIds(facts)), value -> null);
            if (record == null) return false;
        } catch (ModelUnavailable failure) {
            if (reviewerId != null) throw failure;
            record = loadObject(meetingId, kind + "_ERROR", author.getId());
        }
        if (record.getBooleanValue("failed")) {
            JSONArray unanswered = new JSONArray();
            for (Object raw : record.getJSONArray("opinions")) {
                JSONObject opinion = (JSONObject) raw, item = new JSONObject(true);
                for (String key : List.of("number", "opinionNumber", "targetId")) item.put(key, opinion.get(key));
                item.put("reply", "未答复");
                unanswered.add(item);
            }
            record.put("items", unanswered);
        }
        CruxPeerDiscussion.replyConsequences(record, answer);
        save(meetingId, kind, author.getId(), epoch, record);
        return true;
    }

    private JSONObject peerReview(Long meetingId, Long epoch, String kind, AiMeetingMember author, Long reviewerId,
                                  String model, String who, String system, String prompt, JSONObject answer) {
        JSONObject stored = loadObject(meetingId, kind, author.getId());
        if (stored != null) return stored;
        JSONObject record = peerAuthor(author);
        record.put("reviewerMemberId", reviewerId);
        record.put("reviewerModel", model);
        try {
            record = peerStage(meetingId, epoch, kind, author.getId(), reviewerId, MeetingCallContext.CRUX_PEER_REVIEW,
                    model, who, system, prompt, record, raw -> CruxPeerParser.review(raw, CruxPeerDiscussion.targets(answer)), value -> null);
            if (record == null) return null;
        } catch (ModelUnavailable failure) {
            if (reviewerId != null) throw failure;
            record = loadObject(meetingId, kind + "_ERROR", author.getId());
        }
        return save(meetingId, kind, author.getId(), epoch, record);
    }

    private JSONObject peerRedTeam(Long meetingId, Long epoch, String model, JSONObject card, JSONArray shared, JSONArray answers) {
        JSONObject stored = loadObject(meetingId, CruxPeerDiscussion.RED_TEAM, MEETING_LEVEL);
        if (stored != null) return stored;
        JSONArray facts = peerSharedFacts(meetingId, epoch, shared);
        JSONObject record = CruxPeerDiscussion.redTeamState(model);
        record.remove("reason");
        String prompt = CruxPeerDiscussion.redTeamPrompt(answers, outcomeOf(card),
                summarize(outcomeCard(card), answers).getJSONObject("outcome"), cruxCardAndFacts(card, facts));
        try {
            record = peerStage(meetingId, epoch, CruxPeerDiscussion.RED_TEAM, MEETING_LEVEL, null,
                    MeetingCallContext.CRUX_PEER_RED_TEAM, model, "红队审查员", CruxPeerDiscussion.RED_SYSTEM, prompt, record,
                    raw -> CruxPeerParser.redTeam(raw, answers, factIds(facts)), value -> null);
            if (record == null) return null;
        } catch (ModelUnavailable failure) {
            record = loadObject(meetingId, CruxPeerDiscussion.RED_TEAM + "_ERROR", MEETING_LEVEL);
        }
        if (record.getBooleanValue("failed")) record.put("blocks", new JSONArray());
        return save(meetingId, CruxPeerDiscussion.RED_TEAM, MEETING_LEVEL, epoch, record);
    }

    private JSONArray peerSharedFacts(Long meetingId, Long epoch, JSONArray shared) {
        AiMeetingV2Record snapshot = recordMapper.selectOne(meetingId, "CRUX_FACTS", MEETING_LEVEL);
        if (snapshot != null) return JSON.parseArray(snapshot.getPayload());
        return save(meetingId, "CRUX_FACTS", MEETING_LEVEL, epoch, currentFacts(meetingId, shared));
    }

    private JSONArray peerFacts(Long meetingId, AiMeetingMember author, JSONArray shared, JSONArray pool) {
        AiMeetingV2Record snapshot = recordMapper.selectOne(meetingId, "CRUX_FACTS", author.getId());
        if (snapshot != null) return JSON.parseArray(snapshot.getPayload());
        JSONObject research = loadObject(meetingId, RESEARCH, author.getId());
        return save(meetingId, "CRUX_FACTS", author.getId(), roomMapper.selectById(meetingId).getRunEpoch(),
                currentFacts(meetingId, research == null ? shared : visibleFacts(shared, pool, research)));
    }

    private static JSONObject peerAuthor(AiMeetingMember author) {
        JSONObject record = new JSONObject(true);
        record.put("authorId", author.getId());
        return record;
    }

    /** Persist input and each returned attempt before parsing, so an interrupted rewrite never repeats a reply. */
    private JSONObject peerStage(Long meetingId, Long epoch, String kind, long ownerId, Long callerId, String stage,
                                 String model, String who, String system, String prompt, JSONObject metadata,
                                 java.util.function.Function<String, CruxPeerParser.Parsed> parser,
                                 java.util.function.Function<JSONObject, String> consistency) {
        try {
            return peerStageAttempts(meetingId, epoch, kind, ownerId, callerId, stage, model, who, system, prompt, metadata, parser, consistency);
        } catch (RoundtableV2ModelCallService.PeerCallLimitExceeded limit) {
            JSONObject input = loadObject(meetingId, kind + "_INPUT", ownerId);
            JSONObject record = JSON.parseObject((input == null ? metadata : input.getJSONObject("record")).toJSONString());
            record.put("failed", true);
            record.put("stage", stage);
            record.put("reason", limit.getMessage());
            record.put("items", new JSONArray());
            JSONObject first = loadObject(meetingId, kind + "_CALL", ownerId);
            if (first != null) {
                record.put("rawText", first.getString("rawText"));
                record.put("firstRawReply", first.getString("rawText"));
            }
            return record;
        } catch (ModelUnavailable failure) {
            JSONObject record = JSON.parseObject(metadata.toJSONString());
            record.put("failed", true);
            record.put("stage", stage);
            record.put("reason", failure.getMessage());
            record.put("items", new JSONArray());
            JSONObject first = loadObject(meetingId, kind + "_CALL", ownerId);
            if (first != null) record.put("rawText", first.getString("rawText"));
            AiMeetingV2Record previous = recordMapper.selectOne(meetingId, kind + "_ERROR", ownerId);
            if (previous == null) save(meetingId, kind + "_ERROR", ownerId, epoch, record);
            else recordMapper.updatePayload(previous.getId(), record.toJSONString());
            throw failure;
        }
    }

    private JSONObject peerStageAttempts(Long meetingId, Long epoch, String kind, long ownerId, Long callerId, String stage,
                                         String model, String who, String system, String prompt, JSONObject metadata,
                                         java.util.function.Function<String, CruxPeerParser.Parsed> parser,
                                         java.util.function.Function<JSONObject, String> consistency) {
        JSONObject input = loadObject(meetingId, kind + "_INPUT", ownerId);
        if (input == null) {
            input = new JSONObject(true);
            input.put("model", model);
            input.put("system", system);
            input.put("prompt", prompt);
            input.put("record", metadata);
            input = save(meetingId, kind + "_INPUT", ownerId, epoch, input);
        }
        JSONObject first = peerAttempt(meetingId, epoch, kind + "_CALL", ownerId, callerId, stage, who, input, null);
        CruxPeerParser.Parsed parsed = parser.apply(first.getString("rawText"));
        String problem = parsed.error == null ? consistency.apply(parsed.value) : parsed.error;
        JSONObject accepted = first;
        JSONObject rewrite = null;
        CruxPeerParser.Parsed firstParsed = parsed;
        String rewriteError = null;
        String rewriteLimit = null;
        if (problem != null) {
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject correction = JSON.parseObject(input.toJSONString());
            correction.put("prompt", input.getString("prompt") + "\n\n【上一版需要重写】" + problem
                    + "。请按要求重写完整分节中文作答。\n上一版原文：\n" + first.getString("rawText"));
            try {
                rewrite = peerAttempt(meetingId, epoch, kind + "_FIX", ownerId, callerId, stage + "-rewrite", who, correction, first.getLong("callId"));
                parsed = parser.apply(rewrite.getString("rawText"));
                accepted = rewrite;
                if (parsed.error != null && firstParsed.error == null) {
                    rewriteError = parsed.error;
                    parsed = firstParsed;
                    accepted = first;
                }
            } catch (RoundtableV2ModelCallService.PeerCallLimitExceeded limit) {
                if (firstParsed.error != null) throw limit;
                rewriteLimit = limit.getMessage();
            }
        }
        JSONObject record = JSON.parseObject(input.getJSONObject("record").toJSONString());
        record.putAll(parsed.value);
        record.put("rawText", accepted.getString("rawText"));
        record.put("failed", parsed.error != null);
        if (rewrite != null || rewriteLimit != null) {
            record.put("firstRawReply", first.getString("rawText"));
            if (rewrite != null) record.put("rewriteRawReply", rewrite.getString("rawText"));
            record.put("rewriteReason", problem);
        }
        if (parsed.error != null) record.put("reason", "重写后仍不合格：" + parsed.error);
        else {
            String residual = consistency.apply(parsed.value);
            if (residual != null) {
                record.put("unexplainedOutcome", List.of("OUTCOME"));
                record.put("reason", "未说明理由：" + residual + (rewriteError == null ? "" : "；重写解析失败：" + rewriteError)
                        + (rewriteLimit == null ? "" : "；" + rewriteLimit));
            }
        }
        return record;
    }

    private JSONObject peerAttempt(Long meetingId, Long epoch, String kind, long ownerId, Long callerId, String stage,
                                   String who, JSONObject input, Long parentCallId) {
        JSONObject saved = loadObject(meetingId, kind, ownerId);
        if (saved != null) return saved;
        if (modelCallService != null) {
            for (AiMeetingV2ModelCall previous : modelCallService.modelCalls(meetingId, callerId, stage)) {
                if ("ok".equals(previous.getStatus()) && Objects.equals(callerId, previous.getMemberId())
                        && Objects.equals(input.getString("model"), previous.getModel())
                        && Objects.equals(input.getString("system"), previous.getSystemText())
                        && Objects.equals(input.getString("prompt"), previous.getPromptText())) {
                    JSONObject recovered = new JSONObject(true);
                    recovered.put("rawText", previous.getRawReply());
                    recovered.put("callId", previous.getId());
                    return save(meetingId, kind, ownerId, epoch, recovered);
                }
            }
        }
        if (parentCallId != null && modelCallService != null) modelCallService.continueFrom(parentCallId);
        String raw;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, callerId, stage)) {
            raw = call(input.getString("model"), who, input.getString("system"), input.getString("prompt"), parentCallId != null);
        }
        JSONObject attempt = new JSONObject(true);
        attempt.put("rawText", raw);
        if (modelCallService != null) {
            List<AiMeetingV2ModelCall> calls = modelCallService.modelCalls(meetingId, callerId, stage);
            if (!calls.isEmpty()) attempt.put("callId", calls.get(calls.size() - 1).getId());
        }
        return save(meetingId, kind, ownerId, epoch, attempt);
    }

    private static String peerResidual(JSONObject outcome, JSONObject blind, JSONObject estimate) {
        JSONObject before = blind.getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities");
        JSONObject after = estimate.getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities");
        List<String> problems = new ArrayList<>();
        for (Object raw : outcome.getJSONArray("options")) {
            JSONObject bin = (JSONObject) raw;
            String id = bin.getString("id");
            double declared = 0;
            for (Object item : estimate.getJSONArray("influences")) declared += ((JSONObject) item).getJSONObject("changes").getDoubleValue(id);
            double residual = (after.getDoubleValue(id) - before.getDoubleValue(id)) * 100 - declared;
            if (Math.abs(residual) >= OUTCOME_MOVE_NEEDS_REASON_PP - 1e-9) {
                problems.add(bin.getString("label") + " 的变化未加总一致，残差 " + java.math.BigDecimal.valueOf(residual).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " 个百分点");
            }
        }
        return problems.isEmpty() ? null : String.join("；", problems);
    }

    private static double maxCumulativeGap(JSONObject outcome, JSONArray answers) {
        List<JSONObject> valid = answeredOnly(answers);
        double largest = 0;
        for (int a = 0; a < valid.size(); a++) for (int b = a + 1; b < valid.size(); b++) {
            JSONObject first = valid.get(a).getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities");
            JSONObject second = valid.get(b).getJSONArray("answers").getJSONObject(0).getJSONObject("probabilities");
            largest = Math.max(largest, cumulativeShiftPp(outcome, first, second));
        }
        return largest;
    }

    /** Shadow votes are private checkpoints and never enter deliberation or consensus calculations. */
    private JSONObject shadowVote(Long meetingId, Long epoch, JSONObject card, JSONArray facts, AiMeetingMember member) {
        JSONObject stored = loadObject(meetingId, CARD_ANSWER, member.getId());
        if (stored != null) return stored;
        JSONObject shadowCard = new JSONObject(true);
        shadowCard.putAll(card);
        JSONArray questions = new JSONArray();
        for (Object raw : card.getJSONArray("subQuestions")) {
            if (!isProbability((JSONObject) raw)) questions.add(raw);
        }
        shadowCard.put("subQuestions", questions);
        String system = memberSystem(member) + "请独立完成问题卡影子投票，用分节中文回答，不使用 JSON。";
        StringBuilder prompt = new StringBuilder(cardAndFacts(shadowCard, currentFacts(meetingId, facts)));
        prompt.append("\n【影子投票】每题只选一个已有选项并说明理由，不讨论其他议员的观点。逐题使用以下格式：\n");
        for (Object raw : questions) {
            JSONObject question = (JSONObject) raw;
            prompt.append("【").append(question.getString("id")).append("】选 ")
                    .append(question.getJSONArray("options").getJSONObject(0).getString("id"))
                    .append("\n理由：你的判断依据\n");
        }
        SectionedChineseAnswerParser.Parsed parsed;
        String reply;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, member.getId(), MeetingCallContext.SHADOW_CARD_VOTE)) {
            reply = call(member.getModelType(), member.getMemberName(), system, prompt.toString());
            parsed = SectionedChineseAnswerParser.shadow(reply, questions);
        }
        String rewriteReason = parsed.error;
        if (rewriteReason != null) {
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                    meetingId, 1, member.getId(), MeetingCallContext.SHADOW_CARD_VOTE_REWRITE)) {
                String rewrite = rewriteCall(member.getModelType(), member.getMemberName(), system,
                        keepAndFixPrompt(prompt.toString(), reply, rewriteReason));
                parsed = SectionedChineseAnswerParser.shadow(rewrite, questions);
            }
        }
        if (parsed.error != null) throw new Blocked("「" + member.getMemberName() + "」影子投票格式不合格：" + parsed.error);
        JSONObject record = new JSONObject(true);
        record.put("memberId", member.getId());
        record.put("memberName", member.getMemberName());
        record.put("answers", parsed.answers);
        if (rewriteReason != null) record.put("rewriteReason", rewriteReason);
        return save(meetingId, CARD_ANSWER, member.getId(), epoch, record);
    }

    /**
     * A format rewrite for sectioned Chinese answers: the first reply and its parser errors are shown, and the
     * member is asked to keep its judgements and numbers. On meeting 108 this wording got 17 of 17 malformed
     * Sonnet blind answers through the unchanged parser on one rewrite, with every outcome probability unchanged.
     */
    private static String keepAndFixPrompt(String prompt, String previous, String error) {
        return prompt + "\n\n【你的上一版作答】\n" + previous + "\n\n【上一版作答不合格】" + error
                + "。请保留上一版的判断和数字，只按要求修正格式，重写完整的分节中文作答。";
    }

    /** Shadow votes precede peer reasoning review; only final outcomes enter the final pool. */
    private void finishCrux(Long meetingId, Long epoch, JSONObject card, JSONArray shared, JSONArray pool,
                            List<AiMeetingMember> members, JSONArray answers) {
        JSONArray votes = new JSONArray();
        for (AiMeetingMember member : members) {
            if (activeRoom(meetingId, epoch) == null) return;
            JSONObject research = loadObject(meetingId, RESEARCH, member.getId());
            votes.add(shadowVote(meetingId, epoch, card,
                    research == null ? shared : visibleFacts(shared, pool, research), member));
        }
        if (activeRoom(meetingId, epoch) == null) return;
        JSONObject result = loadObject(meetingId, RESULT, MEETING_LEVEL);
        if (result == null) {
            JSONArray estimates = peerDiscussion(meetingId, epoch, card, shared, pool, members);
            if (estimates == null || activeRoom(meetingId, epoch) == null) return;
            JSONArray finalAnswers = new JSONArray();
            for (Object raw : answers) {
                JSONObject blind = (JSONObject) raw;
                JSONObject estimate = CruxPeerDiscussion.byAuthor(estimates, blind.getLongValue("memberId"));
                JSONObject finalAnswer = JSON.parseObject(blind.toJSONString());
                if (estimate != null) finalAnswer.put("answers", estimate.getJSONArray("answers"));
                finalAnswers.add(finalAnswer);
            }
            result = summarize(outcomeCard(card), finalAnswers);
            result.put("blindOutcome", summarize(outcomeCard(card), answers).get("outcome"));
            result.put("finalOutcome", result.get("outcome"));
            result.put("blindMaxCumulativeGapPp", maxCumulativeGap(outcomeOf(card), answers));
            result.put("finalMaxCumulativeGapPp", maxCumulativeGap(outcomeOf(card), finalAnswers));
            JSONArray drivers = new JSONArray();
            for (JSONObject answer : answeredOnly(answers)) {
                for (Object raw : answer.getJSONArray("drivers")) {
                    JSONObject driver = new JSONObject(true);
                    driver.putAll((JSONObject) raw);
                    driver.put("memberId", answer.get("memberId"));
                    driver.put("memberName", answer.get("memberName"));
                    drivers.add(driver);
                }
            }
            JSONArray openQuestions = new JSONArray();
            for (Object raw : pool) {
                JSONObject fact = (JSONObject) raw;
                if ("G".equals(fact.getString("tier"))) openQuestions.add(fact.getString("question"));
            }
            result.put("drivers", drivers);
            result.put("shadowVotes", votes);
            result.put("openQuestions", openQuestions);
            result.put("changes", new JSONArray());
            result.put("loops", 0);
            result = save(meetingId, RESULT, MEETING_LEVEL, epoch, result);
        }
        conclude(meetingId, epoch, card, pool, result);
    }

    /**
     * Returns the stored answer, or a new one. A model that cannot be reached is not the member's answer: the
     * ModelUnavailable pauses the meeting with nothing stored, so resuming asks again. Only an answer still
     * invalid after the rewrite gets an unsaved skipped record for {@link #settleSkipped}.
     */
    private JSONObject answer(Long meetingId, Long epoch, JSONObject card, JSONArray facts, AiMeetingMember member) {
        JSONObject stored = loadObject(meetingId, ANSWER, member.getId());
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        String system = memberSystem(member) + "你只能依据问题卡和事实底稿独立作答，看不到其他议员的观点。只输出 JSON。";
        String prompt = answerPrompt(card, facts);
        String[] corpora = corpora(facts, card);
        Set<String> factIds = factIds(facts);
        Map<String, String> standing = factStanding(facts);
        Answer parsed;
        String firstReply;
        String rewriteReply = null;
        String rewriteReason = null;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, 1, member.getId(), MeetingCallContext.DIVERGENCE)) {
            firstReply = call(member.getModelType(), member.getMemberName(), system, prompt);
            parsed = parseAnswer(firstReply, card, factIds, standing, corpora);
        }
        if (parsed.error != null) {
            rewriteReason = parsed.error;
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                    meetingId, 1, member.getId(), MeetingCallContext.DIVERGENCE_REWRITE)) {
                rewriteReply = rewriteCall(member.getModelType(), member.getMemberName(), system,
                        prompt + "\n\n【上一版作答不合格】" + parsed.error + "。请按要求重新输出完整 JSON。");
                parsed = parseAnswer(rewriteReply, card, factIds, standing, corpora);
            }
        }
        JSONObject record = new JSONObject(true);
        record.put("memberId", member.getId());
        record.put("memberName", member.getMemberName());
        if (parsed.error != null) {
            record.put("skipped", true);
            record.put("reason", "「" + member.getMemberName() + "」作答不合格：" + parsed.error);
            saveRawReplies(record, firstReply, rewriteReply);
        } else {
            record.put("skipped", false);
            record.put("answers", parsed.answers);
        }
        // Why the first version was rejected, so a rewrite can be traced afterwards.
        if (rewriteReason != null) record.put("rewriteReason", rewriteReason);
        if (parsed.error != null) {
            record.put(UNSETTLED, true);
            return record;
        }
        return save(meetingId, ANSWER, member.getId(), epoch, record);
    }

    private static void saveRawReplies(JSONObject record, String first, String rewrite) {
        JSONObject replies = new JSONObject(true);
        if (first != null) replies.put("first", first);
        if (rewrite != null) replies.put("rewrite", rewrite);
        if (!replies.isEmpty()) record.put("rawReplies", replies);
    }

    private static String memberSystem(AiMeetingMember member) {
        return "你是「" + member.getMemberName() + "」，参加一场圆桌研判。你的分析视角："
                + firstNonBlank(member.getPersona(), "独立分析") + "\n";
    }

    /**
     * Card mode: members whose answer is still invalid after the rewrite are skipped for good only if at least two
     * others answered. Otherwise the meeting pauses without storing them, so a summary is never built from one
     * person, and resuming asks them again. Crux blind answers never come here: they pause at once.
     */
    private void settleSkipped(Long meetingId, Long epoch, JSONArray answers, List<JSONObject> unsettled) {
        if (unsettled.isEmpty()) return;
        long answered = answers.stream().filter(item -> !((JSONObject) item).getBooleanValue("skipped")).count();
        if (answered < 2) {
            StringBuilder reasons = new StringBuilder();
            for (JSONObject record : unsettled) {
                if (reasons.length() > 0) reasons.append("；");
                String reason = record.getString("reason");
                reasons.append(reason.length() > 160 ? reason.substring(0, 160) + "…" : reason);
            }
            throw new Blocked("有效作答不足 2 人，会议暂停：" + reasons + "。请检查后继续会议");
        }
        for (JSONObject record : unsettled) {
            record.remove(UNSETTLED);
            save(meetingId, ANSWER, record.getLong("memberId"), epoch, record);
        }
    }

    /** A provider failure is not a bad answer: it surfaces as ModelUnavailable instead of an empty reply. */
    private String call(String model, String who, String system, String prompt) {
        return call(model, who, system, prompt, false);
    }

    private String rewriteCall(String model, String who, String system, String prompt) {
        return call(model, who, system, prompt, true);
    }

    private String call(String model, String who, String system, String prompt, boolean continuation) {
        try {
            return strictCall(model, system, prompt, continuation);
        } catch (RoundtableV2ModelCallService.PeerCallLimitExceeded limit) {
            throw limit;
        } catch (ModelCallFailed failure) {
            throw new ModelUnavailable(who, firstNonBlank(failure.getNote(), failure.getMessage())
                    + (failure.isTransient() ? "，已重试 1 次" : ""));
        } catch (RuntimeException failure) {
            throw new ModelUnavailable(who, failure.getMessage());
        }
    }

    /** Every meeting call: a passing failure (silence, dropped connection, 5xx, 429) is asked again once. */
    private String strictCall(String model, String system, String prompt) {
        return strictCall(model, system, prompt, false);
    }

    private String strictCall(String model, String system, String prompt, boolean continuation) {
        try {
            return recordedCall(model, system, prompt, continuation);
        } catch (ModelCallFailed failure) {
            if (!failure.isTransient()) throw failure;
            log.warn("Model {} failed ({}), asking again in {} ms", model, failure.getKind(), modelRetryWaitMs);
            pauseQuietly(modelRetryWaitMs);
            return recordedCall(model, system, prompt, true);
        }
    }

    private String recordedCall(String model, String system, String prompt, boolean continuation) {
        return modelCallService == null ? orchestrator.callModelStrict(model, system, prompt, null)
                : modelCallService.call(model, system, prompt, continuation,
                        () -> orchestrator.callModelStrict(model, system, prompt, null));
    }

    private MeetingCallContext.Scope modelCallScope(Long meetingId, Long epoch) {
        return modelCallService == null ? () -> { } : modelCallService.enter(meetingId, epoch);
    }

    private static String answerPrompt(JSONObject card, JSONArray facts) {
        return answerPrompt(card, facts, Set.of());
    }

    private static String answerPrompt(JSONObject card, JSONArray facts, Set<String> addedAfterAnswer) {
        StringBuilder sb = new StringBuilder(cardAndFacts(card, facts, addedAfterAnswer));
        if (outcomeOf(card) != null) {
            sb.append("\n结果题 OUTCOME 不选单个选项，而是在 probabilities 里给每个区间打概率（0–1，合计为 1），")
                    .append("例如 {\"questionId\":\"OUTCOME\",\"probabilities\":{\"A\":0.1,\"B\":0.2,\"C\":0.4,\"D\":0.2,\"E\":0.1},")
                    .append("\"reasons\":[...],\"falsifier\":\"\"}；理由里不要写概率数字。");
        }
        sb.append("\n【作答要求】对每个子问题各选一个选项；每个选择给 1–3 条理由，每条理由注明引用的事实编号；")
                .append("再写一个会推翻你判断的信号（falsifier）。理由里的数字只能来自上面的事实，")
                .append("低置信事实可以用，但它没有经过交叉核实。每条理由写明用法 use：“依据”表示你拿所引事实支撑判断，")
                .append("“反驳”表示你指出它不可信、不采信它；标为“不能作依据”的事实只能写在“反驳”里。\n");
        sb.append("只输出 JSON：{\"answers\":[{\"questionId\":\"Q1\",\"optionId\":\"A\",")
                .append("\"reasons\":[{\"text\":\"\",\"factIds\":[\"F-1\"],\"use\":\"依据\"}],\"falsifier\":\"\"}]}");
        return sb.toString();
    }

    /**
     * Where each checked fact stands for a reason: the source rejected it (cite it only to rebut it), or two checks
     * disagree (it may support a reason only together with another fact).
     */
    private static Map<String, String> factStanding(JSONArray facts) {
        Map<String, String> standing = new HashMap<>();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            if (fact.getBooleanValue("disputed")) standing.put(fact.getString("id"), DISPUTED);
            else if (isRejectedBySource(sourceCheckStatus(fact))) standing.put(fact.getString("id"), REBUT);
            else if (fact.getBooleanValue("singleModel")) standing.put(fact.getString("id"), SINGLE_MODEL);
            else if (fact.getBooleanValue("heldForReview")) standing.put(fact.getString("id"), HELD);
        }
        return standing;
    }

    private static String cardAndFacts(JSONObject card, JSONArray facts) {
        return cardAndFacts(card, facts, Set.of());
    }

    private static String cardAndFacts(JSONObject card, JSONArray facts, Set<String> addedAfterAnswer) {
        return cardAndFacts(card, facts, addedAfterAnswer, false);
    }

    private static String cardAndFacts(JSONObject card, JSONArray facts, Set<String> addedAfterAnswer, boolean crux) {
        StringBuilder sb = new StringBuilder();
        sb.append("【问题卡】\n议题：").append(card.getString("topic"));
        if (!blank(card.getString("horizon"))) sb.append("；展望期：").append(card.getString("horizon"));
        sb.append("；截至：").append(card.getString("asOf")).append(crux ? "\n结果题：\n" : "\n子问题：\n");
        for (Object item : card.getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            sb.append(question.getString("id")).append(" ").append(question.getString("title"))
                    .append(isProbability(question) ? (crux ? "（给每个区间打百分比，合计为 100%）"
                            : "（结果题：给每个区间打概率，合计为 1）") : "").append("：");
            List<String> options = new ArrayList<>();
            for (Object option : question.getJSONArray("options")) {
                JSONObject json = (JSONObject) option;
                options.add(json.getString("id") + " " + json.getString("label"));
            }
            sb.append(String.join(" / ", options)).append("\n");
        }
        sb.append("\n【事实底稿】只能引用这里的事实；L 为低置信资料，G 为没能核实的缺口。\n");
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            String tier = fact.getString("tier");
            String checked = sourceCheckStatus(fact);
            boolean disputed = fact.getBooleanValue("disputed");
            String label = disputed ? "核对有争议，不能单独作依据" : factLabel(tier, checked);
            if (!disputed && !isRejectedBySource(checked) && fact.getBooleanValue("singleModel")) {
                label += "，只有一个模型核实，不能单独作依据";
            } else if (!disputed && !isRejectedBySource(checked) && fact.getBooleanValue("heldForReview")) {
                label += "，公司类数据验证期，不能单独作依据";
            }
            sb.append(fact.getString("id")).append(" [").append(label).append("] ");
            JSONObject challenge = fact.getJSONObject("challengeCheck");
            if (challenge == null) challenge = fact.getJSONObject("sourceCheck");
            if (challenge != null && challenge.getBooleanValue("userChallenge")) {
                String verdict = challenge.getString("status");
                String verdictLabel = CodexSourceVerifier.CONTRADICTED.equals(verdict) ? "与原文矛盾"
                        : CodexSourceVerifier.VERIFIED.equals(verdict) ? "原文支持"
                        : CodexSourceVerifier.UNAVAILABLE.equals(verdict) ? "未能核对"
                        : CodexSourceVerifier.EVENT_NOT_FOUND.equals(verdict) ? "原文未提及这件事" : "部分核实";
                sb.append("【你质疑后原文复核：").append(verdictLabel).append("——")
                        .append(firstNonBlank(challenge.getString("explanation"), "见原文核对判定"))
                        .append("；质疑理由：").append(challenge.getString("challengeReason")).append("】 ");
            }
            if (addedAfterAnswer.contains(fact.getString("id"))) sb.append("【你作答之后由用户加入】 ");
            if ("G".equals(tier)) {
                sb.append(fact.getString("question")).append("（未能核实）");
            } else {
                sb.append(fact.getString("statement"));
                if (!blank(fact.getString("limitation"))) sb.append("（限制：").append(fact.getString("limitation")).append("）");
                if ("L".equals(tier) && CodexSourceVerifier.PARTIAL.equals(checked)) {
                    String missing = fact.getJSONObject("sourceCheck").getString("explanation");
                    if (!blank(missing)) sb.append("（部分核实：").append(missing).append("）");
                }
                if (disputed) {
                    JSONObject appeal = fact.getJSONObject("sourceCheck").getJSONObject("appeal");
                    sb.append("（第一次核对：").append(checked).append("；议员异议后复核：")
                            .append(appeal.getJSONObject("recheck").getString("status")).append("）");
                } else if (isRejectedBySource(checked)) {
                    String why = fact.getJSONObject("sourceCheck").getString("explanation");
                    sb.append("（原文核对：").append(blank(why) ? "原文不支持这个说法" : why)
                            .append(CodexSourceVerifier.EVENT_NOT_FOUND.equals(checked) ? "；原文说的另一件事见 " : "；原文的说法见 ")
                            .append(fact.getString("id")).append("R）");
                }
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    /** A checked fact says what the source check found; a low-confidence fact it could not settle keeps its tier. */
    private static String factLabel(String tier, String checked) {
        if (CodexSourceVerifier.CONTRADICTED.equals(checked)) return "原文不支持，不能作依据";
        if (CodexSourceVerifier.EVENT_NOT_FOUND.equals(checked)) return "事件未找到，不能作依据";
        if ("F".equals(tier)) return CodexSourceVerifier.VERIFIED.equals(checked) ? "原文核实" : "已核实";
        if ("L".equals(tier)) {
            return CodexSourceVerifier.PARTIAL.equals(checked) ? "部分核实"
                    : CodexSourceVerifier.NOT_FOUND.equals(checked) ? "原文未找到"
                    : CodexSourceVerifier.UNAVAILABLE.equals(checked) ? "未能核对" : "低置信";
        }
        return "缺口";
    }

    private static Answer parseAnswer(String reply, JSONObject card, Set<String> factIds, Map<String, String> standing,
                                      String[] corpora) {
        JSONObject root = parseObject(reply);
        if (root == null || root.getJSONArray("answers") == null) return Answer.invalid("没有 answers 数组");
        Map<String, JSONObject> byQuestion = new LinkedHashMap<>();
        for (Object item : root.getJSONArray("answers")) {
            if (!(item instanceof JSONObject)) return Answer.invalid("answers 里有非对象条目");
            JSONObject answer = (JSONObject) item;
            if (byQuestion.put(answer.getString("questionId"), answer) != null) {
                return Answer.invalid("子问题 " + answer.getString("questionId") + " 回答了不止一次");
            }
        }
        // Every problem is collected, so the one rewrite can fix all of them instead of tripping the next check.
        List<String> problems = new ArrayList<>();
        List<String> unsourced = new ArrayList<>();
        JSONArray normalized = new JSONArray();
        for (Object item : card.getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            String questionId = question.getString("id");
            JSONObject answer = byQuestion.remove(questionId);
            if (answer == null) {
                problems.add("没有回答子问题 " + questionId);
                continue;
            }
            String optionId = null;
            JSONObject probabilities = null;
            if (isProbability(question)) {
                probabilities = parseProbabilities(question, answer.getJSONObject("probabilities"));
                if (probabilities == null) problems.add("结果题 " + questionId + " 必须给每个区间一个 0–1 的概率，且合计为 1");
            } else {
                optionId = answer.getString("optionId");
                if (optionLabel(question, optionId) == null) problems.add("子问题 " + questionId + " 没有选项 " + optionId);
            }
            JSONArray reasons = answer.getJSONArray("reasons");
            if (reasons == null || reasons.isEmpty()) {
                problems.add("子问题 " + questionId + " 至少要有 1 条理由");
                continue;
            }
            // More than three reasons is a length issue, not a reasoning one: keep the first three.
            List<Object> kept = reasons.size() > 3 ? reasons.subList(0, 3) : reasons;
            JSONArray cleanReasons = new JSONArray();
            for (Object reasonItem : kept) {
                if (!(reasonItem instanceof JSONObject)) {
                    problems.add("子问题 " + questionId + " 的理由格式不对");
                    continue;
                }
                JSONObject reason = (JSONObject) reasonItem;
                String text = reason.getString("text");
                if (blank(text)) {
                    problems.add("子问题 " + questionId + " 有空理由");
                    continue;
                }
                JSONArray cited = reason.getJSONArray("factIds") == null ? new JSONArray() : reason.getJSONArray("factIds");
                for (Object id : cited) {
                    if (!factIds.contains(String.valueOf(id))) problems.add("引用了不存在的事实编号 " + id);
                }
                // A reason relies on what it cites unless it says it rebuts it.
                String use = REBUT.equals(String.valueOf(reason.getString("use")).trim()) ? REBUT : SUPPORT;
                if (SUPPORT.equals(use)) {
                    for (Object id : cited) {
                        if (REBUT.equals(standing.get(String.valueOf(id)))) {
                            problems.add("理由把不能作依据的 " + id + " 当作依据：只能在“反驳”里引用它，要用就改引原文的说法 " + id + "R");
                        }
                    }
                    if (!cited.isEmpty() && cited.stream().allMatch(id -> DISPUTED.equals(standing.get(String.valueOf(id))))) {
                        problems.add("核对有争议的 " + String.join("、", cited.toJavaList(String.class)) + " 不能单独作依据：要和其他事实一起用");
                    } else if (!cited.isEmpty() && cited.stream().allMatch(id -> DISPUTED.equals(standing.get(String.valueOf(id)))
                            || SINGLE_MODEL.equals(standing.get(String.valueOf(id))) || HELD.equals(standing.get(String.valueOf(id))))) {
                        boolean onlyHeld = cited.stream().noneMatch(id -> SINGLE_MODEL.equals(standing.get(String.valueOf(id))));
                        problems.add((onlyHeld ? "验证期的公司类数据 " : "只有一个模型核实的 ")
                                + String.join("、", cited.toJavaList(String.class)) + " 不能单独作依据：要和其他事实一起用");
                    }
                }
                String gated = gateNumbers(text, corpora);
                if (gated == null) unsourced.add(text);
                JSONObject cleanReason = new JSONObject(true);
                cleanReason.put("text", gated);
                cleanReason.put("factIds", cited);
                cleanReason.put("use", use);
                cleanReasons.add(cleanReason);
            }
            String falsifier = answer.getString("falsifier");
            String gatedFalsifier = blank(falsifier) ? null : gateNumbers(falsifier, corpora);
            if (!blank(falsifier) && gatedFalsifier == null) unsourced.add(falsifier);
            String changeReason = answer.getString("changeReason");
            String gatedChange = blank(changeReason) ? null : gateNumbers(changeReason, corpora);
            if (!blank(changeReason) && gatedChange == null) unsourced.add(changeReason);
            JSONObject clean = new JSONObject(true);
            clean.put("questionId", questionId);
            if (probabilities != null) clean.put("probabilities", probabilities);
            else clean.put("optionId", optionId);
            clean.put("reasons", cleanReasons);
            clean.put("falsifier", gatedFalsifier);
            if (gatedChange != null) clean.put("changeReason", gatedChange);
            normalized.add(clean);
        }
        if (!byQuestion.isEmpty()) problems.add("回答了问题卡里没有的子问题 " + byQuestion.keySet());
        if (problems.isEmpty() && unsourced.isEmpty()) return new Answer(normalized, null);
        StringBuilder error = new StringBuilder(String.join("；", problems));
        if (!problems.isEmpty()) error.append("。");
        if (!unsourced.isEmpty()) error.append(unsupportedNumbers(String.join("\n", unsourced), corpora));
        return Answer.invalid(error.toString());
    }

    /** Low-confidence numbers are labelled; returns null when a number has no source in the fact base. */
    private static String gateNumbers(String text, String[] corpora) {
        ReviewedNumberGate.Audit audit = ReviewedNumberGate.audit(text, corpora[0], corpora[1], null);
        return audit.hasUnsupported() ? null : audit.label(text);
    }

    private static String unsupportedNumbers(String text, String[] corpora) {
        return ReviewedNumberGate.rewriteInstruction(ReviewedNumberGate.audit(text, corpora[0], corpora[1], null));
    }

    /** Interval bounds of the outcome question are definitions, so members may cite them like facts. */
    private static String[] corpora(JSONArray facts, JSONObject card) {
        StringBuilder verified = new StringBuilder();
        StringBuilder provisional = new StringBuilder();
        JSONObject outcome = outcomeOf(card);
        if (outcome != null) {
            for (Object option : outcome.getJSONArray("options")) {
                verified.append(((JSONObject) option).getString("label")).append('\n');
            }
        }
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            StringBuilder target = "F".equals(fact.getString("tier")) ? verified
                    : "L".equals(fact.getString("tier")) ? provisional : null;
            if (target == null) continue;
            target.append(fact.getString("statement")).append('\n');
            if (fact.get("value") != null) {
                target.append(fact.get("value")).append(fact.getString("unit") == null ? "" : fact.getString("unit"))
                        .append('\n');
            }
        }
        return new String[]{verified.toString(), provisional.toString()};
    }

    private static JSONObject withOutcome(JSONObject card, JSONObject outcome) {
        if (outcome == null) return card;
        JSONObject working = JSON.parseObject(card.toJSONString());
        working.getJSONArray("subQuestions").add(outcome);
        return working;
    }

    private static JSONObject outcomeOf(JSONObject card) {
        if (card == null || card.getJSONArray("subQuestions") == null) return null;
        for (Object item : card.getJSONArray("subQuestions")) {
            if (isProbability((JSONObject) item)) return (JSONObject) item;
        }
        return null;
    }

    private static boolean isProbability(JSONObject question) {
        return PROBABILITY.equals(question.getString("kind"));
    }

    /** Every interval needs a probability in [0, 1] and the total must be 1 within rounding; null otherwise. */
    private static JSONObject parseProbabilities(JSONObject question, JSONObject raw) {
        if (raw == null) return null;
        JSONObject clean = new JSONObject(true);
        double total = 0;
        Set<String> ids = new HashSet<>();
        for (Object item : question.getJSONArray("options")) {
            String id = ((JSONObject) item).getString("id");
            ids.add(id);
            Double value;
            try {
                value = raw.getDouble(id);
            } catch (RuntimeException notANumber) {
                return null;
            }
            if (value == null || value < 0 || value > 1) return null;
            clean.put(id, value);
            total += value;
        }
        if (!ids.containsAll(raw.keySet()) || Math.abs(total - 1.0) > 0.01) return null;
        return clean;
    }

    private static Set<String> factIds(JSONArray facts) {
        Set<String> ids = new HashSet<>();
        for (Object item : facts) ids.add(((JSONObject) item).getString("id"));
        return ids;
    }

    // ---- P3 agenda (program only) ----

    /** Picks the most split disputes with one representative per leading side, and the leading consensus. */
    private JSONObject agenda(Long meetingId, Long epoch, int round, JSONObject card, JSONArray answers,
                              Set<String> onlyQuestions) {
        String kind = round == 1 ? AGENDA : AGENDA + SECOND_ROUND;
        JSONObject stored = loadObject(meetingId, kind, MEETING_LEVEL);
        if (stored != null) return stored;
        JSONObject firstRound = summarize(card, answers);
        List<JSONObject> disputes = firstRound.getJSONArray("disputes").toJavaList(JSONObject.class);
        if (onlyQuestions != null) disputes.removeIf(dispute -> !onlyQuestions.contains(dispute.getString("questionId")));
        disputes.sort((left, right) -> Double.compare(topShare(left), topShare(right)));
        JSONArray chosen = new JSONArray();
        for (JSONObject dispute : disputes.subList(0, Math.min(MAX_CROSS_EXAMS, disputes.size()))) {
            List<JSONObject> positions = dispute.getJSONArray("positions").toJavaList(JSONObject.class);
            positions.sort((left, right) -> Integer.compare(
                    right.getJSONArray("members").size(), left.getJSONArray("members").size()));
            JSONObject entry = new JSONObject(true);
            entry.put("questionId", dispute.getString("questionId"));
            entry.put("title", dispute.getString("title"));
            entry.put("a", side(positions.get(0)));
            entry.put("b", side(positions.get(1)));
            chosen.add(entry);
        }
        JSONObject redTeam = null;
        JSONObject leading = null;
        for (Object item : round == 1 ? firstRound.getJSONArray("conclusions") : new JSONArray()) {
            JSONObject conclusion = (JSONObject) item;
            if (leading == null || conclusion.getIntValue("support") > leading.getIntValue("support")) leading = conclusion;
        }
        if (leading != null) {
            JSONArray supporters = leading.getJSONArray("members");
            JSONObject devil = supporters.getJSONObject(supporters.size() - 1);
            redTeam = new JSONObject(true);
            redTeam.put("questionId", leading.getString("questionId"));
            redTeam.put("title", leading.getString("title"));
            redTeam.put("optionId", leading.getString("optionId"));
            redTeam.put("optionLabel", leading.getString("optionLabel"));
            redTeam.put("memberId", devil.get("memberId"));
            redTeam.put("memberName", devil.getString("memberName"));
        }
        JSONObject agenda = new JSONObject(true);
        agenda.put("disputes", chosen);
        agenda.put("redTeam", redTeam);
        return save(meetingId, kind, MEETING_LEVEL, epoch, agenda);
    }

    private static double topShare(JSONObject dispute) {
        int top = 0;
        for (Object position : dispute.getJSONArray("positions")) {
            top = Math.max(top, ((JSONObject) position).getJSONArray("members").size());
        }
        return dispute.getIntValue("total") == 0 ? 1.0 : (double) top / dispute.getIntValue("total");
    }

    private static JSONObject side(JSONObject position) {
        JSONObject first = position.getJSONArray("members").getJSONObject(0);
        JSONObject side = new JSONObject(true);
        side.put("memberId", first.get("memberId"));
        side.put("memberName", first.getString("memberName"));
        side.put("optionId", position.getString("optionId"));
        side.put("optionLabel", position.getString("optionLabel"));
        side.put("reasons", first.getJSONArray("reasons"));
        return side;
    }

    // ---- P5 paired cross-examination and consensus red team ----

    private JSONObject crossExam(Long meetingId, Long epoch, String kind, JSONObject card, JSONArray facts,
                                 JSONObject dispute, Map<Long, AiMeetingMember> membersById) {
        JSONObject stored = loadObject(meetingId, kind, MEETING_LEVEL);
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        JSONObject a = dispute.getJSONObject("a");
        JSONObject b = dispute.getJSONObject("b");
        AiMeetingMember asker = membersById.get(a.getLong("memberId"));
        AiMeetingMember answerer = membersById.get(b.getLong("memberId"));
        String[] corpora = corpora(facts, card);
        String topic = "子问题 " + dispute.getString("questionId") + " " + dispute.getString("title");
        JSONObject record = new JSONObject(true);
        record.put("questionId", dispute.getString("questionId"));
        record.put("title", dispute.getString("title"));
        record.put("a", a);
        record.put("b", b);
        String question = gatedText(meetingId, asker, MeetingCallContext.CROSS_EXAM, MeetingCallContext.CROSS_EXAM_REWRITE,
                memberSystem(asker), cardAndFacts(card, facts) + "\n【质询任务】" + topic + "：你选择了「"
                        + a.getString("optionLabel") + "」，「" + b.getString("memberName") + "」选择了「"
                        + b.getString("optionLabel") + "」。对方公开的理由：\n" + reasonsText(b.getJSONArray("reasons"))
                        + "请针对对方理由中最关键的证据或推理漏洞提出一个质询，不超过 200 字。"
                        + "数字只能来自事实底稿。如果你认为对方引用的某条事实本身可能有误（数字、增减方向、时间，或这件事是否真的发生），"
                        + "在质询末尾另起一行写：【事实质疑】事实编号：可疑之处。程序会打开原文核对，不靠辩论定。直接输出质询内容。", corpora);
        if (question == null) {
            record.put("failed", true);
            record.put("reason", "质询内容含有资料里找不到来源的数字，重写后仍不合格");
            return save(meetingId, kind, MEETING_LEVEL, epoch, record);
        }
        record.put("question", question);
        JSONArray challenged = factChallenges(question, asker.getMemberName());
        if (!challenged.isEmpty()) record.put("factChallenges", challenged);
        facts = currentFacts(meetingId, facts);
        corpora = corpora(facts, card);
        String reply = gatedText(meetingId, answerer, MeetingCallContext.CROSS_EXAM, MeetingCallContext.CROSS_EXAM_REWRITE,
                memberSystem(answerer), cardAndFacts(card, facts) + "\n【回应质询】" + topic + "：你选择了「"
                        + b.getString("optionLabel") + "」。「" + a.getString("memberName") + "」对你的质询：\n"
                        + question + "\n请正面回应：开头先写立场【接受】、【部分接受】或【反驳】，再说明依据，不超过 200 字。"
                        + "数字只能来自事实底稿。直接输出回应内容。", corpora);
        record.put("failed", false);
        if (reply == null) {
            record.put("replyFailed", true);
        } else {
            record.put("reply", reply);
            java.util.regex.Matcher stance = STANCE.matcher(reply);
            if (stance.find()) record.put("stance", stance.group(1));
        }
        return save(meetingId, kind, MEETING_LEVEL, epoch, record);
    }

    private JSONObject redTeam(Long meetingId, Long epoch, JSONObject card, JSONArray facts, JSONObject target,
                               Map<Long, AiMeetingMember> membersById) {
        JSONObject stored = loadObject(meetingId, RED_TEAM, MEETING_LEVEL);
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        AiMeetingMember member = membersById.get(target.getLong("memberId"));
        String argument = gatedText(meetingId, member, MeetingCallContext.RED_TEAM, MeetingCallContext.RED_TEAM_REWRITE,
                memberSystem(member), cardAndFacts(card, facts) + "\n【红队任务】多数议员在子问题 "
                        + target.getString("questionId") + " " + target.getString("title") + " 上选择了「"
                        + target.getString("optionLabel") + "」。请站在反方论证这条结论最可能错在哪里："
                        + "列出 1–2 个最可能的失败原因，并说明需要什么证据才能确认或排除，不超过 250 字。"
                        + "数字只能来自事实底稿。直接输出论证内容。", corpora(facts, card));
        JSONObject record = new JSONObject(true);
        record.putAll(target);
        record.put("failed", argument == null);
        if (argument != null) record.put("argument", argument);
        return save(meetingId, RED_TEAM, MEETING_LEVEL, epoch, record);
    }

    /** Same policy as member answers: one rewrite for unsourced numbers, then the turn is dropped (null). */
    private String gatedText(Long meetingId, AiMeetingMember member, String stage, String rewriteStage,
                             String system, String prompt, String[] corpora) {
        String reply;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, member.getId(), stage)) {
            reply = call(member.getModelType(), member.getMemberName(), system, prompt);
        }
        String gated = blank(reply) ? null : gateNumbers(reply.trim(), corpora);
        if (gated != null) return gated;
        String why = blank(reply) ? "没有输出内容" : unsupportedNumbers(reply, corpora);
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, member.getId(), rewriteStage)) {
            reply = rewriteCall(member.getModelType(), member.getMemberName(), system, prompt + "\n\n【上一版不合格】" + why);
        }
        return blank(reply) ? null : gateNumbers(reply.trim(), corpora);
    }

    private static String reasonsText(JSONArray reasons) {
        StringBuilder sb = new StringBuilder();
        for (Object item : reasons) {
            JSONObject reason = (JSONObject) item;
            sb.append("- ").append(reason.getString("text"));
            JSONArray cited = reason.getJSONArray("factIds");
            if (cited != null && !cited.isEmpty()) sb.append("（").append(String.join("、", cited.toJavaList(String.class))).append("）");
            sb.append("\n");
        }
        return sb.toString();
    }

    // ---- P6 anonymous re-estimate ----

    private JSONObject finalAnswer(Long meetingId, Long epoch, String kind, JSONObject card, JSONArray facts,
                                   JSONArray answers, JSONArray crossExams, JSONObject redTeam, JSONObject first,
                                   AiMeetingMember member, String roundNotes, String humanNotes) {
        JSONObject stored = loadObject(meetingId, kind, member.getId());
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        JSONObject record = new JSONObject(true);
        record.put("memberId", member.getId());
        record.put("memberName", member.getMemberName());
        if (first.getBooleanValue("skipped")) {
            record.put("skipped", true);
            record.put("reason", "首轮作答无效，未参加再估");
            return save(meetingId, kind, member.getId(), epoch, record);
        }
        int round = (FINAL_ANSWER + SECOND_ROUND).equals(kind) ? 2 : 1;
        String inputKind = round == 1 ? REESTIMATE_INPUT : REESTIMATE_INPUT + SECOND_ROUND;
        Set<String> addedAfterAnswer = factsAddedAfterAnswer(meetingId, member.getId());
        String system = memberSystem(member) + "这是匿名再估：你能看到其他人选择的分布和交锋记录，但看不到是谁选的。只输出 JSON。";
        String prompt = answerPrompt(card, facts, addedAfterAnswer)
                + "\n\n【再估任务】" + reestimateContext(card, answers, crossExams, redTeam, first)
                + roundNotes + humanNotes + "请重新作答全部子问题，格式同上；如果某题改了选项，在该题加 changeReason 说明原因。";
        JSONObject input = loadObject(meetingId, inputKind, member.getId());
        if (input == null) {
            input = new JSONObject(true);
            input.put("memberId", member.getId());
            input.put("memberName", member.getMemberName());
            input.put("round", round);
            input.put("system", system);
            input.put("prompt", prompt);
            JSONObject summary = new JSONObject(true);
            summary.put("factCount", facts.size());
            JSONArray marked = new JSONArray();
            for (Object item : facts) {
                String id = ((JSONObject) item).getString("id");
                if (addedAfterAnswer.contains(id)) marked.add(id);
            }
            summary.put("addedAfterAnswerIds", marked);
            summary.put("crossExams", crossExams);
            summary.put("redTeam", redTeam != null && !redTeam.getBooleanValue("failed") ? redTeam : null);
            summary.put("userNotesIncluded", !blank(humanNotes));
            input.put("summary", summary);
            input = save(meetingId, inputKind, member.getId(), epoch, input);
        }
        // A resumed attempt uses the first stored input, even if later interventions added facts.
        system = input.getString("system");
        prompt = input.getString("prompt");
        String[] corpora = corpora(facts, card);
        Set<String> factIds = factIds(facts);
        Map<String, String> standing = factStanding(facts);
        Answer parsed;
        String firstReply;
        String rewriteReply = null;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                meetingId, round, member.getId(), MeetingCallContext.REESTIMATE)) {
            firstReply = call(member.getModelType(), member.getMemberName(), system, prompt);
            parsed = parseAnswer(firstReply, card, factIds, standing, corpora);
        }
        // An outcome moved 5 points or more with no reason is asked for one once. The answer itself was valid, so a
        // rewrite that breaks the format keeps it, and one that still gives no reason is kept and marked.
        Answer valid = null;
        if (parsed.error == null) {
            Map<String, Double> unexplained = unexplainedOutcomeMoves(card, first.getJSONArray("answers"), parsed.answers);
            if (!unexplained.isEmpty()) {
                valid = parsed;
                parsed = Answer.invalid(unexplainedOutcomeNote(unexplained));
            }
        }
        String rewriteReason = parsed.error;
        if (parsed.error != null) {
            try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(
                    meetingId, round, member.getId(), MeetingCallContext.REESTIMATE_REWRITE)) {
                rewriteReply = rewriteCall(member.getModelType(), member.getMemberName(), system,
                        prompt + "\n\n【上一版作答不合格】" + parsed.error + "。请按要求重新输出完整 JSON。");
                parsed = parseAnswer(rewriteReply, card, factIds, standing, corpora);
            }
        }
        if (parsed.error != null && valid != null) parsed = valid;
        record.put("skipped", false);
        if (parsed.error != null) {
            // A failed re-estimate must not erase a valid first-round position.
            record.put("fallback", true);
            record.put("reason", parsed.error);
            saveRawReplies(record, firstReply, rewriteReply);
            record.put("answers", first.getJSONArray("answers"));
        } else {
            record.put("fallback", false);
            record.put("answers", parsed.answers);
            Map<String, Double> unexplained = unexplainedOutcomeMoves(card, first.getJSONArray("answers"), parsed.answers);
            if (!unexplained.isEmpty()) record.put("unexplainedOutcome", new ArrayList<>(unexplained.keySet()));
        }
        if (rewriteReason != null) record.put("rewriteReason", rewriteReason);
        return save(meetingId, kind, member.getId(), epoch, record);
    }

    private static String reestimateContext(JSONObject card, JSONArray answers, JSONArray crossExams,
                                            JSONObject redTeam, JSONObject first) {
        StringBuilder sb = new StringBuilder("你上一轮的选择：");
        for (Object item : first.getJSONArray("answers")) {
            JSONObject choice = (JSONObject) item;
            JSONObject probabilities = choice.getJSONObject("probabilities");
            String picked = choice.getString("optionId");
            if (probabilities != null) {
                List<String> parts = new ArrayList<>();
                for (String id : probabilities.keySet()) parts.add(id + " " + Math.round(probabilities.getDoubleValue(id) * 100) + "%");
                picked = String.join(" / ", parts);
            }
            sb.append(choice.getString("questionId")).append("=").append(picked).append("；");
        }
        sb.append("\n各子问题的匿名分布：\n");
        for (Object item : card.getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            if (isProbability(question)) {
                JSONObject pooled = outcomeSummary(question, answeredOnly(answers));
                List<String> means = new ArrayList<>();
                for (Object option : pooled.getJSONArray("options")) {
                    JSONObject json = (JSONObject) option;
                    means.add(json.getString("id") + " " + json.getString("label") + " 平均 "
                            + Math.round(json.getDoubleValue("mean") * 100) + "%");
                }
                sb.append(question.getString("id")).append(" ").append(question.getString("title")).append("：")
                        .append(String.join(" / ", means)).append("\n");
                continue;
            }
            List<String> counts = new ArrayList<>();
            for (Object optionItem : question.getJSONArray("options")) {
                JSONObject option = (JSONObject) optionItem;
                int count = 0;
                for (Object answerItem : answers) {
                    JSONObject answer = (JSONObject) answerItem;
                    if (answer.getBooleanValue("skipped")) continue;
                    for (Object choice : answer.getJSONArray("answers")) {
                        JSONObject json = (JSONObject) choice;
                        if (question.getString("id").equals(json.getString("questionId"))
                                && option.getString("id").equals(json.getString("optionId"))) count++;
                    }
                }
                counts.add(option.getString("id") + " " + option.getString("label") + " " + count + " 人");
            }
            sb.append(question.getString("id")).append(" ").append(question.getString("title")).append("：")
                    .append(String.join(" / ", counts)).append("\n");
        }
        sb.append("【交锋记录】\n");
        for (Object item : crossExams) {
            JSONObject exam = (JSONObject) item;
            sb.append(exam.getString("questionId")).append(" ").append(exam.getString("title")).append("：");
            if (exam.getBooleanValue("failed")) {
                sb.append("质询未能完成。\n");
                continue;
            }
            sb.append("质询：").append(exam.getString("question")).append("\n回应：")
                    .append(exam.getString("reply") == null ? "未回应" : exam.getString("reply")).append("\n");
        }
        if (redTeam != null && !redTeam.getBooleanValue("failed")) {
            sb.append("【红队对「").append(redTeam.getString("title")).append("：").append(redTeam.getString("optionLabel"))
                    .append("」的反方论证】\n").append(redTeam.getString("argument")).append("\n");
        }
        return sb.toString();
    }

    // ---- S5 dispute classification, evidence top-up and the second-round trigger ----

    /**
     * The moderator names each remaining dispute's type, crux and (for fact disputes) the question that
     * would settle it. Invalid entries get one rewrite; whatever is still invalid stays UNCLASSIFIED.
     */
    /** Disputes whose question no classification has seen yet; one that was tried and stayed UNCLASSIFIED counts as seen. */
    private static JSONArray notYetClassified(JSONArray disputes, JSONObject classification) {
        Set<String> seen = new HashSet<>();
        if (classification != null) {
            for (Object item : classification.getJSONArray("disputes")) seen.add(((JSONObject) item).getString("questionId"));
        }
        JSONArray unseen = new JSONArray();
        for (Object item : disputes) {
            if (!seen.contains(((JSONObject) item).getString("questionId"))) unseen.add(item);
        }
        return unseen;
    }

    private static JSONObject withLateClassification(JSONObject classification, JSONObject late) {
        if (classification == null) return late;
        JSONObject merged = new JSONObject(true);
        merged.putAll(classification);
        merged.put("disputes", concat(classification.getJSONArray("disputes"), late.getJSONArray("disputes")));
        return merged;
    }

    private JSONObject classify(Long meetingId, Long epoch, String kind, JSONObject card, JSONArray facts,
                                JSONArray disputes, JSONArray crossExams) {
        JSONObject stored = loadObject(meetingId, kind, MEETING_LEVEL);
        if (stored != null) return stored;
        facts = currentFacts(meetingId, facts);
        String model = orchestrator.resolveMeetingModelType(meetingId);
        String system = "你是中立的会议主持人，负责判断分歧的根源，不表达立场。只输出 JSON。";
        String prompt = cardAndFacts(card, facts) + "\n【仍存在的分歧】\n" + disputesText(disputes, crossExams)
                + "\n对每条分歧判断类型：FACT（双方依据的事实不同，能靠补充证据裁决）/ INTERPRETATION（事实相同，"
                + "权重或因果判断不同）/ ASSUMPTION（对未来的假设不同）/ RISK_PREFERENCE（判断相同，行动取向不同）。"
                + "写出关键分歧点，格式“若……，则……；否则……”。FACT 类必须给一道能裁决它的取证题，只问一个可以核实的事实。\n"
                + "只输出 JSON：{\"disputes\":[{\"questionId\":\"Q1\",\"type\":\"FACT\",\"crux\":\"\",\"evidenceQuestion\":\"\"}]}";
        Set<String> expected = new LinkedHashSet<>();
        for (Object item : disputes) expected.add(((JSONObject) item).getString("questionId"));
        Map<String, JSONObject> valid;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.CLASSIFY)) {
            valid = parseClassification(call(model, "主持人", system, prompt), expected);
        }
        if (valid.size() < expected.size()) {
            Set<String> missing = new LinkedHashSet<>(expected);
            missing.removeAll(valid.keySet());
            try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.CLASSIFY_REWRITE)) {
                Map<String, JSONObject> retried = parseClassification(rewriteCall(model, "主持人", system, prompt
                        + "\n\n【上一版不合格】这些分歧缺少合格的类型、关键分歧点或取证题：" + missing
                        + "。请重新输出全部分歧的完整 JSON。"), expected);
                for (Map.Entry<String, JSONObject> entry : retried.entrySet()) valid.putIfAbsent(entry.getKey(), entry.getValue());
            }
        }
        JSONArray classified = new JSONArray();
        for (String questionId : expected) {
            JSONObject entry = valid.get(questionId);
            if (entry == null) {
                entry = new JSONObject(true);
                entry.put("questionId", questionId);
                entry.put("type", "UNCLASSIFIED");
            }
            classified.add(entry);
        }
        JSONObject record = new JSONObject(true);
        record.put("disputes", classified);
        return save(meetingId, kind, MEETING_LEVEL, epoch, record);
    }

    private static Map<String, JSONObject> parseClassification(String reply, Set<String> expected) {
        Map<String, JSONObject> valid = new LinkedHashMap<>();
        JSONObject root = parseObject(reply);
        JSONArray entries = root == null ? null : root.getJSONArray("disputes");
        if (entries == null) return valid;
        for (Object item : entries) {
            if (!(item instanceof JSONObject)) continue;
            JSONObject entry = (JSONObject) item;
            String questionId = entry.getString("questionId");
            String type = entry.getString("type");
            String crux = entry.getString("crux");
            String evidenceQuestion = entry.getString("evidenceQuestion");
            if (!expected.contains(questionId) || valid.containsKey(questionId) || !DISPUTE_TYPES.contains(type)
                    || blank(crux) || !(crux.contains("若") && crux.contains("则") && crux.contains("否则"))
                    || ("FACT".equals(type) && blank(evidenceQuestion))) continue;
            JSONObject clean = new JSONObject(true);
            clean.put("questionId", questionId);
            clean.put("type", type);
            clean.put("crux", crux.trim());
            if ("FACT".equals(type)) clean.put("evidenceQuestion", evidenceQuestion.trim());
            valid.put(questionId, clean);
        }
        return valid;
    }

    private static String disputesText(JSONArray disputes, JSONArray crossExams) {
        StringBuilder sb = new StringBuilder();
        for (Object item : disputes) {
            JSONObject dispute = (JSONObject) item;
            sb.append(dispute.getString("questionId")).append(" ").append(dispute.getString("title")).append("\n");
            for (Object positionItem : dispute.getJSONArray("positions")) {
                JSONObject position = (JSONObject) positionItem;
                sb.append("  选「").append(position.getString("optionLabel")).append("」：\n");
                for (Object memberItem : position.getJSONArray("members")) {
                    JSONObject member = (JSONObject) memberItem;
                    sb.append("  ").append(member.getString("memberName")).append("\n  ")
                            .append(reasonsText(member.getJSONArray("reasons")).replace("\n", "\n  "));
                }
            }
            for (Object examItem : crossExams) {
                JSONObject exam = (JSONObject) examItem;
                if (!dispute.getString("questionId").equals(exam.getString("questionId"))
                        || exam.getBooleanValue("failed")) continue;
                sb.append("  质询：").append(exam.getString("question")).append("\n  回应：")
                        .append(exam.getString("reply") == null ? "未回应" : exam.getString("reply")).append("\n");
            }
        }
        return sb.toString();
    }

    /** Fact disputes get their evidence question searched, at most {@link #TOP_UP_BUDGET} per meeting. */
    private JSONObject topUp(Long meetingId, Long epoch, JSONObject card, JSONArray facts, JSONObject classification) {
        JSONObject stored = loadObject(meetingId, TOP_UP, MEETING_LEVEL);
        if (stored != null) return stored;
        int[] next = {maxIndex(facts, "F"), maxIndex(facts, "L"), maxIndex(facts, "G")};
        JSONArray added = new JSONArray();
        JSONObject byQuestion = new JSONObject(true);
        JSONArray overBudget = new JSONArray();
        if (neonOn()) {
            // The disputes within the budget are searched together; the rest stay undecided as before.
            List<JSONObject> within = new ArrayList<>();
            for (Object item : classification.getJSONArray("disputes")) {
                JSONObject entry = (JSONObject) item;
                if (!"FACT".equals(entry.getString("type"))) continue;
                if (within.size() >= TOP_UP_BUDGET) overBudget.add(entry.getString("questionId"));
                else within.add(entry);
            }
            if (!within.isEmpty()) {
                if (activeRoom(meetingId, epoch) == null) return null;
                List<String> questions = new ArrayList<>();
                for (JSONObject entry : within) questions.add(entry.getString("evidenceQuestion"));
                List<JSONArray> found = neonSearch(meetingId, null, card, questions, null, next);
                for (int i = 0; i < within.size(); i++) {
                    JSONArray ids = new JSONArray();
                    for (Object fact : found.get(i)) {
                        added.add(fact);
                        ids.add(((JSONObject) fact).getString("id"));
                    }
                    byQuestion.put(within.get(i).getString("questionId"), ids);
                }
            }
            JSONObject record = new JSONObject(true);
            record.put("added", added);
            record.put("byQuestion", byQuestion);
            record.put("overBudget", overBudget);
            return save(meetingId, TOP_UP, MEETING_LEVEL, epoch, record);
        }
        int used = 0;
        for (Object item : classification.getJSONArray("disputes")) {
            JSONObject entry = (JSONObject) item;
            if (!"FACT".equals(entry.getString("type"))) continue;
            if (used >= TOP_UP_BUDGET) {
                overBudget.add(entry.getString("questionId"));
                continue;
            }
            if (activeRoom(meetingId, epoch) == null) return null;
            used++;
            String question = entry.getString("evidenceQuestion");
            JSONArray ids = new JSONArray();
            try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.EVIDENCE_SEARCH)) {
                MeetingReviewedEvidenceService.ReviewedEvidence evidence =
                        resolveEvidence(meetingId, card.getString("asOf"), question);
                JSONArray claims = evidence.packet.getJSONArray("claims");
                JSONArray candidates = evidence.packet.getJSONArray("provisionalClaims");
                for (int i = 0; claims != null && i < claims.size(); i++) {
                    JSONObject fact = fact("F-" + (++next[0]), "F", question, claims.getJSONObject(i));
                    added.add(fact);
                    ids.add(fact.getString("id"));
                }
                for (int i = 0; candidates != null && i < candidates.size(); i++) {
                    JSONObject fact = fact("L-" + (++next[1]), "L", question, candidates.getJSONObject(i));
                    added.add(fact);
                    ids.add(fact.getString("id"));
                }
                if (ids.isEmpty()) {
                    JSONObject gap = gapFact(++next[2], question, "N8N_" + evidence.packet.getString("status"));
                    added.add(gap);
                    ids.add(gap.getString("id"));
                }
            } catch (MeetingReviewedEvidenceService.EvidenceRejected rejected) {
                JSONObject gap = gapFact(++next[2], question, rejected.getMessage());
                added.add(gap);
                ids.add(gap.getString("id"));
            }
            byQuestion.put(entry.getString("questionId"), ids);
        }
        JSONObject record = new JSONObject(true);
        record.put("added", added);
        record.put("byQuestion", byQuestion);
        record.put("overBudget", overBudget);
        return save(meetingId, TOP_UP, MEETING_LEVEL, epoch, record);
    }

    /** Only fact disputes whose top-up produced new F or L facts are worth a second round. */
    private static Set<String> reopenedByEvidence(JSONObject topUp) {
        Set<String> reopened = new LinkedHashSet<>();
        JSONObject byQuestion = topUp.getJSONObject("byQuestion");
        for (String questionId : byQuestion.keySet()) {
            for (Object id : byQuestion.getJSONArray(questionId)) {
                if (!String.valueOf(id).startsWith("G-")) reopened.add(questionId);
            }
        }
        return reopened;
    }

    private static int maxIndex(JSONArray facts, String tier) {
        int max = 0;
        for (Object item : facts) {
            String id = ((JSONObject) item).getString("id");
            if (id != null && id.startsWith(tier + "-")) {
                try { max = Math.max(max, Integer.parseInt(id.substring(tier.length() + 1))); }
                catch (NumberFormatException ignored) { /* not a numbered fact */ }
            }
        }
        return max;
    }

    // ---- S6c source check: the third evidence tier ----

    /**
     * Every low-confidence fact and gap the members cited after the first round, and every fact a member doubted
     * in cross-examination, is checked against its original source by the local Codex API. Each check is stored as soon as it is done, so a resumed meeting
     * goes on from the next fact. A check that fails or finds nothing leaves the fact as it was and never stops
     * the meeting. Returns null only when the meeting stopped.
     */
    private JSONObject sourceCheck(Long meetingId, Long epoch, JSONObject card, JSONArray facts, JSONArray answers,
                                   JSONArray crossExams) {
        if (sourceVerifier == null) return new JSONObject();
        AiMeetingV2Record row = recordMapper.selectOne(meetingId, SOURCE_CHECK, MEETING_LEVEL);
        JSONObject record = row == null ? null : JSON.parseObject(row.getPayload());
        if (record != null && record.getBooleanValue("done")) return record;
        Map<String, JSONObject> byId = new LinkedHashMap<>();
        for (Object item : facts) byId.put(((JSONObject) item).getString("id"), (JSONObject) item);
        if (record == null) {
            JSONObject fresh = sourceCheckTargets(answers, byId, crossExams);
            fresh.put("checks", new JSONArray());
            fresh.put("done", fresh.getJSONArray("targets").isEmpty());
            record = save(meetingId, SOURCE_CHECK, MEETING_LEVEL, epoch, fresh);
            if (record.getBooleanValue("done")) return record;
            row = recordMapper.selectOne(meetingId, SOURCE_CHECK, MEETING_LEVEL);
        }
        Set<String> checked = new HashSet<>();
        for (Object item : record.getJSONArray("checks")) checked.add(((JSONObject) item).getString("factId"));
        for (Object item : record.getJSONArray("targets")) {
            String id = String.valueOf(item);
            if (checked.contains(id)) continue;
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject verdict = null;
            if (byId.containsKey(id)) {
                try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.SOURCE_CHECK)) {
                    verdict = sourceVerifier.check(card.getString("asOf"), byId.get(id));
                }
            }
            if (verdict == null) {
                verdict = new JSONObject(true);
                verdict.put("status", CodexSourceVerifier.UNAVAILABLE);
                verdict.put("reason", "SOURCE_CHECK_NO_RESULT");
            }
            verdict.put("factId", id);
            record.getJSONArray("checks").add(verdict);
            recordMapper.updatePayload(row.getId(), record.toJSONString());
        }
        record.put("done", true);
        recordMapper.updatePayload(row.getId(), record.toJSONString());
        return record;
    }

    /**
     * A check can be wrong, so each member who relied on or doubted a checked fact may contest its verdict once,
     * with a stated basis. Appeals on one fact are merged and rechecked once against a more direct original. If the
     * recheck agrees the verdict stands; if not, the fact is disputed: neither side wins, and it is left for the
     * person reviewing the ledger. Everything is stored on the check record, so a resumed meeting goes on from there.
     * Returns null only when the meeting stopped.
     */
    private JSONObject appeals(Long meetingId, Long epoch, JSONObject card, JSONArray facts, JSONArray answers,
                               JSONObject record, Map<Long, AiMeetingMember> membersById) {
        if (sourceVerifier == null || record == null || !record.getBooleanValue("done") || record.getBooleanValue("appealsDone")) {
            return record;
        }
        AiMeetingV2Record row = recordMapper.selectOne(meetingId, SOURCE_CHECK, MEETING_LEVEL);
        Map<String, JSONObject> checks = new LinkedHashMap<>();
        for (Object item : record.getJSONArray("checks")) {
            JSONObject check = (JSONObject) item;
            if (!CodexSourceVerifier.UNAVAILABLE.equals(check.getString("status"))) checks.put(check.getString("factId"), check);
        }
        Map<String, JSONObject> byId = new LinkedHashMap<>();
        for (Object item : facts) byId.put(((JSONObject) item).getString("id"), (JSONObject) item);
        JSONArray shown = withSourceChecks(facts, record);
        JSONObject triggers = record.getJSONObject("triggers") == null ? new JSONObject() : record.getJSONObject("triggers");
        Map<String, List<JSONObject>> byFact = new LinkedHashMap<>();
        for (JSONObject answer : answeredOnly(answers)) {
            AiMeetingMember member = membersById.get(answer.getLong("memberId"));
            if (member == null || checks.isEmpty()) continue;
            Set<String> relevant = new LinkedHashSet<>();
            JSONArray single = new JSONArray();
            single.add(answer);
            for (String id : citedFactIds(single)) if (checks.containsKey(id)) relevant.add(id);
            for (String id : checks.keySet()) {
                JSONArray why = triggers.getJSONArray(id);
                for (int i = 0; why != null && i < why.size(); i++) {
                    if (why.getString(i).startsWith(member.getMemberName() + "质疑：")) relevant.add(id);
                }
            }
            if (relevant.isEmpty()) continue;
            if (activeRoom(meetingId, epoch) == null) return null;
            JSONObject stored = loadObject(meetingId, APPEAL, member.getId());
            if (stored == null) stored = save(meetingId, APPEAL, member.getId(), epoch, askAppeals(meetingId, card, shown, checks, relevant, member));
            for (Object item : stored.getJSONArray("appeals")) {
                JSONObject appeal = (JSONObject) item;
                byFact.computeIfAbsent(appeal.getString("factId"), id -> new ArrayList<>()).add(appeal);
            }
        }
        for (Map.Entry<String, List<JSONObject>> entry : byFact.entrySet()) {
            JSONObject check = checks.get(entry.getKey());
            if (check.get("appeal") != null) continue;
            if (activeRoom(meetingId, epoch) == null) return null;
            List<String> by = new ArrayList<>();
            List<String> reasons = new ArrayList<>();
            for (JSONObject appeal : entry.getValue()) {
                if (!by.contains(appeal.getString("by"))) by.add(appeal.getString("by"));
                reasons.add(appeal.getString("by") + "（" + appeal.getString("basis") + "）：" + appeal.getString("reason"));
            }
            JSONObject recheck = null;
            try (MeetingCallContext.Scope ignored = MeetingCallContext.stage(MeetingCallContext.SOURCE_CHECK)) {
                recheck = sourceVerifier.recheck(card.getString("asOf"), byId.get(entry.getKey()), check, String.join("；", reasons));
            }
            String status = recheck == null ? CodexSourceVerifier.UNAVAILABLE : recheck.getString("status");
            String outcome = CodexSourceVerifier.UNAVAILABLE.equals(status) ? "UNRESOLVED"
                    : status.equals(check.getString("status")) ? "UPHELD" : DISPUTED;
            JSONObject appeal = new JSONObject(true);
            appeal.put("by", by);
            appeal.put("reasons", reasons);
            appeal.put("recheck", recheck);
            appeal.put("outcome", outcome);
            check.put("appeal", appeal);
            if (DISPUTED.equals(outcome)) check.put("disputed", true);
            recordMapper.updatePayload(row.getId(), record.toJSONString());
        }
        record.put("appealsDone", true);
        recordMapper.updatePayload(row.getId(), record.toJSONString());
        return record;
    }

    /** One member's appeals: only facts it relied on or doubted, each with a basis; none is the usual answer. */
    private JSONObject askAppeals(Long meetingId, JSONObject card, JSONArray shown, Map<String, JSONObject> checks,
                                  Set<String> relevant, AiMeetingMember member) {
        shown = currentFacts(meetingId, shown);
        StringBuilder prompt = new StringBuilder(cardAndFacts(card, shown)).append("\n【原文核对明细】\n");
        for (String id : relevant) {
            JSONObject check = checks.get(id);
            prompt.append(id).append("：").append(check.getString("status"))
                    .append("｜出处 ").append(check.getString("sourceUrl")).append("（").append(check.getString("publishedAt")).append("）");
            if (!blank(check.getString("quote"))) prompt.append("｜摘录：").append(check.getString("quote"));
            if (!blank(check.getString("explanation"))) prompt.append("｜说明：").append(check.getString("explanation"));
            prompt.append("\n");
        }
        prompt.append("\n【对核对结论提出异议】核对结论由程序抓原文、另一个模型判定得出，也可能出错。如果你认为某条结论错了，可以提出异议，")
                .append("程序会换一个出处复核一次。异议必须写明具体依据：核对用的页面不对；摘录说的是另一个指标、时间或主体；摘录本身与结论相反；")
                .append("数值或单位换算错误；其他（写清楚）。并写明复核要看什么。没有具体依据就不要提；认为结论都对，就提交空数组。\n")
                .append("只输出 JSON：{\"appeals\":[{\"factId\":\"F-1\",\"basis\":\"页面不对\",\"reason\":\"\",\"settle\":\"\"}]}");
        String system = memberSystem(member) + "只输出 JSON。";
        JSONArray appeals = new JSONArray();
        String reply;
        try (MeetingCallContext.Scope ignored = MeetingCallContext.enter(meetingId, 1, member.getId(), MeetingCallContext.SOURCE_APPEAL)) {
            reply = call(member.getModelType(), member.getMemberName(), system, prompt.toString());
        } catch (ModelUnavailable unavailable) {
            reply = null;  // No appeal from a member whose model is down; the verdicts stand.
        }
        JSONObject root = parseObject(reply);
        JSONArray list = root == null ? null : root.getJSONArray("appeals");
        for (int i = 0; list != null && i < list.size(); i++) {
            JSONObject item = list.getJSONObject(i);
            if (item == null || !relevant.contains(item.getString("factId")) || blank(item.getString("basis"))
                    || blank(item.getString("reason"))) continue;
            JSONObject appeal = new JSONObject(true);
            appeal.put("factId", item.getString("factId"));
            appeal.put("by", member.getMemberName());
            appeal.put("basis", item.getString("basis").trim());
            appeal.put("reason", item.getString("reason").trim());
            if (!blank(item.getString("settle"))) appeal.put("settle", item.getString("settle").trim());
            appeals.add(appeal);
        }
        JSONObject stored = new JSONObject(true);
        stored.put("memberId", member.getId());
        stored.put("memberName", member.getMemberName());
        stored.put("appeals", appeals);
        return stored;
    }

    /**
     * What the source check opens and why: every low-confidence fact or gap a final answer cites, then every fact a
     * member doubted in cross-examination, whatever its tier. A statistic the program computed from market data has
     * no original to read, so a doubt about it is recorded as not checked rather than dropped.
     */
    static JSONObject sourceCheckTargets(JSONArray answers, Map<String, JSONObject> byId, JSONArray crossExams) {
        JSONArray targets = new JSONArray();
        JSONObject triggers = new JSONObject(true);
        JSONArray notChecked = new JSONArray();
        for (String id : citedFactIds(answers)) {
            JSONObject fact = byId.get(id);
            String tier = fact == null ? null : fact.getString("tier");
            if (!"L".equals(tier) && !"G".equals(tier)) continue;
            if (!targets.contains(id)) targets.add(id);
            addTrigger(triggers, id, "被引用");
        }
        for (Object item : crossExams == null ? new JSONArray() : crossExams) {
            JSONArray challenges = ((JSONObject) item).getJSONArray("factChallenges");
            for (int i = 0; challenges != null && i < challenges.size(); i++) {
                JSONObject challenge = challenges.getJSONObject(i);
                String id = challenge.getString("factId");
                JSONObject fact = byId.get(id);
                if (fact == null) continue;
                String trigger = challenge.getString("by") + "质疑：" + challenge.getString("reason");
                if (programComputed(fact)) {
                    JSONObject skipped = new JSONObject(true);
                    skipped.put("factId", id);
                    skipped.put("trigger", trigger);
                    skipped.put("why", "程序根据行情数据计算的统计，没有原文可核对");
                    notChecked.add(skipped);
                    continue;
                }
                if (!targets.contains(id)) targets.add(id);
                addTrigger(triggers, id, trigger);
            }
        }
        JSONObject plan = new JSONObject(true);
        plan.put("targets", targets);
        plan.put("triggers", triggers);
        if (!notChecked.isEmpty()) plan.put("notChecked", notChecked);
        return plan;
    }

    private static void addTrigger(JSONObject triggers, String id, String trigger) {
        JSONArray list = triggers.getJSONArray(id);
        if (list == null) {
            list = new JSONArray();
            triggers.put(id, list);
        }
        if (!list.contains(trigger)) list.add(trigger);
    }

    /** Market statistics the program computed itself say so in their own wording. */
    private static boolean programComputed(JSONObject fact) {
        String statement = fact.getString("statement");
        return statement != null && (statement.contains("程序计算") || statement.contains("程序按"));
    }

    /** Doubts about facts themselves, written on their own line of a cross-examination question. */
    static JSONArray factChallenges(String question, String by) {
        JSONArray challenges = new JSONArray();
        if (question == null) return challenges;
        java.util.regex.Matcher m = FACT_CHALLENGE.matcher(question);
        while (m.find()) {
            for (String id : m.group(1).split("\\s*[、,，]\\s*")) {
                JSONObject challenge = new JSONObject(true);
                challenge.put("factId", id.trim());
                challenge.put("by", by);
                challenge.put("reason", m.group(2).trim());
                challenges.add(challenge);
            }
        }
        return challenges;
    }

    /** Every fact id the members cited, in the order they first cited it. */
    private static List<String> citedFactIds(JSONArray answers) {
        List<String> ids = new ArrayList<>();
        for (JSONObject answer : answeredOnly(answers)) {
            for (Object item : answer.getJSONArray("answers")) {
                JSONArray reasons = ((JSONObject) item).getJSONArray("reasons");
                for (int i = 0; reasons != null && i < reasons.size(); i++) {
                    JSONArray factIds = reasons.getJSONObject(i).getJSONArray("factIds");
                    for (int j = 0; factIds != null && j < factIds.size(); j++) {
                        if (!ids.contains(factIds.getString(j))) ids.add(factIds.getString(j));
                    }
                }
            }
        }
        return ids;
    }

    /**
     * Facts as members see them after the source check: a confirmed fact or a gap the source answered becomes
     * verified in the source's own wording (the wording the reading model judged supported); a
     * claim the source contradicts, or whose event the source does not hold, stays as it was, marked so members do
     * not rely on it, with what the source says beside it as its own fact; a fact the check could not settle stays
     * as it was, carrying the check so the page can say so.
     */
    static JSONArray withSourceChecks(JSONArray facts, JSONObject record) {
        Map<String, JSONObject> checks = new HashMap<>();
        JSONArray list = record == null ? null : record.getJSONArray("checks");
        for (int i = 0; list != null && i < list.size(); i++) {
            checks.put(list.getJSONObject(i).getString("factId"), list.getJSONObject(i));
        }
        if (checks.isEmpty()) return facts;
        JSONArray checked = new JSONArray();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            JSONObject check = checks.get(fact.getString("id"));
            if (check == null) {
                checked.add(fact);
                continue;
            }
            JSONObject copy = new JSONObject(true);
            copy.putAll(fact);
            copy.put("sourceCheck", check);
            String status = check.getString("status");
            if (check.getBooleanValue("disputed")) {
                copy.put("disputed", true);
                checked.add(copy);
                continue;
            }
            // A source check compares a claim with a page; it cannot tell that one model's figure answers the question.
            if (CodexSourceVerifier.VERIFIED.equals(status) && !copy.getBooleanValue("singleModel")
                    && !copy.getBooleanValue("heldForReview") && copy.getJSONObject("caliber") == null
                    && copy.getJSONObject("questionCaliber") == null) {
                copy.put("statement", check.getString("statement"));
                for (String key : List.of("value", "unit", "period", "scope")) copy.remove(key);
                copy.remove("confidenceScore");
                copy.remove("limitation");
                copy.put("tier", "F");
                copy.put("source", check.getString("sourceUrl"));
            }
            checked.add(copy);
            if (isRejectedBySource(status)) checked.add(sourceVersion(fact, check));
        }
        return checked;
    }

    /** The source contradicted the claim, or holds no such event: the claim stays visible but cannot be relied on. */
    static boolean isRejectedBySource(String status) {
        return CodexSourceVerifier.CONTRADICTED.equals(status) || CodexSourceVerifier.EVENT_NOT_FOUND.equals(status);
    }

    /**
     * What the source itself says, as a verified fact of its own beside the rejected claim (id + "R"), so the
     * claim is never silently rewritten. When the source is about another event, the statement says so.
     */
    private static JSONObject sourceVersion(JSONObject fact, JSONObject check) {
        String id = fact.getString("id") + "R";
        boolean otherEvent = CodexSourceVerifier.EVENT_NOT_FOUND.equals(check.getString("status"));
        String statement = (otherEvent ? "另一件事（原文发布于 " + check.getString("publishedAt") + "）：" : "")
                + check.getString("statement");
        JSONObject verified = new JSONObject(true);
        verified.put("factId", id);
        verified.put("status", CodexSourceVerifier.VERIFIED);
        verified.put("statement", statement);
        verified.put("quote", check.getString("quote"));
        verified.put("sourceUrl", check.getString("sourceUrl"));
        verified.put("publishedAt", check.getString("publishedAt"));
        JSONObject version = new JSONObject(true);
        version.put("id", id);
        version.put("tier", "F");
        version.put("question", fact.getString("question"));
        version.put("statement", statement);
        version.put("source", check.getString("sourceUrl"));
        version.put("corrects", fact.getString("id"));
        version.put("sourceCheck", verified);
        if (fact.getJSONObject("caliber") != null || fact.getJSONObject("questionCaliber") != null) {
            version.put("tier", "L");
            version.put("singleModel", true);
            version.put("questionCaliber", fact.getJSONObject("questionCaliber") == null
                    ? fact.getJSONObject("caliber") : fact.getJSONObject("questionCaliber"));
            version.put("limitation", "原文给出了另一种说法，尚未按问题口径逐个核对数字");
        }
        return version;
    }

    private static String sourceCheckStatus(JSONObject fact) {
        JSONObject check = fact.getJSONObject("sourceCheck");
        return check == null ? null : check.getString("status");
    }

    /**
     * Facts the source check changed. Settled means confirmed, corrected or answered; material leaves out a
     * confirmed claim, since confirming what members already relied on gives them nothing new.
     */
    private static Set<String> changedFactIds(JSONObject record, boolean materialOnly) {
        Set<String> ids = new HashSet<>();
        JSONArray checks = record.getJSONArray("checks");
        for (int i = 0; checks != null && i < checks.size(); i++) {
            JSONObject check = checks.getJSONObject(i);
            String id = check.getString("factId");
            String status = check.getString("status");
            if (isRejectedBySource(status) || check.getBooleanValue("disputed")) ids.add(id);
            else if (CodexSourceVerifier.VERIFIED.equals(status) && (!materialOnly || id.startsWith("G-"))) ids.add(id);
        }
        return ids;
    }

    private static Set<String> questionsCiting(JSONArray answers, Set<String> factIds) {
        Set<String> questions = new LinkedHashSet<>();
        if (factIds.isEmpty()) return questions;
        for (JSONObject answer : answeredOnly(answers)) {
            for (Object item : answer.getJSONArray("answers")) {
                JSONObject choice = (JSONObject) item;
                JSONArray reasons = choice.getJSONArray("reasons");
                for (int i = 0; reasons != null && i < reasons.size(); i++) {
                    JSONArray ids = reasons.getJSONObject(i).getJSONArray("factIds");
                    if (ids != null && ids.stream().anyMatch(id -> factIds.contains(String.valueOf(id)))) {
                        questions.add(choice.getString("questionId"));
                    }
                }
            }
        }
        return questions;
    }

    /** What the source check changed, told to members before the second-round re-estimate. */
    private static String sourceCheckNotes(JSONObject record, JSONArray facts) {
        Map<String, JSONObject> byId = new HashMap<>();
        for (Object item : facts) byId.put(((JSONObject) item).getString("id"), (JSONObject) item);
        StringBuilder sb = new StringBuilder();
        JSONArray checks = record.getJSONArray("checks");
        for (int i = 0; checks != null && i < checks.size(); i++) {
            JSONObject check = checks.getJSONObject(i);
            String id = check.getString("factId");
            JSONObject fact = byId.get(id);
            String status = check.getString("status");
            if (fact == null) continue;
            if (check.getBooleanValue("disputed")) {
                JSONObject recheck = check.getJSONObject("appeal").getJSONObject("recheck");
                sb.append(id).append(" 的两次核对结论不一致（第一次：").append(check.getString("status")).append("；复核：")
                        .append(recheck.getString("status")).append("），核对有争议，不能单独作依据");
            } else if (CodexSourceVerifier.CONTRADICTED.equals(status)) {
                sb.append(id).append(" 的说法“").append(fact.getString("statement")).append("”与原文不符，不能再作依据；原文为：")
                        .append(check.getString("statement")).append("（见 ").append(id).append("R）");
            } else if (CodexSourceVerifier.EVENT_NOT_FOUND.equals(status)) {
                sb.append(id).append(" 的说法“").append(fact.getString("statement")).append("”在原文里找不到，不能再作依据：")
                        .append(check.getString("explanation")).append("（原文说的另一件事见 ").append(id).append("R）");
            } else if (CodexSourceVerifier.VERIFIED.equals(status) && id.startsWith("G-")) {
                sb.append(id).append(" 原本是缺口，原文给出：").append(check.getString("statement"));
            } else if (CodexSourceVerifier.VERIFIED.equals(status)) {
                sb.append(id).append(" 经原文核实无误：").append(fact.getString("statement"));
            } else {
                continue;
            }
            sb.append("（").append(check.getString("sourceUrl")).append("，").append(check.getString("publishedAt"))
                    .append("）\n");
        }
        return sb.length() == 0 ? "" : "\n【原文核验】以下资料已打开原文核对，请据此重新判断：\n" + sb;
    }

    // ---- P7 program summary ----

    /** The summary is built from the re-estimated answers; first-round answers only feed the change log. */
    private JSONObject result(Long meetingId, Long epoch, JSONObject card, JSONArray facts,
                              JSONArray finalAnswers, JSONArray firstAnswers, JSONObject classification,
                              JSONObject topUp, int loops) {
        JSONObject stored = loadObject(meetingId, RESULT, MEETING_LEVEL);
        if (stored != null) return stored;
        JSONObject result = summarize(card, finalAnswers);
        annotate(result, classification, topUp);
        markSettledDisputes(result, summarize(card, firstAnswers));
        markUserInfluenced(result, facts);
        markSourceChecked(result, facts);
        result.put("loops", loops);
        JSONArray openQuestions = new JSONArray();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            if ("G".equals(fact.getString("tier"))) openQuestions.add(fact.getString("question"));
        }
        result.put("openQuestions", openQuestions);
        result.put("changes", changes(card, firstAnswers, finalAnswers));
        return save(meetingId, RESULT, MEETING_LEVEL, epoch, result);
    }

    /**
     * Remaining disputes carry type, crux and status: UNRESOLVED (still split on interpretation, assumption,
     * risk preference, or despite new evidence), UNDECIDED (a fact dispute that got no new evidence or ran
     * out of budget) or UNCLASSIFIED. Conclusions that were disputes after the first round are marked.
     */
    private static void annotate(JSONObject result, JSONObject classification, JSONObject topUp) {
        Map<String, JSONObject> byQuestion = new LinkedHashMap<>();
        if (classification != null) {
            for (Object item : classification.getJSONArray("disputes")) {
                JSONObject entry = (JSONObject) item;
                byQuestion.put(entry.getString("questionId"), entry);
            }
        }
        JSONObject evidence = topUp == null ? new JSONObject() : topUp.getJSONObject("byQuestion");
        for (Object item : result.getJSONArray("disputes")) {
            JSONObject dispute = (JSONObject) item;
            JSONObject entry = byQuestion.get(dispute.getString("questionId"));
            String type = entry == null ? "UNCLASSIFIED" : entry.getString("type");
            dispute.put("type", type);
            if (entry != null && entry.getString("crux") != null) dispute.put("crux", entry.getString("crux"));
            if (entry != null && entry.getString("evidenceQuestion") != null) {
                dispute.put("evidenceQuestion", entry.getString("evidenceQuestion"));
            }
            JSONArray ids = evidence.getJSONArray(dispute.getString("questionId"));
            if (ids != null) dispute.put("topUpFactIds", ids);
            if ("UNCLASSIFIED".equals(type)) {
                dispute.put("status", "UNCLASSIFIED");
            } else if ("FACT".equals(type) && (ids == null
                    || ids.stream().allMatch(id -> String.valueOf(id).startsWith("G-")))) {
                dispute.put("status", "UNDECIDED");
            } else {
                dispute.put("status", "UNRESOLVED");
            }
        }
        for (Object item : result.getJSONArray("conclusions")) {
            JSONObject conclusion = (JSONObject) item;
            JSONObject entry = byQuestion.get(conclusion.getString("questionId"));
            if (entry == null) continue;
            conclusion.put("resolvedAfterDispute", true);
            conclusion.put("type", entry.getString("type"));
            if (entry.getString("crux") != null) conclusion.put("crux", entry.getString("crux"));
        }
    }

    /** Conclusions whose supporters cite something the user added or had searched are marked as such. */
    private static void markUserInfluenced(JSONObject result, JSONArray facts) {
        Set<String> fromUser = new HashSet<>();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            if (fact.getBooleanValue("userProvided") || "你".equals(fact.getString("askedBy"))) fromUser.add(fact.getString("id"));
        }
        if (fromUser.isEmpty()) return;
        for (Object item : result.getJSONArray("conclusions")) {
            JSONObject conclusion = (JSONObject) item;
            boolean cited = false;
            for (Object supporter : conclusion.getJSONArray("members")) {
                JSONArray reasons = ((JSONObject) supporter).getJSONArray("reasons");
                for (int i = 0; reasons != null && i < reasons.size(); i++) {
                    JSONArray ids = reasons.getJSONObject(i).getJSONArray("factIds");
                    if (ids != null && ids.stream().anyMatch(id -> fromUser.contains(String.valueOf(id)))) cited = true;
                }
            }
            if (cited) conclusion.put("userInfluenced", true);
        }
    }

    /**
     * After the source check a filled gap backs a reason like any verified fact, so evidence-thin is judged
     * again from the checked facts; conclusions resting on a corrected fact list those facts.
     */
    private static void markSourceChecked(JSONObject result, JSONArray facts) {
        Set<String> backed = new HashSet<>();
        Set<String> corrected = new HashSet<>();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            if ("F".equals(fact.getString("tier")) || "L".equals(fact.getString("tier"))) backed.add(fact.getString("id"));
            if (isRejectedBySource(sourceCheckStatus(fact)) || fact.getBooleanValue("disputed")) corrected.add(fact.getString("id"));
        }
        for (Object item : result.getJSONArray("conclusions")) {
            JSONObject conclusion = (JSONObject) item;
            JSONArray supporters = conclusion.getJSONArray("members");
            if (evidenceThin(supporters, backed::contains)) conclusion.put("evidenceThin", true);
            else conclusion.remove("evidenceThin");
            Set<String> cited = new LinkedHashSet<>();
            for (Object supporter : supporters) {
                JSONArray reasons = ((JSONObject) supporter).getJSONArray("reasons");
                for (int i = 0; reasons != null && i < reasons.size(); i++) {
                    JSONArray ids = reasons.getJSONObject(i).getJSONArray("factIds");
                    for (int j = 0; ids != null && j < ids.size(); j++) {
                        if (corrected.contains(ids.getString(j))) cited.add(ids.getString(j));
                    }
                }
            }
            if (!cited.isEmpty()) conclusion.put("correctedFactIds", new JSONArray(new ArrayList<>(cited)));
        }
    }

    /** A first-round dispute that ends as a conclusion was settled by cross-examination or new evidence. */
    private static void markSettledDisputes(JSONObject result, JSONObject firstRound) {
        Set<String> disputed = new LinkedHashSet<>();
        for (Object item : firstRound.getJSONArray("disputes")) disputed.add(((JSONObject) item).getString("questionId"));
        for (Object item : result.getJSONArray("conclusions")) {
            JSONObject conclusion = (JSONObject) item;
            if (disputed.contains(conclusion.getString("questionId"))) conclusion.put("resolvedAfterDispute", true);
        }
    }

    /** An outcome distribution that moved less than this (in percentage points) only moved by rounding. */
    private static final double RECORDED_OUTCOME_SHIFT_PP = 1.0;

    /**
     * Every change from a member's first answer to its final one. A member whose last re-estimate fell back still
     * carries the answers of the round before, so the changes it made there are kept. A probability question
     * records the two distributions and the largest gap between their cumulative probabilities, in points.
     */
    private static JSONArray changes(JSONObject card, JSONArray firstAnswers, JSONArray finalAnswers) {
        Map<String, JSONObject> firstChoice = new LinkedHashMap<>();
        for (Object item : firstAnswers) {
            JSONObject answer = (JSONObject) item;
            if (answer.getBooleanValue("skipped")) continue;
            for (Object choice : answer.getJSONArray("answers")) {
                JSONObject json = (JSONObject) choice;
                firstChoice.put(answer.get("memberId") + "|" + json.getString("questionId"), json);
            }
        }
        Map<String, JSONObject> questions = new HashMap<>();
        for (Object item : card.getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            questions.put(question.getString("id"), question);
        }
        JSONArray changes = new JSONArray();
        for (Object item : finalAnswers) {
            JSONObject answer = (JSONObject) item;
            if (answer.getBooleanValue("skipped")) continue;
            for (Object choice : answer.getJSONArray("answers")) {
                JSONObject json = (JSONObject) choice;
                JSONObject before = firstChoice.get(answer.get("memberId") + "|" + json.getString("questionId"));
                if (before == null) continue;
                JSONObject change = new JSONObject(true);
                change.put("memberId", answer.get("memberId"));
                change.put("memberName", answer.getString("memberName"));
                change.put("questionId", json.getString("questionId"));
                JSONObject question = questions.get(json.getString("questionId"));
                if (question != null && isProbability(question)) {
                    JSONObject from = before.getJSONObject("probabilities");
                    JSONObject to = json.getJSONObject("probabilities");
                    if (from == null || to == null) continue;
                    double shift = cumulativeShiftPp(question, from, to);
                    if (shift < RECORDED_OUTCOME_SHIFT_PP) continue;
                    change.put("fromProbabilities", from);
                    change.put("toProbabilities", to);
                    change.put("shiftPp", shift);
                    if (shift >= OUTCOME_MOVE_NEEDS_REASON_PP && blank(json.getString("changeReason"))) change.put("unexplained", true);
                } else {
                    if (Objects.equals(before.getString("optionId"), json.getString("optionId"))) continue;
                    change.put("from", before.getString("optionId"));
                    change.put("to", json.getString("optionId"));
                }
                change.put("reason", json.getString("changeReason"));
                changes.add(change);
            }
        }
        return changes;
    }

    /** An outcome move this large (in points) at a re-estimate must say why. */
    private static final double OUTCOME_MOVE_NEEDS_REASON_PP = 5.0;

    /** Probability questions whose answer moved by the line or more from the round before without a changeReason, with the move in points. */
    private static Map<String, Double> unexplainedOutcomeMoves(JSONObject card, JSONArray before, JSONArray after) {
        Map<String, JSONObject> earlier = new HashMap<>();
        for (Object item : before) earlier.put(((JSONObject) item).getString("questionId"), (JSONObject) item);
        Map<String, Double> moves = new LinkedHashMap<>();
        for (Object item : card.getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            if (!isProbability(question)) continue;
            JSONObject was = earlier.get(question.getString("id"));
            JSONObject now = null;
            for (Object answer : after) {
                if (question.getString("id").equals(((JSONObject) answer).getString("questionId"))) now = (JSONObject) answer;
            }
            if (was == null || now == null || was.getJSONObject("probabilities") == null
                    || now.getJSONObject("probabilities") == null || !blank(now.getString("changeReason"))) continue;
            double shift = cumulativeShiftPp(question, was.getJSONObject("probabilities"), now.getJSONObject("probabilities"));
            if (shift >= OUTCOME_MOVE_NEEDS_REASON_PP) moves.put(question.getString("id"), shift);
        }
        return moves;
    }

    private static String unexplainedOutcomeNote(Map<String, Double> moves) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Double> move : moves.entrySet()) {
            double points = move.getValue();
            parts.add("结果题 " + move.getKey() + " 的概率比你上一轮最大移动了 "
                    + (points == Math.rint(points) ? String.valueOf((long) points) : String.valueOf(points)) + " 个百分点");
        }
        return String.join("，", parts) + "，却没有写 changeReason。请在该题加 changeReason，说明是哪条事实、哪段交锋或红队论证让你改变；"
                + "如果是参考匿名分布作的调整，也如实写明";
    }

    /** The largest gap between two distributions' cumulative probabilities over the question's ordered options, in points. */
    private static double cumulativeShiftPp(JSONObject question, JSONObject from, JSONObject to) {
        double before = 0;
        double after = 0;
        double largest = 0;
        for (Object item : question.getJSONArray("options")) {
            String id = ((JSONObject) item).getString("id");
            before += from.getDoubleValue(id);
            after += to.getDoubleValue(id);
            largest = Math.max(largest, Math.abs(after - before));
        }
        return Math.round(largest * 1000) / 10.0;
    }

    private JSONObject summarize(JSONObject card, JSONArray answers) {
        List<JSONObject> answered = new ArrayList<>();
        int skipped = 0;
        for (Object item : answers) {
            JSONObject answer = (JSONObject) item;
            if (answer.getBooleanValue("skipped")) skipped++;
            else answered.add(answer);
        }
        int total = answered.size();
        double threshold = aiModelProperties.getMeeting().getConsensusThreshold();
        JSONArray conclusions = new JSONArray();
        JSONArray disputes = new JSONArray();
        JSONArray insufficient = new JSONArray();
        JSONObject outcome = null;
        for (Object item : card.getJSONArray("subQuestions")) {
            JSONObject question = (JSONObject) item;
            if (isProbability(question)) {
                outcome = total == 0 ? null : outcomeSummary(question, answered);
                continue;
            }
            String questionId = question.getString("id");
            Map<String, JSONArray> byOption = new LinkedHashMap<>();
            for (Object option : question.getJSONArray("options")) {
                byOption.put(((JSONObject) option).getString("id"), new JSONArray());
            }
            for (JSONObject answer : answered) {
                for (Object choiceItem : answer.getJSONArray("answers")) {
                    JSONObject choice = (JSONObject) choiceItem;
                    if (!questionId.equals(choice.getString("questionId"))) continue;
                    JSONObject supporter = new JSONObject(true);
                    supporter.put("memberId", answer.get("memberId"));
                    supporter.put("memberName", answer.getString("memberName"));
                    supporter.put("reasons", choice.getJSONArray("reasons"));
                    supporter.put("falsifier", choice.getString("falsifier"));
                    byOption.get(choice.getString("optionId")).add(supporter);
                }
            }
            String topOption = null;
            for (Map.Entry<String, JSONArray> entry : byOption.entrySet()) {
                if (topOption == null || entry.getValue().size() > byOption.get(topOption).size()) {
                    topOption = entry.getKey();
                }
            }
            int support = topOption == null ? 0 : byOption.get(topOption).size();
            if (total < 2) {
                JSONObject line = questionLine(question, total);
                line.put("reason", "有效作答少于 2 人，无法判断是否形成共识");
                insufficient.add(line);
            } else if (support >= Math.ceil(threshold * total)) {
                JSONObject line = questionLine(question, total);
                line.put("optionId", topOption);
                line.put("optionLabel", optionLabel(question, topOption));
                line.put("support", support);
                line.put("members", byOption.get(topOption));
                if (evidenceThin(byOption.get(topOption))) line.put("evidenceThin", true);
                conclusions.add(line);
            } else {
                JSONObject line = questionLine(question, total);
                JSONArray positions = new JSONArray();
                for (Map.Entry<String, JSONArray> entry : byOption.entrySet()) {
                    if (entry.getValue().isEmpty()) continue;
                    JSONObject position = new JSONObject(true);
                    position.put("optionId", entry.getKey());
                    position.put("optionLabel", optionLabel(question, entry.getKey()));
                    position.put("members", entry.getValue());
                    positions.add(position);
                }
                line.put("positions", positions);
                disputes.add(line);
            }
        }
        JSONObject summary = new JSONObject(true);
        summary.put("answeredCount", total);
        summary.put("skippedCount", skipped);
        summary.put("conclusions", conclusions);
        summary.put("disputes", disputes);
        summary.put("insufficient", insufficient);
        if (outcome != null) summary.put("outcome", outcome);
        return summary;
    }

    /**
     * A consensus is evidence-thin when at least half of its supporters' reasons cite no verified (F) or
     * low-confidence (L) fact: members agreed mostly because the evidence was missing, not because it was there.
     */
    private static boolean evidenceThin(JSONArray supporters) {
        return evidenceThin(supporters, id -> id.startsWith("F-") || id.startsWith("L-"));
    }

    private static boolean evidenceThin(JSONArray supporters, java.util.function.Predicate<String> isBacked) {
        int reasons = 0;
        int unbacked = 0;
        for (Object item : supporters) {
            JSONArray list = ((JSONObject) item).getJSONArray("reasons");
            for (int i = 0; list != null && i < list.size(); i++) {
                reasons++;
                JSONArray ids = list.getJSONObject(i).getJSONArray("factIds");
                boolean backed = ids != null && ids.stream().anyMatch(id -> isBacked.test(String.valueOf(id)));
                if (!backed) unbacked++;
            }
        }
        return reasons > 0 && unbacked * 2 >= reasons;
    }

    private static List<JSONObject> answeredOnly(JSONArray answers) {
        List<JSONObject> answered = new ArrayList<>();
        for (Object item : answers) {
            JSONObject answer = (JSONObject) item;
            if (!answer.getBooleanValue("skipped")) answered.add(answer);
        }
        return answered;
    }

    /**
     * Equal-weight pooled probabilities without extremizing. A member is in the minority when their most likely
     * interval differs from the pooled one or any interval deviates from the pool by at least 0.25.
     */
    private static JSONObject outcomeSummary(JSONObject question, List<JSONObject> answered) {
        String questionId = question.getString("id");
        List<JSONObject> distributions = new ArrayList<>();
        List<JSONObject> owners = new ArrayList<>();
        for (JSONObject answer : answered) {
            for (Object item : answer.getJSONArray("answers")) {
                JSONObject choice = (JSONObject) item;
                if (questionId.equals(choice.getString("questionId")) && choice.getJSONObject("probabilities") != null) {
                    distributions.add(choice.getJSONObject("probabilities"));
                    JSONObject owner = new JSONObject(true);
                    owner.put("memberId", answer.get("memberId"));
                    owner.put("memberName", answer.getString("memberName"));
                    owner.put("reasons", choice.getJSONArray("reasons"));
                    owner.put("falsifier", choice.getString("falsifier"));
                    owners.add(owner);
                }
            }
        }
        JSONArray options = new JSONArray();
        Map<String, Double> pooled = new LinkedHashMap<>();
        String aggregateMode = null;
        for (Object item : question.getJSONArray("options")) {
            JSONObject option = (JSONObject) item;
            String id = option.getString("id");
            double sum = 0;
            double min = 1;
            double max = 0;
            for (JSONObject distribution : distributions) {
                double value = distribution.getDoubleValue(id);
                sum += value;
                min = Math.min(min, value);
                max = Math.max(max, value);
            }
            double mean = distributions.isEmpty() ? 0 : sum / distributions.size();
            pooled.put(id, mean);
            if (aggregateMode == null || mean > pooled.get(aggregateMode)) aggregateMode = id;
            JSONObject line = new JSONObject(true);
            line.put("id", id);
            line.put("label", option.getString("label"));
            line.put("lowerPct", option.get("lowerPct"));
            line.put("upperPct", option.get("upperPct"));
            line.put("mean", round4(mean));
            line.put("min", distributions.isEmpty() ? 0 : round4(min));
            line.put("max", distributions.isEmpty() ? 0 : round4(max));
            options.add(line);
        }
        JSONArray minority = new JSONArray();
        for (int i = 0; i < distributions.size(); i++) {
            JSONObject distribution = distributions.get(i);
            String mode = null;
            boolean deviates = false;
            for (Map.Entry<String, Double> entry : pooled.entrySet()) {
                double value = distribution.getDoubleValue(entry.getKey());
                if (mode == null || value > distribution.getDoubleValue(mode)) mode = entry.getKey();
                if (Math.abs(value - entry.getValue()) >= MINORITY_DEVIATION - 1e-9) deviates = true;
            }
            if (!Objects.equals(mode, aggregateMode) || deviates) {
                JSONObject member = owners.get(i);
                member.put("mode", mode);
                minority.add(member);
            }
        }
        JSONObject summary = new JSONObject(true);
        summary.put("questionId", questionId);
        summary.put("title", question.getString("title"));
        summary.put("total", distributions.size());
        summary.put("aggregateMode", aggregateMode);
        summary.put("options", options);
        summary.put("minority", minority);
        return summary;
    }

    private static double round4(double value) {
        return Math.round(value * 10000) / 10000.0;
    }

    private static JSONObject questionLine(JSONObject question, int total) {
        JSONObject line = new JSONObject(true);
        line.put("questionId", question.getString("id"));
        line.put("title", question.getString("title"));
        line.put("total", total);
        return line;
    }

    private static String optionLabel(JSONObject question, String optionId) {
        for (Object item : question.getJSONArray("options")) {
            JSONObject option = (JSONObject) item;
            if (Objects.equals(option.getString("id"), optionId)) return option.getString("label");
        }
        return null;
    }

    private void conclude(Long meetingId, Long epoch, JSONObject card, JSONArray facts, JSONObject result) {
        AiMeetingRoom room = activeRoom(meetingId, epoch);
        if (room == null) return;
        expireInterventions(meetingId);
        List<String> conclusionLines = new ArrayList<>();
        for (Object item : result.getJSONArray("conclusions")) {
            JSONObject line = (JSONObject) item;
            conclusionLines.add(line.getString("title") + " → " + line.getString("optionLabel")
                    + "（" + line.getIntValue("support") + "/" + line.getIntValue("total")
                    + (line.getBooleanValue("evidenceThin") ? "，证据不足的共识：多数理由只引用了资料缺口" : "") + "）");
        }
        List<String> disputeLines = new ArrayList<>();
        for (Object item : result.getJSONArray("disputes")) {
            JSONObject line = (JSONObject) item;
            List<String> sides = new ArrayList<>();
            for (Object position : line.getJSONArray("positions")) {
                JSONObject json = (JSONObject) position;
                sides.add(json.getString("optionLabel") + " " + json.getJSONArray("members").size() + " 人");
            }
            String why = line.getString("crux") == null ? "" : "；" + typeLabel(line.getString("type")) + "：" + line.getString("crux");
            disputeLines.add(line.getString("title") + "（" + String.join("，", sides) + why + "）");
        }
        JSONObject outcome = result.getJSONObject("outcome");
        if (outcome != null && outcome.getString("aggregateMode") != null) {
            for (Object item : outcome.getJSONArray("options")) {
                JSONObject option = (JSONObject) item;
                if (!option.getString("id").equals(outcome.getString("aggregateMode"))) continue;
                conclusionLines.add(outcome.getString("title") + " → 合议最可能「" + option.getString("label") + "」（"
                        + Math.round(option.getDoubleValue("mean") * 100) + "%，少数派 "
                        + outcome.getJSONArray("minority").size() + " 人）");
            }
        }
        String conclusion = (conclusionLines.isEmpty() ? "未形成多方一致的结论。" : "结论：" + String.join("；", conclusionLines) + "。")
                + (disputeLines.isEmpty() ? "" : "分歧：" + String.join("；", disputeLines) + "。");
        List<String> basis = new ArrayList<>();
        for (Object item : facts) {
            JSONObject fact = (JSONObject) item;
            if ("F".equals(fact.getString("tier"))) basis.add(fact.getString("id") + " " + fact.getString("statement"));
        }
        List<String> openQuestions = result.getJSONArray("openQuestions").toJavaList(String.class);

        JSONObject artifact = new JSONObject(true);
        artifact.put("topicOverview", card.getString("topic"));
        artifact.put("projectKey", room.getProjectKey());
        artifact.put("projectContext", room.getProjectContext());
        artifact.put("consensusPath", "圆桌 v2：问题卡 → 事实底稿 → 议员背靠背作答 → 程序汇总");
        artifact.put("finalDecision", conclusion);
        artifact.put("keyViewpoints", conclusionLines);
        artifact.put("majorDisputes", disputeLines);
        artifact.put("decisionBasis", basis);
        artifact.put("openQuestions", openQuestions);
        artifact.put("nextActions", new JSONArray());

        Date concludedAt = new Date();
        int round = room.getCurrentRound() == null ? 0 : room.getCurrentRound();
        reviewedFinalizationWriter.concludeIfCurrent(meetingId, epoch, room.getStatus(), round,
                room.getConclusionHistory(), artifact.toJSONString(),
                conclusionHistory(room, conclusion, round, concludedAt), conclusion, concludedAt);

        MeetingDetailVO.DecisionArtifactVO trackingCard = new MeetingDetailVO.DecisionArtifactVO();
        trackingCard.setTopicOverview(card.getString("topic"));
        trackingCard.setFinalDecision(conclusion);
        trackingCard.setConsensusPath(artifact.getString("consensusPath"));
        trackingCard.setKeyViewpoints(conclusionLines);
        trackingCard.setMajorDisputes(disputeLines);
        trackingCard.setDecisionBasis(basis);
        // Gaps stay listed in the result; following them up daily through ordinary web search broke the evidence rules.
        trackingCard.setOpenQuestions(new ArrayList<>());
        room.setFinalConclusion(conclusion);
        room.setConclusionTime(concludedAt);
        room.setStatus(MeetingStatusEnum.CONCLUDED.getCode());
        workflowService.markMeetingConcluded(room, trackingCard, trackingItems(meetingId, result));
    }

    /**
     * What the program follows up after the meeting: the outcome at expiry (judged by the program) and each
     * assumption dispute (judged by a person on the same date). Falsifiers are not tracked yet.
     */
    private List<ProgramTrackingItemSpec> trackingItems(Long meetingId, JSONObject result) {
        List<ProgramTrackingItemSpec> specs = new ArrayList<>();
        JSONObject outcome = loadObject(meetingId, OUTCOME, MEETING_LEVEL);
        Date expiry = expiryEstimate(outcome);
        if (outcome != null && expiry != null) {
            ProgramTrackingItemSpec spec = new ProgramTrackingItemSpec();
            spec.setItemType(RoundtableV2OutcomeJudge.OUTCOME_EXPIRY);
            spec.setTitle("结果到期判定：" + outcome.getString("title"));
            spec.setDescription("到期后由程序按结果题的价格口径判定实际涨跌落在哪一档，并给合议分布和每位议员打分（RPS 为主，Brier 为辅）");
            spec.setOwnerType("SYSTEM");
            spec.setAutoRefresh(true);
            // Checked daily until expiry, so a move well beyond expectation can suggest a review in time.
            spec.setNextCheckAt(Date.from(LocalDate.now(MARKET_ZONE).plusDays(1).atTime(17, 0).atZone(MARKET_ZONE).toInstant()));
            spec.setDueAt(expiry);
            specs.add(spec);
        }
        for (Object item : result.getJSONArray("disputes")) {
            JSONObject dispute = (JSONObject) item;
            if (!"ASSUMPTION".equals(dispute.getString("type"))) continue;
            ProgramTrackingItemSpec spec = new ProgramTrackingItemSpec();
            spec.setItemType("ASSUMPTION_DISPUTE");
            spec.setTitle("假设分歧：" + dispute.getString("title")
                    + (dispute.getString("crux") == null ? "" : "（" + dispute.getString("crux") + "）"));
            spec.setDescription("圆桌 v2 的假设分歧：到期时人工判定哪一方的假设成立");
            spec.setOwnerType("HUMAN");
            spec.setAutoRefresh(false);
            spec.setDueAt(expiry);
            specs.add(spec);
        }
        return specs;
    }

    /** Horizon trading days ≈ horizon × 7/5 calendar days after the base close, checked at 16:00 after the close. */
    private static Date expiryEstimate(JSONObject outcome) {
        if (outcome == null || outcome.getString("baseDate") == null) return null;
        try {
            LocalDate base = LocalDate.parse(outcome.getString("baseDate"));
            long days = (long) Math.ceil(outcome.getIntValue("horizonTradingDays") * 7.0 / 5);
            // 17:00 is after both the A-share (15:00) and the Hong Kong (16:00, auction to 16:10) close.
            return Date.from(base.plusDays(days).atTime(17, 0).atZone(MARKET_ZONE).toInstant());
        } catch (java.time.DateTimeException invalid) {
            return null;
        }
    }

    private static String typeLabel(String type) {
        switch (type == null ? "" : type) {
            case "FACT": return "事实分歧";
            case "INTERPRETATION": return "解读分歧";
            case "ASSUMPTION": return "假设分歧";
            case "RISK_PREFERENCE": return "风险偏好分歧";
            default: return "未分类分歧";
        }
    }

    private static String conclusionHistory(AiMeetingRoom room, String conclusion, int round, Date at) {
        JSONArray history;
        try {
            history = room.getConclusionHistory() == null ? new JSONArray() : JSON.parseArray(room.getConclusionHistory());
        } catch (RuntimeException invalid) {
            history = new JSONArray();
        }
        JSONObject event = new JSONObject(true);
        event.put("versionNo", history.size() + 1);
        event.put("eventType", "CONCLUDED");
        event.put("conclusion", conclusion);
        event.put("triggerReason", "圆桌 v2 程序汇总");
        event.put("roundNumber", round);
        event.put("eventTime", at.getTime());
        history.add(event);
        return history.toJSONString();
    }

    // ---- run state and checkpoints ----

    private AiMeetingRoom activeRoom(Long meetingId, Long epoch) {
        AiMeetingRoom room = roomMapper.selectById(meetingId);
        if (room == null) return null;
        boolean active = MeetingStatusEnum.IN_PROGRESS.getCode().equals(room.getStatus())
                || MeetingStatusEnum.REOPENED.getCode().equals(room.getStatus());
        long current = room.getRunEpoch() == null ? 0L : room.getRunEpoch();
        return active && (epoch == null || current == epoch) ? room : null;
    }

    private void pause(Long meetingId, Long epoch, String reason) {
        AiMeetingRoom room = activeRoom(meetingId, epoch);
        if (room == null || epoch == null) return;
        try {
            if (roomMapper.updateStatusIfCurrentAndEpoch(meetingId, room.getStatus(), epoch,
                    MeetingStatusEnum.PAUSED.getCode()) == 1) {
                workflowService.markReviewedEvidenceBlocked(meetingId, reason);
            }
        } catch (RuntimeException pauseFailure) {
            log.warn("Roundtable v2 meeting {} could not be paused: {}", meetingId, pauseFailure.getMessage());
        }
    }

    private JSONObject loadObject(Long meetingId, String kind, long memberId) {
        AiMeetingV2Record stored = recordMapper.selectOne(meetingId, kind, memberId);
        return stored == null ? null : JSON.parseObject(stored.getPayload());
    }

    /** First writer wins; a concurrent duplicate returns what is already stored. */
    @SuppressWarnings("unchecked")
    private <T> T save(Long meetingId, String kind, long memberId, Long epoch, T payload) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(kind);
        record.setMemberId(memberId);
        record.setPayload(JSON.toJSONString(payload));
        record.setRunEpoch(epoch);
        try {
            recordMapper.insert(record);
            return payload;
        } catch (DuplicateKeyException alreadyStored) {
            String existing = recordMapper.selectOne(meetingId, kind, memberId).getPayload();
            return (T) (payload instanceof JSONArray ? JSON.parseArray(existing) : JSON.parseObject(existing));
        }
    }

    private static JSONObject parseObject(String reply) {
        if (reply == null) return null;
        int start = reply.indexOf('{');
        int end = reply.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return JSON.parseObject(reply.substring(start, end + 1));
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }

    private static String firstNonBlank(String first, String second) {
        return blank(first) ? second : first;
    }

    private static final class Answer {
        private final JSONArray answers;
        private final String error;

        private Answer(JSONArray answers, String error) {
            this.answers = answers;
            this.error = error;
        }

        private static Answer invalid(String error) {
            return new Answer(null, error);
        }
    }

    /** A stage cannot continue without the user, so the meeting is paused with a visible reason. */
    private static class Blocked extends RuntimeException {
        private Blocked(String reason) {
            super(reason);
        }
    }

    /** The model could not be reached; nothing is stored for the step, so resuming the meeting retries it. */
    private static final class ModelUnavailable extends Blocked {
        private ModelUnavailable(String who, String detail) {
            super("「" + who + "」的模型调用失败（" + detail + "），未返回回复");
        }
    }

    /**
     * Completed research and the questions still to search after a resume.
     */
    private static final class ResearchProgress {
        private int round = 1;
        private final JSONArray rounds;
        private final JSONArray own;
        private final List<String> visible;
        private final List<String> asked;
        private final int[] next;
        /** Null between rounds, when the next round still has to be planned. */
        private List<String> questions;
        private JSONArray lines = new JSONArray();

        private ResearchProgress(JSONArray rounds, JSONArray own, List<String> visible, List<String> asked, int[] next) {
            this.rounds = rounds;
            this.own = own;
            this.visible = visible;
            this.asked = asked;
            this.next = next;
        }

        private static ResearchProgress start(int facts, int leads, int gaps) {
            return new ResearchProgress(new JSONArray(), new JSONArray(), new ArrayList<>(), new ArrayList<>(),
                    new int[]{facts, leads, gaps});
        }

        private void plan(int round, List<String> questions) {
            this.round = round;
            this.questions = questions;
            this.lines = new JSONArray();
        }

        private void finishRound() {
            round++;
            questions = null;
            lines = new JSONArray();
        }

        private JSONObject boundary(AiMeetingMember member) {
            int completedRound = round;
            int completedQuestion = lines.size();
            if (lines.isEmpty() && !rounds.isEmpty()) {
                JSONObject last = rounds.getJSONObject(rounds.size() - 1);
                completedRound = last.getIntValue("round");
                completedQuestion = last.getJSONArray("questions").size();
            }
            String label = member.getMemberName() + (completedQuestion == 0 ? "取证开始前"
                    : "第 " + completedRound + " 轮第 " + completedQuestion + " 题之后");
            JSONObject boundary = interventionBoundary("research", member, label);
            boundary.put("round", completedRound);
            if (completedQuestion > 0) boundary.put("question", completedQuestion);
            return boundary;
        }

        private JSONObject toResearchRecord(AiMeetingMember member) {
            JSONArray soFar = new JSONArray();
            soFar.addAll(rounds);
            if (questions != null) {
                JSONObject current = new JSONObject(true);
                current.put("round", round);
                current.put("questions", lines);
                JSONArray pending = new JSONArray();
                for (int i = lines.size(); i < questions.size(); i++) pending.add(EvidenceCaliber.questionText(questions.get(i)));
                current.put("pending", pending);
                soFar.add(current);
            }
            JSONObject record = researchRecord(member, soFar, own, visible);
            record.put("inProgress", true);
            return record;
        }

        private JSONObject toJson() {
            JSONObject json = new JSONObject(true);
            json.put("round", round);
            json.put("rounds", rounds);
            json.put("own", own);
            json.put("visible", visible);
            json.put("asked", asked);
            json.put("next", next);
            json.put("questions", questions);
            json.put("lines", lines);
            return json;
        }

        private static ResearchProgress from(JSONObject json) {
            if (json == null) return null;
            JSONArray next = json.getJSONArray("next");
            ResearchProgress progress = new ResearchProgress(orEmpty(json.getJSONArray("rounds")),
                    orEmpty(json.getJSONArray("own")), strings(json.getJSONArray("visible")),
                    strings(json.getJSONArray("asked")),
                    new int[]{next.getIntValue(0), next.getIntValue(1), next.getIntValue(2)});
            progress.round = json.getIntValue("round");
            JSONArray questions = json.getJSONArray("questions");
            if (questions != null) {
                progress.plan(progress.round, strings(questions));
                progress.lines = orEmpty(json.getJSONArray("lines"));
            }
            return progress;
        }

        private static List<String> strings(JSONArray array) {
            List<String> values = new ArrayList<>();
            for (int i = 0; array != null && i < array.size(); i++) values.add(array.getString(i));
            return values;
        }

        private static JSONArray orEmpty(JSONArray array) {
            return array == null ? new JSONArray() : array;
        }
    }
}
