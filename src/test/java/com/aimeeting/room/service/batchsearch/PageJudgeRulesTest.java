package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PageJudgeRulesTest {

    private static final String PAGE_B = "Gold Demand Trends Q3. Central banks bought 321.2 tonnes in Q3, up 42% y/y. Recycling fell 8% y/y.";

    private static String reply(String id, String value, String source) {
        return "【问题 1｜编号 " + id + "】\n数值：" + value + "\n单位：吨\n数据对应的时期：2026年第三季度\n来源网址：" + source
                + "\n来源发布日期：2026-11-03\n原文引用：Central banks bought " + value + " tonnes in Q3\n\n";
    }

    /** A judge that supports everything with the given evidence and calls every site official, counting its calls. */
    private static BatchFinder judge(String evidence, AtomicInteger pageCalls, List<String> pagePrompts) {
        return prompt -> {
            StringBuilder sb = new StringBuilder("[");
            for (String id : JudgeFixtures.ids(prompt)) {
                if (sb.length() > 1) sb.append(',');
                if (prompt.contains("页面片段")) {
                    sb.append("{\"id\":\"").append(id).append("\",\"verdict\":\"支持\",\"evidence\":\"").append(evidence)
                            .append("\",\"reason\":\"表中第三季度\"}");
                } else {
                    sb.append("{\"id\":\"").append(id).append("\",\"official\":true,\"publisher\":\"WGC\",\"reason\":\"行业组织自己的报告\"}");
                }
            }
            if (prompt.contains("页面片段")) {
                pageCalls.incrementAndGet();
                pagePrompts.add(prompt);
            }
            return sb.append(']').toString();
        };
    }

    private static BatchFact one(String value, String source, Map<String, String> pages, BatchFinder judge) {
        List<BatchFact> facts = BatchResearchService.resolve(List.of(new BatchQuestion("Q1", "【最新】央行购金量是多少吨？")),
                p -> reply("Q1", value, source), JudgeFixtures.CUTOFF, new SearchCheck(pages::get, judge));
        assertEquals(1, facts.size());
        return facts.get(0);
    }

    @Test
    void theFirstCitedPageThatContainsTheNumberIsJudged() {
        AtomicInteger calls = new AtomicInteger();
        List<String> prompts = new ArrayList<>();
        Map<String, String> pages = Map.of("https://a.example/x", "nothing relevant here", "https://b.example/y", PAGE_B);
        BatchFact f = one("321.2", "https://a.example/x ；https://b.example/y", pages,
                judge("Central banks bought 321.2 tonnes in Q3", calls, prompts));
        assertEquals("F", f.tier());
        assertEquals("官方原页面核对", f.method());
        assertTrue(prompts.get(0).contains("b.example") && !prompts.get(0).contains("a.example/x"), prompts.get(0));
    }

    @Test
    void evidenceMustBeOnThePageAndContainTheNumber() {
        Map<String, String> pages = Map.of("https://b.example/y", PAGE_B);
        AtomicInteger calls = new AtomicInteger();
        assertEquals("L", one("321.2", "https://b.example/y", pages, judge("Central banks bought 321.2 tonnes in 2025", calls, new ArrayList<>())).tier());
        assertEquals("L", one("321.2", "https://b.example/y", pages, judge("Central banks bought", calls, new ArrayList<>())).tier());
        assertEquals(2, calls.get());
    }

    @Test
    void noNumberOnThePageOrADateAnswerMeansNoJudgeCall() {
        AtomicInteger calls = new AtomicInteger();
        Map<String, String> pages = Map.of("https://b.example/y", PAGE_B);
        assertEquals("L", one("333.3", "https://b.example/y", pages, judge("x", calls, new ArrayList<>())).tier());
        assertEquals("L", one("2026-12-09", "https://b.example/y", pages, judge("x", calls, new ArrayList<>())).tier());
        assertEquals(0, calls.get());
    }

    @Test
    void aNegativeAnswerMatchesTheUnsignedNumberInText() {
        AtomicInteger calls = new AtomicInteger();
        BatchFact f = one("-8", "https://b.example/y", Map.of("https://b.example/y", PAGE_B), judge("Recycling fell 8% y/y.", calls, new ArrayList<>()));
        assertEquals(1, calls.get());
        assertEquals("F", f.tier());
    }

    @Test
    void aFailingJudgeLeavesAnswersLowConfidenceWithAReason() {
        BatchFinder broken = prompt -> {
            throw new BatchFinderException("judge timeout");
        };
        BatchFact f = one("321.2", "https://b.example/y", Map.of("https://b.example/y", PAGE_B), broken);
        assertEquals("L", f.tier());
        assertTrue(f.note().contains("页面核对未完成"), f.note());
    }

    @Test
    void aPageReadFailingOnceIsRetriedAndAFailureIsNotRemembered() {
        Map<String, Integer> reads = new HashMap<>();
        PageSource flaky = url -> {
            int n = reads.merge(url, 1, Integer::sum);
            if (url.contains("once") && n == 1) throw new RuntimeException("timeout");
            if (url.contains("down") && n <= 2) return null;
            return PAGE_B;
        };
        List<BatchQuestion> qs = List.of(new BatchQuestion("Q1", "题一"), new BatchQuestion("Q2", "题二"), new BatchQuestion("Q3", "题三"));
        String replies = reply("Q1", "321.2", "https://once.example/p") + reply("Q2", "321.2", "https://down.example/p").replace("问题 1", "问题 2")
                + reply("Q3", "321.2", "https://down.example/p").replace("问题 1", "问题 3");
        AtomicInteger calls = new AtomicInteger();
        List<BatchFact> facts = BatchResearchService.resolve(qs, p -> replies, JudgeFixtures.CUTOFF,
                new SearchCheck(flaky, judge("Central banks bought 321.2 tonnes in Q3", calls, new ArrayList<>())));
        assertEquals("F", facts.get(0).tier(), "a read that failed once is retried");
        assertEquals("L", facts.get(1).tier(), "a page down on both reads stays L");
        assertEquals("F", facts.get(2).tier(), "the failure was not cached, so the next question reads the page again");
        assertEquals(2, (int) reads.get("https://once.example/p"));
        assertEquals(3, (int) reads.get("https://down.example/p"));
    }

    @Test
    void manyCandidatesAreJudgedInSeveralCalls() {
        StringBuilder replies = new StringBuilder();
        List<BatchQuestion> qs = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            qs.add(new BatchQuestion("Q" + i, "题" + i));
            replies.append(reply("Q" + i, "321.2", "https://b.example/y").replace("问题 1｜", "问题 " + i + "｜"));
        }
        AtomicInteger calls = new AtomicInteger();
        List<BatchFact> facts = BatchResearchService.resolve(qs, p -> replies.toString(), JudgeFixtures.CUTOFF,
                new SearchCheck(Map.of("https://b.example/y", PAGE_B)::get, judge("Central banks bought 321.2 tonnes in Q3", calls, new ArrayList<>())));
        assertTrue(calls.get() >= 2, "calls: " + calls.get());
        assertTrue(facts.stream().allMatch(f -> "F".equals(f.tier())));
    }

    @Test
    void withoutACheckSearchAnswersStayLowConfidence() {
        List<BatchFact> facts = BatchResearchService.resolve(List.of(new BatchQuestion("Q1", "题")),
                p -> reply("Q1", "321.2", "https://b.example/y"), JudgeFixtures.CUTOFF, SearchCheck.none());
        assertEquals("L", facts.get(0).tier());
        assertFalse("官方原页面核对".equals(facts.get(0).method()));
    }
}
