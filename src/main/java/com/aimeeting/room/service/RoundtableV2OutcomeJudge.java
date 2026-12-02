package com.aimeeting.room.service;

import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.entity.AiMeetingTrackingItem;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Judges a roundtable v2 outcome question once its horizon has passed and scores the forecasts with the
 * ranked probability score (RPS, main) and the Brier score, next to a uniform guess as the baseline.
 * The first verdict is stored and never recomputed.
 */
@Service
public class RoundtableV2OutcomeJudge implements ProgramTrackingHandler {

    static final String OUTCOME_EXPIRY = "OUTCOME_EXPIRY";
    static final String OUTCOME_JUDGEMENT = "OUTCOME_JUDGEMENT";
    private static final long MEETING_LEVEL = 0L;

    private final AiMeetingV2RecordMapper recordMapper;
    private final List<MeetingDomain> domains;

    public RoundtableV2OutcomeJudge(AiMeetingV2RecordMapper recordMapper, @Nullable List<MeetingDomain> domains) {
        this.recordMapper = recordMapper;
        this.domains = domains == null ? List.of() : domains;
    }

    /** JUDGED (stored), NOT_DUE, UNAVAILABLE (try again later) or NOT_APPLICABLE (nothing to judge). */
    public JSONObject judge(Long meetingId) {
        JSONObject stored = load(meetingId, OUTCOME_JUDGEMENT);
        if (stored != null) return stored;
        JSONObject card = load(meetingId, RoundtableV2Service.ISSUE_CARD);
        JSONObject question = load(meetingId, RoundtableV2Service.OUTCOME);
        JSONObject result = load(meetingId, RoundtableV2Service.RESULT);
        if (card == null || question == null) return verdict("NOT_APPLICABLE", "这场会议没有可判定的结果题");
        if (result == null || result.getJSONObject("outcome") == null) {
            return verdict("NOT_APPLICABLE", "会议还没有形成合议分布");
        }
        MeetingDomain.OutcomeObservation observed = null;
        for (MeetingDomain domain : domains) {
            observed = domain.observeOutcome(card, question);
            if (observed != null) break;
        }
        if (observed == null) return verdict("NOT_APPLICABLE", "没有能判定这道结果题的领域");
        if (MeetingDomain.OutcomeObservation.NOT_DUE.equals(observed.status)) {
            JSONObject pending = verdict("NOT_DUE", null);
            pending.put("elapsedTradingDays", observed.elapsedTradingDays);
            pending.put("horizonTradingDays", question.getIntValue("horizonTradingDays"));
            pending.put("baseDate", question.getString("baseDate"));
            watchMove(meetingId, question, observed, pending);
            return pending;
        }
        if (MeetingDomain.OutcomeObservation.UNAVAILABLE.equals(observed.status)) {
            return verdict("UNAVAILABLE", observed.reason);
        }
        JSONObject mode = load(meetingId, RoundtableV2Service.MEETING_MODE);
        boolean dualOutcome = mode != null && "CRUX".equals(mode.getString("discussionMode"))
                && result.getJSONObject("blindOutcome") != null;
        List<AiMeetingV2Record> records = recordMapper.selectByMeetingId(meetingId);
        List<JSONObject> answers = dualOutcome ? answersOf(records, RoundtableV2Service.ANSWER) : finalAnswers(records);
        JSONArray reestimates = null;
        if (dualOutcome) {
            reestimates = new JSONArray();
            reestimates.addAll(answersOf(records, CruxPeerDiscussion.ESTIMATE));
        }
        return save(meetingId, scored(question, result, answers, reestimates,
                load(meetingId, RoundtableV2Service.SOLO), observed));
    }

    @Override
    public boolean supports(String itemType) {
        return OUTCOME_EXPIRY.equals(itemType);
    }

    @Override
    public Check refresh(AiMeetingTrackingItem item) {
        JSONObject verdict = judge(item.getMeetingId());
        // After tomorrow's close (A-shares 15:00, Hong Kong 16:00), whatever time this check ran: a check during
        // trading would see an unsettled bar.
        Date tomorrow = Date.from(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1)
                .atTime(17, 0).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant());
        switch (verdict.getString("status")) {
            case "JUDGED":
                return new Check("success", note(verdict), null, true);
            case "NOT_DUE":
                return new Check("pending", "未到期：起点 " + verdict.getString("baseDate") + " 之后已过 "
                        + verdict.getIntValue("elapsedTradingDays") + "/" + verdict.getIntValue("horizonTradingDays")
                        + " 个交易日，明天再查。", tomorrow, false);
            case "UNAVAILABLE":
                return new Check("error", "暂时无法判定：" + verdict.getString("reason") + "。明天再查。", tomorrow, false);
            default:
                return new Check("error", verdict.getString("reason"), null, false);
        }
    }

    private static JSONObject scored(JSONObject question, JSONObject result, List<JSONObject> answers,
                                     JSONArray reestimates, JSONObject solo, MeetingDomain.OutcomeObservation observed) {
        JSONArray options = question.getJSONArray("options");
        double returnPct = PriceSeriesOutcome.returnPct(observed.baseClose, observed.endClose);
        int hit = bin(options, returnPct);
        JSONObject verdict = verdict("JUDGED", null);
        verdict.put("baseDate", observed.baseDate);
        verdict.put("baseClose", observed.baseClose);
        verdict.put("endDate", observed.endDate);
        verdict.put("endClose", observed.endClose);
        verdict.put("horizonTradingDays", question.getIntValue("horizonTradingDays"));
        verdict.put("returnPct", round(returnPct, 2));
        verdict.put("observedOptionId", options.getJSONObject(hit).getString("id"));
        verdict.put("observedLabel", options.getJSONObject(hit).getString("label"));
        verdict.put("source", observed.source);
        verdict.put("priceCaliber", observed.priceCaliber);

        double[] pooled = pooledForecast(result.getJSONObject("outcome"), options);
        double[] uniform = new double[options.size()];
        java.util.Arrays.fill(uniform, 1.0 / options.size());
        verdict.put("pooled", scores(pooled, hit));
        if (reestimates != null) {
            double[] blindPooled = pooledForecast(result.getJSONObject("blindOutcome"), options);
            verdict.put("blindPooled", scores(blindPooled, hit));
            verdict.put("deliberationEffect", round(rps(pooled, hit) - rps(blindPooled, hit), 4));
        }
        JSONObject history = question.getJSONObject("historyBins");
        if (history == null) verdict.put("historyUnavailable", "建题时未记录历史分布，无法计算历史基准");
        else verdict.put("history", scores(probabilitiesOf(history, options), hit));
        verdict.put("uniform", scores(uniform, hit));
        double[] walk = randomWalk(options, question.getDoubleValue("sigmaPct"));
        if (walk != null) {
            JSONObject randomWalk = scores(walk, hit);
            JSONArray probabilities = new JSONArray();
            for (double p : walk) probabilities.add(round(p, 4));
            randomWalk.put("probabilities", probabilities);
            verdict.put("randomWalk", randomWalk);
        }

        JSONArray members = new JSONArray();
        for (JSONObject answer : answers) {
            double[] forecast = forecastOf(answer, question.getString("id"), options);
            if (forecast == null) continue;
            JSONObject member = scores(forecast, hit);
            if (reestimates != null) {
                JSONObject blindScore = member;
                JSONObject estimate = CruxPeerDiscussion.byAuthor(reestimates, answer.getLongValue("memberId"));
                // Authors without opinions have a checkpoint, but no attempted re-estimate or fallback flag.
                boolean reestimated = estimate != null && Boolean.FALSE.equals(estimate.getBoolean("fallback"))
                        && !estimate.getBooleanValue("failed");
                double[] finalForecast = reestimated ? forecastOf(estimate, question.getString("id"), options) : null;
                if (finalForecast != null) member = scores(finalForecast, hit);
                member.put("blindRps", blindScore.get("rps"));
                member.put("blindBrier", blindScore.get("brier"));
                member.put("finalSource", finalForecast == null ? "盲答" : "再估");
            }
            member.put("memberId", answer.get("memberId"));
            member.put("memberName", answer.getString("memberName"));
            members.add(member);
        }
        verdict.put("members", members);
        // The on-request single analyst, scored the same way when it exists.
        double[] soloForecast = solo == null ? null : forecastOf(solo, question.getString("id"), options);
        if (soloForecast != null) verdict.put("solo", scores(soloForecast, hit));
        verdict.put("judgedAt", Instant.now().toString());
        return verdict;
    }

    /**
     * Which interval the return fell into. The middle interval includes both bounds; on the falling side the
     * lower bound belongs to the interval, on the rising side the upper bound does.
     */
    static int bin(JSONArray options, double returnPct) {
        for (int i = 0; i < options.size(); i++) {
            JSONObject option = options.getJSONObject(i);
            Double lower = option.getDouble("lowerPct");
            Double upper = option.getDouble("upperPct");
            boolean in;
            if (lower == null) in = returnPct < upper;
            else if (upper == null) in = returnPct > lower;
            else if (lower < 0 && upper > 0) in = returnPct >= lower && returnPct <= upper;
            else if (upper <= 0) in = returnPct >= lower && returnPct < upper;
            else in = returnPct > lower && returnPct <= upper;
            if (in) return i;
        }
        throw new IllegalStateException("return " + returnPct + "% matches no outcome interval");
    }

    /**
     * What a driftless random walk with the question's own σ (the horizon volatility the intervals were cut from)
     * gives each interval: a harder baseline than equal odds, since the middle interval is the likeliest.
     */
    static double[] randomWalk(JSONArray options, double sigmaPct) {
        if (!(sigmaPct > 0)) return null;
        double[] probabilities = new double[options.size()];
        for (int i = 0; i < options.size(); i++) {
            JSONObject option = options.getJSONObject(i);
            Double lower = option.getDouble("lowerPct");
            Double upper = option.getDouble("upperPct");
            double below = upper == null ? 1 : normalCdf(upper / sigmaPct);
            double above = lower == null ? 0 : normalCdf(lower / sigmaPct);
            probabilities[i] = below - above;
        }
        return probabilities;
    }

    /** Standard normal CDF (Abramowitz–Stegun 7.1.26, absolute error below 1.5e-7). */
    private static double normalCdf(double z) {
        double x = Math.abs(z) / Math.sqrt(2);
        double t = 1 / (1 + 0.3275911 * x);
        double erf = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t
                + 0.254829592) * t * Math.exp(-x * x);
        return z >= 0 ? 0.5 * (1 + erf) : 0.5 * (1 - erf);
    }

    /** Unrounded so deliberation effects are rounded only after subtracting the two scores. */
    private static double rps(double[] forecast, int hit) {
        double cumulativeForecast = 0;
        double rps = 0;
        for (int k = 0; k < forecast.length - 1; k++) {
            cumulativeForecast += forecast[k];
            double cumulativeOutcome = k >= hit ? 1 : 0;
            rps += Math.pow(cumulativeForecast - cumulativeOutcome, 2);
        }
        return rps / (forecast.length - 1);
    }

    /** RPS averages cumulative squared gaps; Brier sums squared gaps per interval. */
    private static JSONObject scores(double[] forecast, int hit) {
        double brier = 0;
        for (int k = 0; k < forecast.length; k++) brier += Math.pow(forecast[k] - (k == hit ? 1 : 0), 2);
        JSONObject scores = new JSONObject(true);
        scores.put("rps", round(rps(forecast, hit), 4));
        scores.put("brier", round(brier, 4));
        return scores;
    }

    private static double[] forecastOf(JSONObject answer, String questionId, JSONArray options) {
        JSONArray items = answer.getJSONArray("answers");
        for (int i = 0; items != null && i < items.size(); i++) {
            JSONObject probabilities = items.getJSONObject(i).getJSONObject("probabilities");
            if (!questionId.equals(items.getJSONObject(i).getString("questionId")) || probabilities == null) continue;
            return probabilitiesOf(probabilities, options);
        }
        return null;
    }

    private static double[] probabilitiesOf(JSONObject probabilities, JSONArray options) {
        double[] forecast = new double[options.size()];
        for (int k = 0; k < forecast.length; k++) {
            forecast[k] = probabilities.getDoubleValue(options.getJSONObject(k).getString("id"));
        }
        return forecast;
    }

    private static double[] pooledForecast(JSONObject pooled, JSONArray options) {
        double[] forecast = new double[options.size()];
        JSONArray summary = pooled.getJSONArray("options");
        for (int i = 0; i < options.size(); i++) {
            String id = options.getJSONObject(i).getString("id");
            for (Object item : summary) {
                JSONObject line = (JSONObject) item;
                if (id.equals(line.getString("id"))) forecast[i] = line.getDoubleValue("mean");
            }
        }
        return forecast;
    }

    /** The answers the summary was built from: the latest re-estimate round, else the first answers. */
    private static List<JSONObject> finalAnswers(List<AiMeetingV2Record> records) {
        for (String kind : List.of(RoundtableV2Service.FINAL_ANSWER + RoundtableV2Service.SECOND_ROUND,
                RoundtableV2Service.FINAL_ANSWER, RoundtableV2Service.ANSWER)) {
            List<JSONObject> answers = answersOf(records, kind);
            if (!answers.isEmpty()) return answers;
        }
        return List.of();
    }

    private static List<JSONObject> answersOf(List<AiMeetingV2Record> records, String kind) {
        List<JSONObject> answers = new ArrayList<>();
        for (AiMeetingV2Record record : records == null ? List.<AiMeetingV2Record>of() : records) {
            if (!kind.equals(record.getKind())) continue;
            JSONObject answer = JSON.parseObject(record.getPayload());
            if (!answer.getBooleanValue("skipped")) answers.add(answer);
        }
        return answers;
    }

    private static String note(JSONObject verdict) {
        StringBuilder sb = new StringBuilder("到期判定：实际涨跌 ")
                .append(signed(verdict.getDoubleValue("returnPct"))).append("%（")
                .append(verdict.getString("baseDate")).append(" 收盘 ").append(verdict.getBigDecimal("baseClose"))
                .append(" → ").append(verdict.getString("endDate")).append(" 收盘 ").append(verdict.getBigDecimal("endClose"))
                .append("，").append(priceCaliber(verdict)).append("），落在「")
                .append(verdict.getString("observedLabel")).append("」。");
        JSONObject blindPooled = verdict.getJSONObject("blindPooled");
        if (blindPooled == null) sb.append("合议 RPS ").append(verdict.getJSONObject("pooled").getBigDecimal("rps"));
        else {
            sb.append("盲答合并 RPS ").append(blindPooled.getBigDecimal("rps"))
                    .append("，最终合并 RPS ").append(verdict.getJSONObject("pooled").getBigDecimal("rps"))
                    .append("，差值（最终−盲答） ").append(verdict.getBigDecimal("deliberationEffect"));
            JSONObject history = verdict.getJSONObject("history");
            if (history != null) sb.append("，历史分布基准 RPS ").append(history.getBigDecimal("rps"));
        }
        sb.append("（越低越好），均匀猜测基准 ")
                .append(verdict.getJSONObject("uniform").getBigDecimal("rps"));
        JSONArray members = verdict.getJSONArray("members");
        for (int i = 0; i < members.size(); i++) {
            JSONObject member = members.getJSONObject(i);
            sb.append(i == 0 ? "；议员：" : "，").append(member.getString("memberName")).append(" ")
                    .append(member.getBigDecimal("rps"));
        }
        return sb.append("。").toString();
    }

    /** A verdict stored before the series was recorded keeps the wording it was first shown with. */
    private static String priceCaliber(JSONObject verdict) {
        String caliber = verdict.getString("priceCaliber");
        return caliber != null ? caliber : verdict.getString("source") + "前复权";
    }

    private static String signed(double value) {
        return (value > 0 ? "+" : "") + BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static JSONObject verdict(String status, String reason) {
        JSONObject verdict = new JSONObject(true);
        verdict.put("status", status);
        if (reason != null) verdict.put("reason", reason);
        return verdict;
    }

    private static BigDecimal round(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP);
    }

    private JSONObject load(Long meetingId, String kind) {
        AiMeetingV2Record record = recordMapper.selectOne(meetingId, kind, MEETING_LEVEL);
        return record == null ? null : JSON.parseObject(record.getPayload());
    }

    /** A move this many standard deviations from the start, before expiry, suggests a review. */
    static final double REVIEW_Z = 1.5;

    /**
     * Before expiry the move so far is compared with the volatility the intervals were cut from, scaled to the
     * days elapsed. Beyond {@link #REVIEW_Z} the meeting is marked once as worth a review; nothing is run.
     */
    private void watchMove(Long meetingId, JSONObject question, MeetingDomain.OutcomeObservation observed,
                           JSONObject pending) {
        double sigmaPct = question.getDoubleValue("sigmaPct");
        int horizon = question.getIntValue("horizonTradingDays");
        if (observed.elapsedTradingDays < 1 || !(sigmaPct > 0) || horizon <= 0 || observed.baseClose == null
                || observed.endClose == null || observed.baseClose.signum() <= 0) return;
        double returnPct = PriceSeriesOutcome.returnPct(observed.baseClose, observed.endClose);
        double z = returnPct / (sigmaPct * Math.sqrt((double) observed.elapsedTradingDays / horizon));
        pending.put("returnPct", round(returnPct, 2));
        pending.put("z", round(z, 2));
        if (Math.abs(z) < REVIEW_Z || recordMapper.selectOne(meetingId, RoundtableV2Service.REVIEW_HINT, MEETING_LEVEL) != null) {
            return;
        }
        JSONObject hint = new JSONObject(true);
        hint.put("kind", "PRICE");
        hint.put("text", "截至 " + observed.endDate + " 收盘 " + observed.endClose + "，自 " + observed.baseDate + " 收盘 "
                + observed.baseClose + " 起 " + (returnPct > 0 ? "+" : "") + String.format("%.2f", returnPct) + "%，约 "
                + String.format("%.1f", Math.abs(z)) + " 个标准差（按 " + observed.elapsedTradingDays
                + " 个交易日的预期波动），超出预期，建议复议");
        hint.put("returnPct", round(returnPct, 2));
        hint.put("z", round(z, 2));
        hint.put("at", new Date());
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(RoundtableV2Service.REVIEW_HINT);
        record.setMemberId(MEETING_LEVEL);
        record.setPayload(JSON.toJSONString(hint));
        try {
            recordMapper.insert(record);
        } catch (DuplicateKeyException alreadyMarked) {
            // Marked by a concurrent check.
        }
    }

    /** First verdict wins; a concurrent judgment returns what is already stored. */
    private JSONObject save(Long meetingId, JSONObject verdict) {
        AiMeetingV2Record result = recordMapper.selectOne(meetingId, RoundtableV2Service.RESULT, MEETING_LEVEL);
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setMeetingId(meetingId);
        record.setKind(OUTCOME_JUDGEMENT);
        record.setMemberId(MEETING_LEVEL);
        record.setPayload(JSON.toJSONString(verdict));
        record.setRunEpoch(result == null ? null : result.getRunEpoch());
        try {
            recordMapper.insert(record);
            return verdict;
        } catch (DuplicateKeyException alreadyJudged) {
            return load(meetingId, OUTCOME_JUDGEMENT);
        }
    }
}
