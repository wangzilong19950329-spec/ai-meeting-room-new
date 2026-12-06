package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The proxy finder asks Neon one question per call through the local proxy (generateContent with Google search), as
 * the 2026-12-05 replay of meeting 108 did, and gives the batch reply back in one piece.
 */
class ProxyBatchFinderTest {

    private static final List<BatchQuestion> QUESTIONS = List.of(
            new BatchQuestion("Q1", "2025年营收是多少？"),
            new BatchQuestion("Q2", "最新订单规模是多少？"),
            new BatchQuestion("Q3", "海外关税影响多大？"));

    private static String batchPrompt() {
        return BatchSearchPrompt.build(QUESTIONS, "北京时间 2026-12-06 00:00");
    }

    /** Answers a single-question prompt with its own block, value = the question's id number. */
    private static String answer(String prompt) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("【问题 (\\d+)｜编号 (Q\\d+)】").matcher(prompt);
        assertTrue(m.find(), prompt);
        return "【问题 " + m.group(1) + "｜编号 " + m.group(2) + "】\n数值：" + m.group(2).substring(1) + "\n单位：个\n";
    }

    @Test
    void eachQuestionIsAskedOnItsOwnAndTheRepliesAreJoined() {
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        ProxyBatchFinder finder = new ProxyBatchFinder(prompt -> {
            prompts.add(prompt);
            return answer(prompt);
        }, 4);

        String reply = finder.run(batchPrompt());

        assertEquals(3, prompts.size());
        for (String p : prompts) {
            // The format rules themselves mention "【问题 n｜编号 id】", so only numbered blocks are counted.
            int blocks = p.split("【问题 \\d+｜编号 ", -1).length - 1;
            assertEquals(1, blocks, "one question per call: " + p);
            assertTrue(p.contains("时间红线") && p.contains("请严格按以下格式"), "the batch's rules travel with each question");
        }
        Map<String, BatchAnswer> answers = BatchSearchReplyParser.parse(reply);
        assertEquals("1", answers.get("Q1").value());
        assertEquals("2", answers.get("Q2").value());
        assertEquals("3", answers.get("Q3").value());
    }

    @Test
    void aFailingQuestionIsAskedOnceMoreAndASecondFailureFailsTheBatch() {
        Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        ProxyBatchFinder flaky = new ProxyBatchFinder(prompt -> {
            String id = prompt.contains("编号 Q2") ? "Q2" : "other";
            if (calls.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet() == 1 && "Q2".equals(id)) {
                throw new BatchFinderException("proxy HTTP 503");
            }
            return answer(prompt);
        }, 2);
        Map<String, BatchAnswer> answers = BatchSearchReplyParser.parse(flaky.run(batchPrompt()));
        assertEquals("2", answers.get("Q2").value());
        assertEquals(2, calls.get("Q2").get());

        ProxyBatchFinder down = new ProxyBatchFinder(prompt -> {
            if (prompt.contains("编号 Q3")) throw new BatchFinderException("proxy HTTP 429");
            return answer(prompt);
        }, 2);
        BatchFinderException failure = assertThrows(BatchFinderException.class, () -> down.run(batchPrompt()));
        assertTrue(failure.getMessage().contains("429"), failure.getMessage());
    }

    @Test
    void theProxyCallSendsGoogleSearchWithTheKeyAndReadsOnlyTheAnswerText() throws Exception {
        Map<String, String> seen = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seen.put("path", exchange.getRequestURI().getPath());
            seen.put("key", String.valueOf(exchange.getRequestHeaders().getFirst("x-goog-api-key")));
            seen.put("body", new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = ("{\"candidates\":[{\"content\":{\"parts\":["
                    + "{\"text\":\"先想一想\",\"thought\":true},{\"text\":\"【问题 1｜编号 Q1】\\n数值：100\"}]}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
            ProxyGenerateContent call = new ProxyGenerateContent(base, "gemini-4-neon-xhigh", "test-key", Duration.ofSeconds(10));

            String text = call.generate("问一题");

            assertEquals("/v1beta/models/gemini-4-neon-xhigh:generateContent", seen.get("path"));
            assertEquals("test-key", seen.get("key"));
            JSONObject body = JSON.parseObject(seen.get("body"));
            assertTrue(body.getJSONArray("tools").getJSONObject(0).containsKey("googleSearch"), seen.get("body"));
            assertEquals("问一题", body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
                    .getJSONObject(0).getString("text"));
            assertEquals("【问题 1｜编号 Q1】\n数值：100", text);
            assertFalse(text.contains("先想一想"), "thinking is not part of the answer");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aProxyErrorIsAFinderFailureWithoutTheKey() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] out = "{\"error\":{\"code\":\"model_cooldown\",\"message\":\"cooling down\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
            ProxyGenerateContent call = new ProxyGenerateContent(base, "gemini-4-neon-xhigh", "secret-key", Duration.ofSeconds(10));

            BatchFinderException failure = assertThrows(BatchFinderException.class, () -> call.generate("问一题"));

            assertTrue(failure.getMessage().contains("429") && failure.getMessage().contains("cooling down"), failure.getMessage());
            assertFalse(failure.getMessage().contains("secret-key"));
        } finally {
            server.stop(0);
        }
    }
}
