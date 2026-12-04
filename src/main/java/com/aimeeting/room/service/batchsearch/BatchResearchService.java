package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.Verification.Status;

import java.util.ArrayList;
import java.util.Collections;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Orchestrates batch web search and official-series verification for research questions.
 */
public final class BatchResearchService {

    private BatchResearchService() {
    }

    public static List<BatchFact> resolve(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            String cutoff) {
        return resolveInternal(questions, finder, source, cutoff, null);
    }

    public static List<BatchFact> resolve(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            String cutoff,
            PageSource pages) {
        Objects.requireNonNull(pages, "pages");
        return resolveInternal(questions, finder, source, cutoff, pages);
    }

    /**
     * Plan path first, search for the rest. A router writes a fetch plan per question; the program executes the "data"
     * plans it can (gold series, Treasury curves), a reviewer checks each executed recipe against its question, and an
     * agreed result becomes F with method 程序取数计算. Every other question goes to the one search call, exactly as in
     * the 5-argument method; a plan that was tried but not adopted leaves its reason in the note.
     */
    public static List<BatchFact> resolve(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            ZonedDateTime cutoff,
            PageSource pages,
            PlanPath plans) {
        Objects.requireNonNull(questions, "questions");
        Objects.requireNonNull(finder, "finder");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(cutoff, "cutoff");
        Objects.requireNonNull(plans, "plans");
        if (questions.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, FetchPlan> routed;
        try {
            routed = FetchPlanParser.parse(plans.router().run(PlanPrompts.router(questions, cutoff)));
        } catch (RuntimeException routerFailed) {
            routed = Collections.emptyMap();
        }

        PlanExecutor executor = new PlanExecutor(source, plans.gold(), cutoff);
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

        List<BatchQuestion> rest = new ArrayList<>();
        for (BatchQuestion q : questions) {
            if (!computed.containsKey(q.id())) {
                rest.add(q);
            }
        }
        Map<String, BatchFact> searched = new HashMap<>();
        for (BatchFact f : resolveInternal(rest, finder, source, PlanPrompts.cutoffText(cutoff), pages)) {
            String why = notAdopted.get(f.questionId());
            searched.put(f.questionId(), why == null ? f : new BatchFact(f.questionId(), f.tier(), f.value(), f.officialValue(),
                    f.method(), "程序取数未采用：" + why + "；" + (f.note() == null ? "" : f.note()), f.source(), f.publishedDate()));
        }

        List<BatchFact> facts = new ArrayList<>(questions.size());
        for (BatchQuestion q : questions) {
            facts.add(computed.containsKey(q.id()) ? computed.get(q.id()) : searched.get(q.id()));
        }
        return facts;
    }

    private static String withUnit(double value, String unit) {
        String number = PlanExecutor.number(value);
        if (unit == null || unit.isBlank()) return number;
        return "%".equals(unit) ? number + "%" : number + " " + unit;
    }

    private static List<BatchFact> resolveInternal(
            List<BatchQuestion> questions,
            BatchFinder finder,
            OfficialSeriesSource source,
            String cutoff,
            PageSource pages) {
        Objects.requireNonNull(questions, "questions");
        Objects.requireNonNull(finder, "finder");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(cutoff, "cutoff");

        if (questions.isEmpty()) {
            return Collections.emptyList();
        }

        String prompt = BatchSearchPrompt.build(questions, cutoff);
        String reply = finder.run(prompt);
        Map<String, BatchAnswer> answers = BatchSearchReplyParser.parse(reply);
        Map<String, Optional<String>> pageCache = pages != null ? new HashMap<>() : null;

        List<BatchFact> facts = new ArrayList<>(questions.size());
        for (BatchQuestion q : questions) {
            facts.add(resolveOne(q, answers.get(q.id()), source, pages, pageCache));
        }
        return facts;
    }

    private static BatchFact resolveOne(
            BatchQuestion question,
            BatchAnswer answer,
            OfficialSeriesSource source,
            PageSource pages,
            Map<String, Optional<String>> pageCache) {
        if (answer == null || answer.notFound() || answer.value() == null || answer.value().isBlank()) {
            String value = (answer != null && answer.value() != null && !answer.value().isBlank())
                    ? answer.value() : "查不到";
            String note = answer != null ? answer.value() : "回复中缺少该题答案";
            String src = answer != null ? answer.source() : "";
            String pub = answer != null ? answer.publishedDate() : "";
            return new BatchFact(question.id(), "G", value, null, "查不到", note, src, pub);
        }

        Optional<OfficialSeriesQuery> queryOpt = OfficialSeriesClassifier.classify(question.text());
        if (queryOpt.isEmpty()) {
            return resolveByPageOrSearch(question, answer, "", pages, pageCache);
        }

        Verification verification = OfficialSeriesVerifier.verify(queryOpt.get(), answer, source);
        if (verification.status() == Status.MATCH) {
            return new BatchFact(
                    question.id(),
                    "F",
                    answer.value(),
                    verification.officialValue(),
                    "官方接口核对",
                    verification.note(),
                    answer.source(),
                    answer.publishedDate());
        }
        if (verification.status() == Status.MISMATCH) {
            String officialText = verification.officialValue() != null
                    ? OfficialSeriesVerifier.formatNumber(verification.officialValue())
                    : answer.value();
            return new BatchFact(
                    question.id(),
                    "F",
                    officialText,
                    verification.officialValue(),
                    "官方接口核对",
                    verification.note(),
                    answer.source(),
                    answer.publishedDate());
        }
        return resolveByPageOrSearch(question, answer, verification.note(), pages, pageCache);
    }

    private static BatchFact resolveByPageOrSearch(
            BatchQuestion question,
            BatchAnswer answer,
            String existingNote,
            PageSource pages,
            Map<String, Optional<String>> pageCache) {
        if (pages != null) {
            Optional<String> urlOpt = OfficialSources.firstOfficialUrl(answer.source());
            if (urlOpt.isPresent()) {
                String pageText = fetchPageSafely(urlOpt.get(), pages, pageCache);
                if (pageText != null) {
                    PageCheck check = OfficialPageCheck.check(answer, pageText);
                    if (check.result() == PageCheck.Result.PASS) {
                        return new BatchFact(
                                question.id(),
                                "F",
                                answer.value(),
                                null,
                                "官方原页面核对",
                                check.reason(),
                                answer.source(),
                                answer.publishedDate());
                    }
                }
            }
        }
        return new BatchFact(
                question.id(),
                "L",
                answer.value(),
                null,
                "仅搜索",
                existingNote,
                answer.source(),
                answer.publishedDate());
    }

    private static String fetchPageSafely(
            String url,
            PageSource pages,
            Map<String, Optional<String>> pageCache) {
        Optional<String> cached = pageCache.get(url);
        if (cached != null) {
            return cached.orElse(null);
        }
        // One read can time out (meeting 108 replay); retry once, and remember only a page actually read so a
        // failure does not cost every later question citing the same page.
        String fetched = readOnce(url, pages);
        if (fetched == null) fetched = readOnce(url, pages);
        if (fetched != null) pageCache.put(url, Optional.of(fetched));
        return fetched;
    }

    private static String readOnce(String url, PageSource pages) {
        try {
            return pages.text(url);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
