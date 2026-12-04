package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance: on the 96 answers of the 2026-12-04 experiment, an answer becomes F through its page only when the
 * number is on the page, the judge says the page states it for this question and copies a sentence that really is on
 * the page, and the site counts as an official source.
 */
class PageJudgeReplayTest {

    private static final String UPGRADED = "官方原页面核对";

    private static Map<String, BatchFact> run(Set<String> notOfficial, List<String> pagePrompts, List<String> sourcePrompts) {
        SearchCheck check = new SearchCheck(JudgeFixtures.pages(), JudgeFixtures.judge(notOfficial, pagePrompts, sourcePrompts));
        List<BatchFact> facts = BatchResearchService.resolve(JudgeFixtures.questions(), prompt -> JudgeFixtures.searchReply(),
                JudgeFixtures.CUTOFF, check);
        assertEquals(96, facts.size());
        return facts.stream().collect(Collectors.toMap(BatchFact::questionId, Function.identity()));
    }

    @Test
    void alteredAndUnsupportedNumbersNeverPassAndSupportedOnesMostlyDo() {
        Map<String, BatchFact> facts = run(Set.of(), new ArrayList<>(), new ArrayList<>());
        Map<String, Boolean> truth = JudgeFixtures.truth();
        int altered = 0, supported = 0, unsupported = 0;
        Set<String> missedSupported = new TreeSet<>();
        for (JSONObject o : JudgeFixtures.items()) {
            String key = o.getString("key");
            Boolean t = truth.get(key);
            if (t == null) continue;
            boolean f = UPGRADED.equals(facts.get(key).method());
            if (f) assertEquals("F", facts.get(key).tier(), key);
            else assertEquals("L", facts.get(key).tier(), key);
            if ("altered".equals(o.getString("variant"))) {
                if (f) altered++;
            } else if (t) {
                if (f) supported++;
                else missedSupported.add(o.getString("case"));
            } else if (f) {
                unsupported++;
            }
        }
        assertEquals(0, altered, "altered numbers upgraded");
        assertEquals(0, unsupported, "unsupported real numbers upgraded");
        assertEquals(32, supported);
        assertEquals(Set.of("106-625-C1", "108-732", "108-762"), missedSupported);
    }

    @Test
    void theJudgeSeesExactlyTheAnswersWhoseNumberIsOnTheirPage() {
        List<String> pagePrompts = new ArrayList<>();
        List<String> sourcePrompts = new ArrayList<>();
        run(Set.of(), pagePrompts, sourcePrompts);
        Set<String> judged = new HashSet<>();
        for (String p : pagePrompts) judged.addAll(JudgeFixtures.ids(p));
        assertEquals(JudgeFixtures.verdicts().keySet(), judged);
        assertTrue(pagePrompts.size() >= 7, "judge calls should be chunked: " + pagePrompts.size());
        // only answers the page judge supported are asked about their source
        Set<String> asked = new HashSet<>();
        for (String p : sourcePrompts) asked.addAll(JudgeFixtures.ids(p));
        assertEquals(32 + 0, asked.stream().filter(k -> Boolean.TRUE.equals(JudgeFixtures.truth().get(k))).count());
        assertTrue(asked.stream().noneMatch(k -> Boolean.FALSE.equals(JudgeFixtures.truth().get(k))));
    }

    @Test
    void anUpgradedFactCarriesThePageSentence() {
        Map<String, BatchFact> facts = run(Set.of(), new ArrayList<>(), new ArrayList<>());
        JSONObject verdicts = JudgeFixtures.verdicts();
        for (BatchFact f : facts.values()) {
            if (!UPGRADED.equals(f.method())) continue;
            String evidence = verdicts.getJSONObject(f.questionId()).getString("evidence");
            assertTrue(f.note().contains(evidence.trim()), f.questionId() + ": " + f.note());
        }
    }

    @Test
    void aSiteJudgedNotOfficialStaysLowConfidence() {
        String key = JudgeFixtures.items().stream()
                .filter(o -> "108-721".equals(o.getString("case")) && "real".equals(o.getString("variant")))
                .findFirst().orElseThrow().getString("key");
        assertEquals(UPGRADED, run(Set.of(), new ArrayList<>(), new ArrayList<>()).get(key).method());
        BatchFact f = run(Set.of(key), new ArrayList<>(), new ArrayList<>()).get(key);
        assertEquals("L", f.tier());
        assertTrue(f.note().contains("不算官方来源"), f.note());
    }
}
