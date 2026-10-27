package com.aimeeting.room.service.ai;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dto.ChatResult;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GenericAiClientStrictTest {
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void builtInSearchModelIsRejectedBeforeSearchOrFallback() {
        GenericAiClient client = new GenericAiClient();
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        ReflectionTestUtils.setField(client, "registry", registry);
        ModelEntry entry = new ModelEntry();
        entry.setEnabled(true);
        entry.setModelId("deepseek-v4-pro");
        entry.setApiFormat("claude");
        entry.setApiUrl("https://example.test/anthropic/v1/messages");
        when(registry.getByModelId("selected")).thenReturn(entry);

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", 300);

        assertNull(result.content);
        assertEquals("unseparable_builtin_search", result.modelStatus);
    }

    /**
     * deepseek-v4-pro counts its reasoning in max_tokens: a long think used all 4096 and returned no text. The
     * fuse is far above the longest think seen (20.9k) and still bounds what a runaway think can be billed.
     */
    @Test
    void uncappedStrictCallLeavesAReasoningModelRoomToAnswerUnderAFuse() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests));

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        assertEquals("答案", result.content);
        assertEquals(49_152, requests.get(0).getIntValue("max_tokens"));
    }

    @Test
    void anOrdinaryCallKeepsItsDefaultCap() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests));

        client.chatWithEvidence("selected", "system", "prompt", null);

        assertEquals(4096, requests.get(0).getIntValue("max_tokens"));
    }

    /** DeepSeek sends a newline every 60 s while it thinks, so silence, not length, is what marks a hang. */
    @Test
    void keepAlivesKeepAThinkingModelAlive() throws Exception {
        GenericAiClient client = client(keepAliveServer(8, 100, true));
        shortLimits(client, 300, 5_000);

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        assertEquals("答案", result.content);
    }

    @Test
    void aSilentModelFailsAsAnIdleTimeout() throws Exception {
        GenericAiClient client = client(keepAliveServer(0, 1_000, true));
        shortLimits(client, 200, 5_000);

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertNull(result.content);
        assertEquals("timeout_idle", result.modelStatus);
    }

    @Test
    void aModelStillThinkingAtTheCeilingFailsAsTooSlow() throws Exception {
        GenericAiClient client = client(keepAliveServer(30, 100, false));
        shortLimits(client, 300, 1_000);

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertNull(result.content);
        assertEquals("timeout_ceiling", result.modelStatus);
    }

    @Test
    void anHttpErrorKeepsItsStatus() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        GenericAiClient client = client("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertEquals("http_503", result.modelStatus);
    }

    private static void shortLimits(GenericAiClient client, long idleMs, long ceilingMs) {
        ReflectionTestUtils.setField(client, "reasoningHttpClient", new okhttp3.OkHttpClient.Builder()
                .readTimeout(idleMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .callTimeout(ceilingMs, java.util.concurrent.TimeUnit.MILLISECONDS).build());
    }

    /**
     * Sends the headers at once, then a newline every intervalMs for the given number of beats, like DeepSeek
     * while it thinks; then the answer, unless the model is still thinking.
     */
    private String keepAliveServer(int beats, long intervalMs, boolean answers) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try (var output = exchange.getResponseBody()) {
                if (beats == 0) Thread.sleep(intervalMs);
                exchange.sendResponseHeaders(200, 0);
                for (int beat = 0; beat < beats; beat++) {
                    Thread.sleep(intervalMs);
                    output.write('\n');
                    output.flush();
                }
                if (answers) {
                    output.write(("{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\","
                            + "\"content\":\"答案\"}}]}").getBytes(StandardCharsets.UTF_8));
                }
            } catch (InterruptedException | java.io.IOException stopped) {
                // The client gave up; nothing more to send.
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    @Test
    void aCallerCapIsStillSent() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests));

        client.chatWithEvidenceStrict("selected", "system", "prompt", 300);

        assertEquals(300, requests.get(0).getIntValue("max_tokens"));
    }

    /**
     * Meeting 100's answers thought 107–144 s and one passed 300 s while DeepSeek still sent keep-alives every
     * 60 s: 150 s of silence is a hang (luna's longest silent think was 75 s), 15 minutes is the ceiling.
     */
    @Test
    void aStrictCallWaitsForALongThink() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests, 600));
        ReflectionTestUtils.setField(client, "httpClient", new okhttp3.OkHttpClient.Builder()
                .callTimeout(200, java.util.concurrent.TimeUnit.MILLISECONDS).build());

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        okhttp3.OkHttpClient strict = (okhttp3.OkHttpClient) ReflectionTestUtils.getField(client, "reasoningHttpClient");
        assertEquals(150_000, strict.readTimeoutMillis());
        assertEquals(900_000, strict.callTimeoutMillis());
    }

    private String reasoningServer(List<JSONObject> requests) throws Exception {
        return reasoningServer(requests, 0);
    }

    /**
     * Replies like the real API to a 5,000-token think: a cap below that is spent on reasoning and comes back as
     * finish_reason "length" with empty content.
     */
    private String reasoningServer(List<JSONObject> requests, long thinkMs) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JSONObject request = JSON.parseObject(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            requests.add(request);
            try {
                Thread.sleep(thinkMs);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            boolean capped = request.containsKey("max_tokens") && request.getIntValue("max_tokens") < 5_000;
            String body = "{\"choices\":[{\"finish_reason\":\"" + (capped ? "length" : "stop")
                    + "\",\"message\":{\"role\":\"assistant\",\"reasoning_content\":\"想…\",\"content\":\""
                    + (capped ? "" : "答案") + "\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":"
                    + (capped ? request.getIntValue("max_tokens") : 5000) + "}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    private GenericAiClient client(String url) {
        GenericAiClient client = new GenericAiClient();
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        ReflectionTestUtils.setField(client, "registry", registry);
        ModelEntry entry = new ModelEntry();
        entry.setEnabled(true);
        entry.setModelId("deepseek-v4-pro");
        entry.setApiFormat("openai");
        entry.setApiUrl(url);
        entry.setApiKey("test-key");
        when(registry.getByModelId("selected")).thenReturn(entry);
        return client;
    }
}
