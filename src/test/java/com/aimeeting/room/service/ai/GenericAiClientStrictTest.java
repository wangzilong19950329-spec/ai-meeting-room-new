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

    /** deepseek-v4-pro counts its reasoning in max_tokens: a long think used all 4096 and returned no text. */
    @Test
    void uncappedStrictCallLeavesAReasoningModelRoomToAnswer() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests));

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        assertEquals("答案", result.content);
        assertFalse(requests.get(0).containsKey("max_tokens"));
    }

    @Test
    void aCallerCapIsStillSent() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests));

        client.chatWithEvidenceStrict("selected", "system", "prompt", 300);

        assertEquals(300, requests.get(0).getIntValue("max_tokens"));
    }

    /** Meeting 100's answer took 144 s of thinking and the rewrite hit the ordinary 150 s call limit. */
    @Test
    void aStrictCallWaitsForALongThink() throws Exception {
        List<JSONObject> requests = new ArrayList<>();
        GenericAiClient client = client(reasoningServer(requests, 600));
        ReflectionTestUtils.setField(client, "httpClient", new okhttp3.OkHttpClient.Builder()
                .callTimeout(200, java.util.concurrent.TimeUnit.MILLISECONDS).build());

        ChatResult result = client.chatWithEvidenceStrict("selected", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        okhttp3.OkHttpClient strict = (okhttp3.OkHttpClient) ReflectionTestUtils.getField(client, "reasoningHttpClient");
        assertEquals(300_000, strict.callTimeoutMillis());
        assertEquals(300_000, strict.readTimeoutMillis());
    }

    private String reasoningServer(List<JSONObject> requests) throws Exception {
        return reasoningServer(requests, 0);
    }

    /** Replies like the real API: any output cap is spent on reasoning, finish_reason "length", empty content. */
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
            boolean capped = request.containsKey("max_tokens");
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
