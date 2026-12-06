package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;

/**
 * One question to Neon through the local proxy's Gemini endpoint (generateContent) with Google search turned on, the
 * call the 2026-12-05 proxy replay made. The proxy address comes from the registry entry's own URL; only its scheme,
 * host and port are kept. The answer is the reply's non-thinking text.
 */
public class ProxyGenerateContent implements ProxyBatchFinder.Call {

    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final int ERROR_EXCERPT = 300;

    private final HttpUrl endpoint;
    private final String apiKey;
    private final OkHttpClient client;

    public ProxyGenerateContent(String apiUrl, String model, String apiKey, Duration timeout) {
        HttpUrl base = apiUrl == null ? null : HttpUrl.parse(apiUrl.trim());
        if (base == null) throw new IllegalArgumentException("代理地址无效：" + apiUrl);
        this.endpoint = new HttpUrl.Builder().scheme(base.scheme()).host(base.host()).port(base.port())
                .addPathSegments("v1beta/models").addPathSegment(Objects.requireNonNull(model, "model").trim() + ":generateContent")
                .build();
        this.apiKey = apiKey == null ? "" : apiKey;
        this.client = new OkHttpClient.Builder().callTimeout(timeout).readTimeout(timeout).build();
    }

    @Override
    public String generate(String prompt) {
        JSONObject part = new JSONObject();
        part.put("text", prompt);
        JSONArray parts = new JSONArray();
        parts.add(part);
        JSONObject content = new JSONObject();
        content.put("role", "user");
        content.put("parts", parts);
        JSONArray contents = new JSONArray();
        contents.add(content);
        JSONObject search = new JSONObject();
        search.put("googleSearch", new JSONObject());
        JSONArray tools = new JSONArray();
        tools.add(search);
        JSONObject body = new JSONObject();
        body.put("contents", contents);
        body.put("tools", tools);
        Request request = new Request.Builder().url(endpoint).header("x-goog-api-key", apiKey)
                .post(RequestBody.create(body.toJSONString(), JSON_TYPE)).build();
        try (Response response = client.newCall(request).execute()) {
            String text = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                throw new BatchFinderException("proxy HTTP " + response.code() + ": " + excerpt(text));
            }
            return answerText(text);
        } catch (IOException e) {
            throw new BatchFinderException("proxy request failed: " + e.getMessage(), e);
        }
    }

    /** The first candidate's text parts that are not thinking, joined. */
    static String answerText(String json) {
        JSONObject root = JSON.parseObject(json);
        JSONArray candidates = root == null ? null : root.getJSONArray("candidates");
        JSONObject first = candidates == null || candidates.isEmpty() ? null : candidates.getJSONObject(0);
        JSONObject content = first == null ? null : first.getJSONObject("content");
        JSONArray parts = content == null ? null : content.getJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; parts != null && i < parts.size(); i++) {
            JSONObject p = parts.getJSONObject(i);
            if (p.getBooleanValue("thought") || p.getString("text") == null) continue;
            sb.append(p.getString("text"));
        }
        if (sb.length() == 0) throw new BatchFinderException("proxy reply has no answer text");
        return sb.toString();
    }

    private String excerpt(String text) {
        String shown = text.length() > ERROR_EXCERPT ? text.substring(0, ERROR_EXCERPT) : text;
        return apiKey.isBlank() ? shown : shown.replace(apiKey, "***");
    }
}
