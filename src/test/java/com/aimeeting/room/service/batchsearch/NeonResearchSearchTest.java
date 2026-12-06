package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.MeetingCallLogService;
import com.aimeeting.room.service.NeonResearchSearch;
import com.aimeeting.room.service.SourceDocumentFetcher;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** A meeting's research questions go to Neon in one batch call, come back in order, and an outage is never a gap. */
class NeonResearchSearchTest {

    private static final Pattern BLOCK = Pattern.compile("【问题 \\d+｜编号 ([^】]+)】\\n([^\\n]+)");
    private static final NeonResearchSearch.Settings SETTINGS = new NeonResearchSearch.Settings(
            "neon", "agy", "/nonexistent/agy", "gemini-4-neon-xhigh", Duration.ofMinutes(60), "", Duration.ZERO);

    private final MeetingCallLogService callLog = mock(MeetingCallLogService.class);

    /** Answers each question block of a batch prompt: a question containing a key gets "value|unit|period", others 查不到. */
    static String reply(String prompt, Map<String, String> answers) {
        StringBuilder sb = new StringBuilder();
        Matcher m = BLOCK.matcher(prompt);
        int n = 1;
        while (m.find()) {
            String answer = null;
            for (Map.Entry<String, String> e : answers.entrySet()) {
                if (m.group(2).contains(e.getKey())) answer = e.getValue();
            }
            sb.append("【问题 ").append(n++).append("｜编号 ").append(m.group(1)).append("】\n");
            if (answer == null) {
                sb.append("数值：查不到，没有找到符合口径的来源\n\n");
                continue;
            }
            String[] parts = answer.split("\\|");
            sb.append("数值：").append(parts[0]).append('\n')
                    .append("单位：").append(parts[1]).append('\n')
                    .append("数据对应的时期：").append(parts[2]).append('\n')
                    .append("来源网址：https://example.org/").append(m.group(1)).append('\n')
                    .append("来源发布日期：2026-11-30\n")
                    .append("原文引用：").append(parts[0]).append(parts[1]).append("\n\n");
        }
        return sb.toString();
    }

    @Test
    void allQuestionsGoToOneCallAndComeBackInOrder() {
        List<String> prompts = new ArrayList<>();
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS, prompt -> {
            prompts.add(prompt);
            return reply(prompt, Map.of("营收", "100|亿元|2025年"));
        }, url -> null, callLog);

        List<BatchFact> facts = search.resolve(List.of("2025年营收是多少？", "最新订单规模是多少？"), "2026-12-05", null);

        assertEquals(1, prompts.size(), "one call for the whole batch");
        assertTrue(prompts.get(0).contains("2025年营收是多少？") && prompts.get(0).contains("最新订单规模是多少？"), prompts.get(0));
        // The card's as-of day is included, as in the reviewed path ("截至日当天或之前").
        assertTrue(prompts.get(0).contains("北京时间 2026-12-06 00:00"), prompts.get(0));
        assertEquals(2, facts.size());
        assertEquals("L", facts.get(0).tier());
        assertEquals("100", facts.get(0).value());
        assertEquals("亿元", facts.get(0).unit());
        assertEquals("2025年", facts.get(0).period());
        assertEquals("仅搜索", facts.get(0).method());
        assertEquals("G", facts.get(1).tier());
    }

    @Test
    void anOutageIsAskedAgainOnceAndThenReported() {
        int[] attempts = {0};
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS, prompt -> {
            attempts[0]++;
            throw new BatchFinderException("agy timed out after 3600s");
        }, url -> null, callLog);

        NeonResearchSearch.Unavailable outage = assertThrows(NeonResearchSearch.Unavailable.class,
                () -> search.resolve(List.of("2025年营收是多少？"), "2026-12-05", null));

        assertEquals(2, attempts[0]);
        assertTrue(outage.getMessage().contains("agy timed out after 3600s"), outage.getMessage());
        verify(callLog, times(2)).record(eq("agy"), eq("agy:gemini-4-neon-xhigh"), anyLong(), eq("error"),
                isNull(), isNull(), isNull(), anyInt(), isNull());
    }

    @Test
    void aSingleOutageIsAskedAgainAndTheSecondReplyIsUsed() {
        int[] attempts = {0};
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS, prompt -> {
            if (attempts[0]++ == 0) throw new BatchFinderException("agy exited with 1");
            return reply(prompt, Map.of("营收", "100|亿元|2025年"));
        }, url -> null, callLog);

        List<BatchFact> facts = search.resolve(List.of("2025年营收是多少？"), "2026-12-05", null);

        assertEquals(2, attempts[0]);
        assertEquals("L", facts.get(0).tier());
        verify(callLog).record(eq("agy"), eq("agy:gemini-4-neon-xhigh"), anyLong(), eq("ok"),
                isNull(), isNull(), isNull(), anyInt(), anyInt());
    }

    @Test
    void aJudgeChecksFoundAnswersAgainstTheirPages() {
        List<JSONObject> items = JudgeFixtures.items();
        List<String> pagePrompts = new ArrayList<>();
        List<String> sourcePrompts = new ArrayList<>();
        // The finder answers each block with the saved item at the same position.
        BatchFinder finder = prompt -> {
            StringBuilder sb = new StringBuilder();
            Matcher m = BLOCK.matcher(prompt);
            int n = 0;
            while (m.find()) {
                JSONObject o = items.get(n++);
                sb.append("【问题 ").append(n).append("｜编号 ").append(m.group(1)).append("】\n")
                        .append("数值：").append(o.getString("value")).append('\n')
                        .append("单位：").append(o.getString("unit")).append('\n')
                        .append("数据对应的时期：").append(o.getString("period")).append('\n')
                        .append("来源网址：").append(o.getString("source")).append('\n')
                        .append("来源发布日期：\n")
                        .append("原文引用：").append(o.getString("quote")).append("\n\n");
            }
            return sb.toString();
        };
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS, finder, JudgeFixtures.pages(), callLog);
        List<String> questions = JudgeFixtures.questions().stream().map(BatchQuestion::text).collect(Collectors.toList());
        // The search numbers the questions Q1, Q2 …; the saved verdicts are keyed by the dataset's own ids.
        BatchFinder saved = JudgeFixtures.judge(new HashSet<>(), pagePrompts, sourcePrompts);
        BatchFinder judge = prompt -> {
            String asSaved = prompt;
            for (int i = items.size(); i >= 1; i--) {
                asSaved = asSaved.replace("[Q" + i + "]", "[" + items.get(i - 1).getString("key") + "]");
            }
            String reply = saved.run(asSaved);
            for (int i = 1; i <= items.size(); i++) {
                reply = reply.replace("\"" + items.get(i - 1).getString("key") + "\"", "\"Q" + i + "\"");
            }
            return reply;
        };

        List<BatchFact> facts = search.resolve(questions, "2026-12-02", judge);

        assertEquals(questions.size(), facts.size());
        assertFalse(pagePrompts.isEmpty(), "found answers are shown to the judge with their page text");
        assertTrue(facts.stream().anyMatch(f -> "F".equals(f.tier()) && "官方原页面核对".equals(f.method())),
                facts.toString());
    }

    @Test
    void withoutAJudgeNothingFoundBecomesVerified() {
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS,
                prompt -> reply(prompt, Map.of("营收", "100|亿元|2025年")), url -> "2025年营收100亿元", callLog);

        List<BatchFact> facts = search.resolve(List.of("2025年营收是多少？"), "2026-12-05", null);

        assertEquals("L", facts.get(0).tier());
    }

    private static final Pattern ITEM = Pattern.compile("\\[(Q\\d+)\\] ([^\\n]+)");

    /** A router stub: a question containing the keyword gets a plan for the own series' close on 2026-12-04. */
    static String planFor(String prompt, String keyword) {
        StringBuilder sb = new StringBuilder("[");
        Matcher m = ITEM.matcher(prompt);
        while (m.find()) {
            if (sb.length() > 1) sb.append(',');
            if (m.group(2).contains(keyword)) {
                sb.append("{\"id\":\"").append(m.group(1)).append("\",\"route\":\"data\",\"inputs\":{\"a\":{\"src\":\"series\",")
                        .append("\"op\":\"close\",\"date\":\"2026-12-04\"}},\"formula\":\"a\",\"unit\":\"港元\"}");
            } else {
                sb.append("{\"id\":\"").append(m.group(1)).append("\",\"route\":\"search\",\"reason\":\"目录里没有\"}");
            }
        }
        return sb.append(']').toString();
    }

    /** A reviewer stub agreeing with every executed recipe it is shown. */
    static String agreeAll(String prompt) {
        StringBuilder sb = new StringBuilder("[");
        Matcher m = ITEM.matcher(prompt);
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        while (m.find()) seen.add(m.group(1));
        for (String id : seen) {
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"id\":\"").append(id).append("\",\"verdict\":\"同意\",\"reason\":\"口径一致\"}");
        }
        return sb.append(']').toString();
    }

    static DailySeries alibabaCloses() {
        return new DailySeries(List.of("2026-12-03", "2026-12-04"), Map.of("close", List.of(86.2, 83.75)),
                "09988日线（测试）", Map.of(), BarFinality.market("hk"));
    }

    @Test
    void aPlannedQuestionIsComputedByTheProgramAndOnlyTheRestIsSearched() {
        List<String> searchPrompts = new ArrayList<>();
        List<String> routerPrompts = new ArrayList<>();
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS, prompt -> {
            searchPrompts.add(prompt);
            return reply(prompt, Map.of("阿里云", "34|%|2026年三季度"));
        }, url -> null, BatchSearchFixtures.stubOfficialSource(), null, callLog);
        NeonResearchSearch.Plan plan = new NeonResearchSearch.Plan(prompt -> {
            routerPrompts.add(prompt);
            return planFor(prompt, "收盘价");
        }, NeonResearchSearchTest::agreeAll, NeonResearchSearchTest::alibabaCloses);

        List<BatchFact> facts = search.resolve(List.of("09988 在 2026-12-04 的收盘价是多少港元？", "阿里云最新季度收入增速是多少？"),
                "2026-12-05", null, plan);

        assertEquals("F", facts.get(0).tier(), facts.toString());
        assertEquals("程序取数计算", facts.get(0).method());
        assertEquals(83.75, facts.get(0).officialValue(), 1e-9);
        assertEquals("L", facts.get(1).tier(), facts.toString());
        assertEquals(1, searchPrompts.size());
        assertFalse(searchPrompts.get(0).contains("收盘价是多少港元"), "a computed question is not searched");
        assertTrue(searchPrompts.get(0).contains("阿里云最新季度收入增速"));
        assertTrue(routerPrompts.get(0).contains("09988日线（测试）"), "the router is told the meeting's own series");
    }

    // A card made during the day has today as its as-of day; the end of that day lies in the future, where a quote's
    // running bar would already count as final. The cutoff is never later than now.
    @Test
    void aCutoffLaterThanNowIsCappedAtNow() {
        List<String> prompts = new ArrayList<>();
        java.time.Clock tenAm = java.time.Clock.fixed(java.time.ZonedDateTime.of(2026, 12, 5, 10, 0, 0, 0,
                java.time.ZoneId.of("Asia/Shanghai")).toInstant(), java.time.ZoneId.of("Asia/Shanghai"));
        NeonResearchSearch search = new NeonResearchSearch(SETTINGS, prompt -> {
            prompts.add(prompt);
            return reply(prompt, Map.of());
        }, url -> null, BatchSearchFixtures.stubOfficialSource(), null, tenAm, callLog);

        search.resolve(List.of("2025年营收是多少？"), "2026-12-05", null);

        assertTrue(prompts.get(0).contains("北京时间 2026-12-05 10:00"), prompts.get(0));
    }

    // The proxy finder reads the Neon entry of the model registry (its proxy address and key) at each call.
    @Test
    void theProxyFinderAsksTheRegistrysNeonEntryOneQuestionPerCall() throws Exception {
        List<String> bodies = java.util.Collections.synchronizedList(new ArrayList<>());
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            bodies.add(body);
            String prompt = com.alibaba.fastjson.JSON.parseObject(body).getJSONArray("contents").getJSONObject(0)
                    .getJSONArray("parts").getJSONObject(0).getString("text");
            String text = reply(prompt, Map.of("营收", "100|亿元|2025年"));
            byte[] out = ("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":"
                    + com.alibaba.fastjson.JSON.toJSONString(text) + "}]}}]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (java.io.OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        try {
            com.aimeeting.room.config.ModelRegistryStore registry = mock(com.aimeeting.room.config.ModelRegistryStore.class);
            NeonResearchSearch.Settings proxy = new NeonResearchSearch.Settings("neon", "proxy", "/nonexistent/agy",
                    "gemini-4-neon-xhigh", Duration.ofMinutes(60), "", Duration.ZERO)
                    .withProxy("gemini-4-neon-xhigh", 4, Duration.ofSeconds(30));
            NeonResearchSearch search = new NeonResearchSearch(proxy, mock(SourceDocumentFetcher.class), callLog, registry);
            assertTrue(search.configurationProblem().contains("gemini-4-neon-xhigh"), search.configurationProblem());

            com.aimeeting.room.config.ModelEntry entry = new com.aimeeting.room.config.ModelEntry();
            entry.setModelId("gemini-4-neon-xhigh");
            entry.setApiUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
            entry.setApiKey("test-key");
            org.mockito.Mockito.when(registry.getByModelId("gemini-4-neon-xhigh")).thenReturn(entry);
            assertNull(search.configurationProblem());

            List<BatchFact> facts = search.resolve(List.of("2025年营收是多少？", "最新订单规模是多少？"), "2026-12-05", null);

            assertEquals(2, bodies.size(), "one call per question");
            assertEquals("L", facts.get(0).tier());
            assertEquals("100", facts.get(0).value());
            assertEquals("G", facts.get(1).tier());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theSettingsSayWhetherAMeetingCanUseIt() {
        SourceDocumentFetcher fetcher = mock(SourceDocumentFetcher.class);
        NeonResearchSearch missing = new NeonResearchSearch("neon", "agy", "/nonexistent/agy", "gemini-4-neon-xhigh",
                60, "claude-sonnet-5-5", 60, fetcher, callLog);
        assertTrue(missing.enabled());
        assertTrue(missing.configurationProblem().contains("/nonexistent/agy"), missing.configurationProblem());

        NeonResearchSearch present = new NeonResearchSearch("neon", "agy", "/bin/sh", "gemini-4-neon-xhigh",
                60, "claude-sonnet-5-5", 60, fetcher, callLog);
        assertNull(present.configurationProblem());
        assertEquals("claude-sonnet-5-5", present.judgeModel());
        assertEquals("claude-sonnet-5-5", present.routerModel(), "the plan router defaults to Sonnet");
        assertEquals("gemini-4-neon-xhigh", present.reviewerModel(), "the plan reviewer is another vendor's model");

        NeonResearchSearch proxy = new NeonResearchSearch("neon", "proxy", "/bin/sh", "gemini-4-neon-xhigh",
                60, "claude-sonnet-5-5", 60, fetcher, callLog);
        assertTrue(proxy.configurationProblem().contains("代理"), proxy.configurationProblem());

        NeonResearchSearch off = new NeonResearchSearch("reviewed", "agy", "/nonexistent/agy", "gemini-4-neon-xhigh",
                60, "claude-sonnet-5-5", 60, fetcher, callLog);
        assertFalse(off.enabled());
    }
}
