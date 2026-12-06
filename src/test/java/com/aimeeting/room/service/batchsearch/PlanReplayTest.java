package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance for the plan path on meetings 106 and 108, offline: Sonnet's real router reply, the saved gold series and
 * Treasury curves, a reviewer that agrees unless told otherwise, and a search finder that finds nothing.
 */
class PlanReplayTest {

    private static final Pattern ITEM = Pattern.compile("(?m)^\\[(\\d+)\\]");

    private static Set<String> ids(String prompt) {
        Set<String> ids = new LinkedHashSet<>();
        Matcher m = ITEM.matcher(prompt);
        while (m.find()) ids.add(m.group(1));
        return ids;
    }

    /** Agrees with every item in the review prompt except the given ids. */
    private static BatchFinder reviewer(Set<String> disagree, List<String> prompts) {
        return prompt -> {
            prompts.add(prompt);
            StringBuilder sb = new StringBuilder("[");
            for (String id : ids(prompt)) {
                if (sb.length() > 1) sb.append(',');
                boolean no = disagree.contains(id);
                sb.append("{\"id\":\"").append(id).append("\",\"verdict\":\"").append(no ? "不同意" : "同意")
                        .append("\",\"reason\":\"").append(no ? "窗口应包含当日" : "口径一致").append("\"}");
            }
            return sb.append(']').toString();
        };
    }

    private static final class Run {
        final List<BatchFact> facts;
        final List<String> routerPrompts = new ArrayList<>();
        final List<String> reviewPrompts = new ArrayList<>();
        final List<String> searchPrompts = new ArrayList<>();

        Run(List<BatchQuestion> questions, ZonedDateTime cutoff, Set<String> disagree, boolean routerFails) {
            BatchFinder router = prompt -> {
                routerPrompts.add(prompt);
                if (routerFails) throw new BatchFinderException("router timeout");
                return PlanFixtures.routerReply();
            };
            BatchFinder search = prompt -> {
                searchPrompts.add(prompt);
                return "";
            };
            PlanPath path = new PlanPath(router, reviewer(disagree, reviewPrompts), PlanFixtures.goldSource());
            facts = BatchResearchService.resolve(questions, search, BatchSearchFixtures.stubOfficialSource(), cutoff, SearchCheck.none(), path);
        }

        Map<String, BatchFact> byId() {
            return facts.stream().collect(Collectors.toMap(BatchFact::questionId, Function.identity()));
        }
    }

    private static void checkMeeting(List<BatchQuestion> questions, ZonedDateTime cutoff) {
        Run run = new Run(questions, cutoff, Set.of(), false);
        Map<String, Double> expected = PlanFixtures.expected();
        Set<String> mine = questions.stream().map(BatchQuestion::id).filter(expected::containsKey).collect(Collectors.toSet());
        assertFalse(mine.isEmpty());

        assertEquals(questions.stream().map(BatchQuestion::id).collect(Collectors.toList()),
                run.facts.stream().map(BatchFact::questionId).collect(Collectors.toList()), "one fact per question, in order");
        Map<String, BatchFact> byId = run.byId();
        for (String id : mine) {
            BatchFact f = byId.get(id);
            assertEquals("F", f.tier(), id);
            assertEquals("程序取数计算", f.method(), id);
            double want = expected.get(id);
            assertEquals(want, f.officialValue(), 1e-6 * Math.max(1, Math.abs(want)), id);
            assertTrue(f.note().contains("复核"), id + ": " + f.note());
        }
        for (BatchFact f : run.facts) {
            if (!mine.contains(f.questionId())) assertFalse("程序取数计算".equals(f.method()), f.questionId());
        }
        // the search call carries only the questions the program did not answer
        assertEquals(1, run.searchPrompts.size());
        for (BatchQuestion q : questions) {
            String firstLine = q.text().split("\\R")[0];
            assertEquals(!mine.contains(q.id()), run.searchPrompts.get(0).contains(firstLine), q.id());
        }
        assertEquals(1, run.routerPrompts.size());
        assertEquals(1, run.reviewPrompts.size());
        assertEquals(mine, ids(run.reviewPrompts.get(0)));
    }

    @Test
    void meeting106GoldAndTreasuryQuestionsAreComputed() {
        checkMeeting(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106);
    }

    @Test
    void meeting108GoldAndTreasuryQuestionsAreComputed() {
        checkMeeting(PlanFixtures.questions108(), PlanFixtures.CUTOFF_108);
    }

    @Test
    void theRouterAndReviewerSeeTheCutoffQuestionsAndFetchedValues() {
        Run run = new Run(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106, Set.of(), false);
        String router = run.routerPrompts.get(0);
        assertTrue(router.contains("2026-12-01 18:00") && router.contains("纽约"), "cutoff missing from router prompt");
        assertTrue(router.contains("[617]") && router.contains("[708]"));
        String review = run.reviewPrompts.get(0);
        assertTrue(review.contains("[617]") && review.contains("2.07") && review.contains("2.88"), "fetched values missing from review prompt");
    }

    // User decision 2026-12-06: the meeting's own series can only come from the program. Search cannot reach it and
    // the proxy replay of meeting 108 substituted other gold series for it (4 errors), so a rejected plan on it is a gap.
    @Test
    void aRejectedPlanOnTheMeetingsOwnSeriesIsAGapAndIsNotSearched() {
        Run run = new Run(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106, Set.of("704"), false);
        BatchFact f = run.byId().get("704");
        assertEquals("G", f.tier(), f.toString());
        assertTrue(f.note().contains("程序取数未采用") && f.note().contains("窗口应包含当日")
                && f.note().contains("不转搜索"), f.note());
        assertFalse(run.searchPrompts.get(0).contains("此前60个交易日最高收盘价"));
        assertEquals("程序取数计算", run.byId().get("617").method());
    }

    @Test
    void aRejectedPlanOnAnotherSourceStillFallsBackToSearchAndSaysWhy() {
        Run run = new Run(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106, Set.of("617"), false);
        BatchFact f = run.byId().get("617");
        assertFalse("程序取数计算".equals(f.method()));
        assertTrue(f.note().contains("程序取数未采用") && f.note().contains("窗口应包含当日"), f.note());
        String firstLine = PlanFixtures.questions106().stream().filter(q -> "617".equals(q.id())).findFirst()
                .orElseThrow().text().split("\\R")[0];
        assertTrue(run.searchPrompts.get(0).contains(firstLine));
    }

    @Test
    void aFailedRouterLeavesEveryQuestionToSearch() {
        Run run = new Run(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106, Set.of(), true);
        assertEquals(92, run.facts.size());
        assertTrue(run.facts.stream().noneMatch(f -> "程序取数计算".equals(f.method())));
        assertTrue(run.reviewPrompts.isEmpty());
        assertEquals(1, run.searchPrompts.size());
    }

    @Test
    void cftcAndBlsPlansFallBackUntilTheProgramCanFetchThem() {
        Run run = new Run(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106, Set.of(), false);
        for (String id : new String[]{"623", "631", "638", "707"}) {
            BatchFact f = run.byId().get(id);
            assertFalse("程序取数计算".equals(f.method()), id);
            assertTrue(f.note().contains("程序取数未采用"), id + ": " + f.note());
        }
    }
}
