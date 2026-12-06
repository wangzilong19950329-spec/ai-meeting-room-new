package com.aimeeting.room.service.batchsearch;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Answers a batch of research questions: optionally the plan path first (the program fetches and computes what it
 * can), then one search call for the rest, whose answers are checked against their source pages.
 */
public final class BatchResearchService {

    private BatchResearchService() {
    }

    /**
     * Search only. A found answer is L (仅搜索) unless the page check upgrades it to F (官方原页面核对); an answer
     * not found, or missing from the reply, is G (查不到).
     */
    public static List<BatchFact> resolve(List<BatchQuestion> questions, BatchFinder finder, ZonedDateTime cutoff, SearchCheck check) {
        Objects.requireNonNull(questions, "questions");
        Objects.requireNonNull(finder, "finder");
        Objects.requireNonNull(cutoff, "cutoff");
        Objects.requireNonNull(check, "check");
        if (questions.isEmpty()) {
            return Collections.emptyList();
        }
        String reply = finder.run(BatchSearchPrompt.build(questions, PlanPrompts.cutoffText(cutoff)));
        Map<String, BatchAnswer> answers = BatchSearchReplyParser.parse(reply);
        Map<String, PageJudge.Outcome> outcomes = check.enabled()
                ? PageJudge.check(questions, answers, check) : Collections.emptyMap();

        List<BatchFact> facts = new ArrayList<>(questions.size());
        for (BatchQuestion q : questions) {
            facts.add(fact(q, answers.get(q.id()), outcomes.get(q.id())));
        }
        return facts;
    }

    private static BatchFact fact(BatchQuestion question, BatchAnswer answer, PageJudge.Outcome outcome) {
        if (answer == null || answer.notFound() || answer.value() == null || answer.value().isBlank()) {
            String value = (answer != null && answer.value() != null && !answer.value().isBlank()) ? answer.value() : "查不到";
            String note = answer != null ? answer.value() : "回复中缺少该题答案";
            String src = answer != null ? answer.source() : "";
            String pub = answer != null ? answer.publishedDate() : "";
            return new BatchFact(question.id(), "G", value, null, "查不到", note, src, pub);
        }
        if (outcome != null && outcome.upgraded) {
            return new BatchFact(question.id(), "F", answer.value(), null, "官方原页面核对", outcome.note,
                    answer.source(), answer.publishedDate(), answer.unit(), answer.period());
        }
        return new BatchFact(question.id(), "L", answer.value(), null, "仅搜索", outcome == null ? "" : outcome.note,
                answer.source(), answer.publishedDate(), answer.unit(), answer.period());
    }

    /**
     * Plan path first, search for the rest. A router writes a fetch plan per question; the program executes the "data"
     * plans it can (gold series, Treasury curves), a reviewer checks each executed recipe against its question, and an
     * agreed result becomes F with method 程序取数计算. Every other question goes to the one search call; a plan that
     * was tried but not adopted leaves its reason in the note.
     */
    public static List<BatchFact> resolve(List<BatchQuestion> questions, BatchFinder finder, OfficialSeriesSource source,
                                          ZonedDateTime cutoff, SearchCheck check, PlanPath plans) {
        Objects.requireNonNull(questions, "questions");
        Objects.requireNonNull(finder, "finder");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(cutoff, "cutoff");
        Objects.requireNonNull(check, "check");
        Objects.requireNonNull(plans, "plans");
        if (questions.isEmpty()) {
            return Collections.emptyList();
        }

        // The meeting's own series is loaded once: its description goes into the router prompt, its bars to the executor.
        DailySeries own = null;
        String ownText;
        if (plans.series() == null) {
            ownText = PlanPrompts.NO_SERIES;
        } else {
            try {
                own = plans.series().load();
                ownText = own == null ? PlanPrompts.SERIES_FAILED : own.describe();
            } catch (RuntimeException seriesFailed) {
                ownText = PlanPrompts.SERIES_FAILED;
            }
        }
        DailySeries loaded = own;
        SeriesSource ownSource = loaded == null ? null : () -> loaded;

        Map<String, FetchPlan> routed;
        try {
            routed = FetchPlanParser.parse(plans.router().run(PlanPrompts.router(questions, cutoff, ownText)));
        } catch (RuntimeException routerFailed) {
            routed = Collections.emptyMap();
        }

        PlanExecutor executor = new PlanExecutor(source, ownSource, plans.quotes(), cutoff, plans.clock());
        Map<String, PlanResult> executed = new LinkedHashMap<>();
        Map<String, String> notAdopted = new HashMap<>();
        for (BatchQuestion q : questions) {
            FetchPlan plan = routed.get(q.id());
            if (plan == null || !"data".equals(plan.route())) {
                continue;
            }
            try {
                executed.put(q.id(), executor.execute(plan));
            } catch (PlanException e) {
                notAdopted.put(q.id(), e.getMessage());
            }
        }

        Map<String, PlanPrompts.Verdict> verdicts = Collections.emptyMap();
        String reviewFailure = null;
        if (!executed.isEmpty()) {
            try {
                verdicts = PlanPrompts.verdicts(plans.reviewer().run(PlanPrompts.review(questions, executed, cutoff)));
            } catch (RuntimeException reviewerFailed) {
                reviewFailure = "复核调用失败：" + reviewerFailed.getMessage();
            }
        }

        Map<String, BatchFact> computed = new HashMap<>();
        for (Map.Entry<String, PlanResult> e : executed.entrySet()) {
            PlanPrompts.Verdict v = verdicts.get(e.getKey());
            if (v != null && v.agree) {
                PlanResult r = e.getValue();
                String unit = routed.get(e.getKey()).unit();
                computed.put(e.getKey(), new BatchFact(e.getKey(), "F", withUnit(r.value(), unit), r.value(), "程序取数计算",
                        r.recipe() + "\n复核：" + v.reason, r.source(), r.lastDate()));
            } else {
                notAdopted.put(e.getKey(), reviewFailure != null ? reviewFailure
                        : v == null ? "复核没有给出结论" : "复核不同意：" + v.reason);
            }
        }

        // The meeting's own series can only come from the program: search cannot reach it and would answer with another
        // provider's series (the proxy replay of meeting 108 did, 4 errors), so a plan on it that was not adopted is a gap.
        for (Map.Entry<String, String> e : notAdopted.entrySet()) {
            if (usesOwnSeries(routed.get(e.getKey()))) {
                computed.put(e.getKey(), new BatchFact(e.getKey(), "G", "查不到", null, "查不到",
                        "程序取数未采用：" + e.getValue() + "；会议自身序列只由程序取数，不转搜索", "", ""));
            }
        }

        List<BatchQuestion> rest = new ArrayList<>();
        for (BatchQuestion q : questions) {
            if (!computed.containsKey(q.id())) {
                rest.add(q);
            }
        }
        Map<String, BatchFact> searched = new HashMap<>();
        for (BatchFact f : resolve(rest, finder, cutoff, check)) {
            String why = notAdopted.get(f.questionId());
            searched.put(f.questionId(), why == null ? f : new BatchFact(f.questionId(), f.tier(), f.value(), f.officialValue(),
                    f.method(), "程序取数未采用：" + why + "；" + (f.note() == null ? "" : f.note()), f.source(), f.publishedDate(),
                    f.unit(), f.period()));
        }

        List<BatchFact> facts = new ArrayList<>(questions.size());
        for (BatchQuestion q : questions) {
            facts.add(computed.containsKey(q.id()) ? computed.get(q.id()) : searched.get(q.id()));
        }
        return facts;
    }

    /** True when any input of a data plan reads the meeting's own series ("gold" is its name before 2026-12-05). */
    private static boolean usesOwnSeries(FetchPlan plan) {
        if (plan == null || plan.inputs() == null) return false;
        for (com.alibaba.fastjson.JSONObject spec : plan.inputs().values()) {
            String src = spec == null ? null : spec.getString("src");
            if ("series".equals(src) || "gold".equals(src)) return true;
        }
        return false;
    }

    private static String withUnit(double value, String unit) {
        String number = PlanExecutor.number(value);
        if (unit == null || unit.isBlank()) return number;
        return "%".equals(unit) ? number + "%" : number + " " + unit;
    }
}
