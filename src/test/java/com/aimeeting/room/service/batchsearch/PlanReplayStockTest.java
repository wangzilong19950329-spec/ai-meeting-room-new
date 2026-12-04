package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance on the Alibaba meetings 105 and 103 with Sonnet's real reply to router prompt v4: questions on the
 * meeting's own daily series (volume ratios, the 60-day low, the 120-day mean) and on another quote (the Hang Seng
 * Tech index) are computed and match values computed separately in Python (route-plan-test/expected_stock.py).
 */
class PlanReplayStockTest {

    private static BatchFinder agreeAll() {
        return prompt -> {
            StringBuilder sb = new StringBuilder("[");
            Matcher m = Pattern.compile("(?m)^\\[(\\d+)\\]").matcher(prompt);
            while (m.find()) {
                if (sb.length() > 1) sb.append(',');
                sb.append("{\"id\":\"").append(m.group(1)).append("\",\"verdict\":\"同意\",\"reason\":\"口径一致\"}");
            }
            return sb.append(']').toString();
        };
    }

    private static Map<String, BatchFact> run(String meeting, List<String> routerPrompts) {
        List<BatchQuestion> questions = StockFixtures.questions(meeting);
        BatchFinder router = p -> {
            routerPrompts.add(p);
            return BatchSearchFixtures.read("plan/router-reply-v4-stock.txt");
        };
        PlanPath path = new PlanPath(router, agreeAll(), StockFixtures.alibabaSource(), StockFixtures.quotes(), java.time.Clock.systemUTC());
        List<BatchFact> facts = BatchResearchService.resolve(questions, p -> "", BatchSearchFixtures.stubOfficialSource(),
                StockFixtures.CUTOFF, SearchCheck.none(), path);
        assertEquals(questions.size(), facts.size());
        return facts.stream().collect(Collectors.toMap(BatchFact::questionId, Function.identity()));
    }

    private static void check(String meeting, List<String> mustCompute) {
        Map<String, BatchFact> facts = run(meeting, new ArrayList<>());
        Map<String, Double> want = StockFixtures.expected();
        for (String id : mustCompute) assertTrue(want.containsKey(id), id);
        for (BatchFact f : facts.values()) {
            if (want.containsKey(f.questionId())) {
                assertEquals("程序取数计算", f.method(), f.questionId() + ": " + f.note());
                double w = want.get(f.questionId());
                assertEquals(w, f.officialValue(), 1e-6 * Math.max(1, Math.abs(w)), f.questionId());
            } else {
                assertFalse("程序取数计算".equals(f.method()), f.questionId());
            }
        }
    }

    @Test
    void meeting105() {
        check("105", List.of("526", "596", "597", "582", "598"));
        BatchFact low = run("105", new ArrayList<>()).get("597");
        assertTrue(low.note().contains("阿里巴巴（港股 09988）") && low.note().contains("不复权"), low.note());
        BatchFact index = run("105", new ArrayList<>()).get("582");
        assertTrue(index.note().contains("HSTECH"), index.note());
    }

    @Test
    void meeting103() {
        check("103", List.of("396", "483", "492", "494", "502"));
        // the Treasury value of 2026-11-30 is quoted at 15:30 New York time, after this cutoff: back to search
        for (String id : new String[]{"369", "425"}) {
            BatchFact f = run("103", new ArrayList<>()).get(id);
            assertFalse("程序取数计算".equals(f.method()), id);
            assertTrue(f.note().contains("截止"), id + ": " + f.note());
        }
    }

    @Test
    void theRouterIsToldWhichSeriesThisMeetingHas() {
        List<String> prompts = new ArrayList<>();
        run("105", prompts);
        String p = prompts.get(0);
        assertTrue(p.contains("阿里巴巴（港股 09988）日线（腾讯证券，不复权），2021-01-04 起每个交易日一根"), "series description missing");
        assertTrue(p.contains("volume（成交量，单位股）"));
        assertTrue(p.contains("\"src\":\"quote\""));
        assertFalse(p.contains("{SERIES}"));
    }

    @Test
    void otherQuotesRefuseVolumeAndUnknownMarketsAndUnsettledBars() {
        ZonedDateTime before = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 16, 0), StockFixtures.HONG_KONG);
        PlanExecutor at = new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), StockFixtures.alibabaSource(), StockFixtures.quotes(),
                StockFixtures.CUTOFF, java.time.Clock.systemUTC());
        PlanExecutor early = new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), StockFixtures.alibabaSource(), StockFixtures.quotes(),
                before, java.time.Clock.systemUTC());
        String[] bad = {
                "{\"src\":\"quote\",\"market\":\"hk\",\"code\":\"HSTECH\",\"op\":\"close\",\"field\":\"volume\",\"date\":\"2026-11-28\"}",
                "{\"src\":\"quote\",\"market\":\"us\",\"code\":\"BABA\",\"op\":\"close\",\"date\":\"2026-11-27\"}",
                "{\"src\":\"series\",\"op\":\"close\",\"field\":\"amount\",\"date\":\"2026-11-27\"}",
        };
        for (String b : bad) {
            FetchPlan p = PlanFixtures.plan("{\"id\":\"x\",\"route\":\"data\",\"inputs\":{\"a\":" + b + "},\"formula\":\"a\",\"unit\":\"\"}", "x");
            assertThrows(PlanException.class, () -> at.execute(p), b);
        }
        FetchPlan close30 = PlanFixtures.plan("{\"id\":\"y\",\"route\":\"data\",\"inputs\":{\"a\":{\"src\":\"series\",\"op\":\"close\",\"date\":\"2026-11-30\"}},"
                + "\"formula\":\"a\",\"unit\":\"港元\"}", "y");
        assertEquals(StockFixtures.alibaba().close("2026-11-30"), at.execute(close30).value(), 1e-9);
        assertThrows(PlanException.class, () -> early.execute(close30));
    }
}
