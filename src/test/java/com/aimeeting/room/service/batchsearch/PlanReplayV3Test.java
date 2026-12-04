package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance on meetings 106 and 108 with Sonnet's real reply to the generic router prompt (v3): gold, Treasury and
 * now CFTC questions are computed and match values computed separately in Python (route-plan-test/expected_v3.py);
 * BLS questions of these past meetings go back to search because the API cannot tell what was published by then.
 */
class PlanReplayV3Test {

    private static Map<String, Double> expected() {
        JSONObject o = JSON.parseObject(BatchSearchFixtures.read("plan/expected-v3.json"));
        Map<String, Double> out = new HashMap<>();
        for (String k : o.keySet()) out.put(k, o.getDouble(k));
        return out;
    }

    private static Map<String, BatchFact> run(List<BatchQuestion> questions, ZonedDateTime cutoff) {
        BatchFinder agreeAll = prompt -> {
            StringBuilder sb = new StringBuilder("[");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?m)^\\[(\\d+)\\]").matcher(prompt);
            while (m.find()) {
                if (sb.length() > 1) sb.append(',');
                sb.append("{\"id\":\"").append(m.group(1)).append("\",\"verdict\":\"同意\",\"reason\":\"口径一致\"}");
            }
            return sb.append(']').toString();
        };
        PlanPath path = new PlanPath(p -> BatchSearchFixtures.read("plan/router-reply-v3.txt"), agreeAll, PlanFixtures.goldSource());
        List<BatchFact> facts = BatchResearchService.resolve(questions, p -> "", BatchSearchFixtures.stubOfficialSource(), cutoff,
                SearchCheck.none(), path);
        assertEquals(questions.size(), facts.size());
        return facts.stream().collect(Collectors.toMap(BatchFact::questionId, Function.identity()));
    }

    private static void check(List<BatchQuestion> questions, ZonedDateTime cutoff, Set<String> cftc, Set<String> bls) {
        Map<String, BatchFact> facts = run(questions, cutoff);
        Map<String, Double> want = expected();
        int computed = 0;
        for (BatchQuestion q : questions) {
            BatchFact f = facts.get(q.id());
            if (want.containsKey(q.id())) {
                assertEquals("程序取数计算", f.method(), q.id() + ": " + f.note());
                assertEquals(want.get(q.id()), f.officialValue(), 1e-6 * Math.max(1, Math.abs(want.get(q.id()))), q.id());
                computed++;
            } else {
                assertFalse("程序取数计算".equals(f.method()), q.id());
            }
        }
        assertTrue(want.keySet().containsAll(cftc), "every CFTC question is expected to be computed");
        for (String id : cftc) assertTrue(facts.get(id).note().contains("CFTC"), id + ": " + facts.get(id).note());
        for (String id : bls) {
            assertFalse("程序取数计算".equals(facts.get(id).method()), id);
            assertTrue(facts.get(id).note().contains("实时"), id + ": " + facts.get(id).note());
        }
        assertTrue(computed > 0);
    }

    @Test
    void meeting106() {
        check(PlanFixtures.questions106(), PlanFixtures.CUTOFF_106,
                Set.of("623", "638", "681", "692", "693", "698", "699", "706", "707"), Set.of("631", "632", "640"));
    }

    @Test
    void meeting108() {
        check(PlanFixtures.questions108(), PlanFixtures.CUTOFF_108,
                Set.of("724", "780", "781", "787", "793"), Set.of("730", "731", "737", "744", "795"));
    }

    @Test
    void theRouterPromptCarriesNoExamplesTakenFromTestQuestions() {
        String prompt = PlanPrompts.router(PlanFixtures.questions106().subList(0, 1), PlanFixtures.CUTOFF_106);
        assertTrue(prompt.contains("\"dataset\":\"disaggregated\"|\"tff\"|\"legacy\""), "generic CFTC entry missing");
        for (String leaked : new String[]{"cftc_gold", "常用序列", "例如美元指数", "例如历史百分位", "CFTC 周度数据代替", "盈亏平衡通胀率 ="}) {
            assertFalse(prompt.contains(leaked), "example-derived text left in router prompt: " + leaked);
        }
    }
}
