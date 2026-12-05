package com.aimeeting.room.service.ai;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dto.ChatResult;
import com.aimeeting.room.service.MeetingCallLogService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import okio.BufferedSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用 AI 客户端：从 ModelRegistryStore 查找配置，支持 OpenAI 兼容接口、Claude 接口，以及本机 claude 命令行（claude-cli）。
 * 优先级 @Order(0) 保证在旧客户端之前被路由器选中。
 */
@Slf4j
@Component
@Order(0)
public class GenericAiClient implements AiModelClient {

    private static final MediaType JSON_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final int EXPERIMENTAL_SEARCH_MAX_ATTEMPTS = 3;
    private static final long EXPERIMENTAL_SEARCH_RETRY_SLEEP_MILLIS = 1500L;

    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .protocols(java.util.Arrays.asList(okhttp3.Protocol.HTTP_1_1))  // 强制 HTTP/1.1，规避 HTTP/2 兼容问题
            .build();

    /**
     * Strict meeting calls. deepseek-v4-pro thinks for minutes (one answer passed 300 s), so silence, not length,
     * marks a hang: 150 s without a byte. These calls are streamed, because a model behind CLIProxy otherwise sends
     * nothing until it has thought (gpt-6.1-sol took 160 s on a blind answer). The ceiling only stops a call the
     * fuse below did not.
     */
    private final OkHttpClient reasoningHttpClient = httpClient.newBuilder()
            .readTimeout(150, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.MINUTES)
            .build();

    /** Output cap of a strict call, thinking included: over twice the longest think seen (20.9k tokens). */
    private static final int REASONING_FUSE_TOKENS = 49_152;

    /**
     * claude-cli: a member on the user's own Claude subscription, answered by the unmodified local claude binary
     * in headless mode (apiUrl holds its path). The binary prints nothing until it is done, so only the ceiling
     * of a strict API call applies.
     */
    private long claudeCliCeilingMillis = TimeUnit.MINUTES.toMillis(15);
    /** Effort of a claude-cli entry that names none of its own. */
    private static final String DEFAULT_CLAUDE_CLI_EFFORT = "medium";
    private static final Pattern CLAUDE_CLI_API_ERROR = Pattern.compile("API Error: (\\d{3})");
    private static final Pattern CLAUDE_CLI_LIMIT = Pattern.compile("(?i)usage limit|rate limit|limit reached");
    private volatile Path claudeCliWorkDir;

    private final OkHttpClient experimentalSearchClient = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .protocols(java.util.Arrays.asList(okhttp3.Protocol.HTTP_1_1))
            .build();

    @Autowired
    private ModelRegistryStore registry;

    @Autowired
    private WebSearchService webSearch;

    @Autowired(required = false)
    private MeetingCallLogService callLog;

    @Override
    public boolean supports(String modelType) {
        ModelEntry e = registry.getByModelId(modelType);
        return e != null && e.isEnabled();
    }

    @Override
    public String chat(String modelType, String systemPrompt, String userPrompt) {
        return chat(modelType, systemPrompt, userPrompt, null);
    }

    public String chat(String modelType, String systemPrompt, String userPrompt, Integer maxTokens) {
        return chatWithEvidence(modelType, systemPrompt, userPrompt, maxTokens).content;
    }

    public ChatResult chatWithEvidence(String modelType, String systemPrompt, String userPrompt) {
        return chatWithEvidence(modelType, systemPrompt, userPrompt, null);
    }

    /** Strict meeting inference never invokes a client path with built-in search or model fallback. */
    public ChatResult chatWithEvidenceStrict(String modelType, String systemPrompt, String userPrompt,
                                              Integer maxTokens) {
        ModelEntry entry = registry.getByModelId(modelType);
        if (entry == null || !entry.isEnabled()) {
            return new ChatResult(null, null, null,
                    "unavailable", "missing_model", "所选模型不可用。",
                    "missing_model", "所选模型不可用。");
        }
        if (supportsExperimentalDeepSeekSearch(entry)) {
            return new ChatResult(null, null, null,
                    "unavailable", "unseparable_builtin_search", "所选模型内置搜索无法与推理分离。",
                    "unseparable_builtin_search", "所选模型内置搜索无法与推理分离。");
        }
        if ("claude-cli".equalsIgnoreCase(entry.getApiFormat())) {
            return callClaudeCli(entry, systemPrompt, userPrompt);
        }
        if ("claude".equalsIgnoreCase(entry.getApiFormat())) {
            String content = callClaude(entry, systemPrompt, userPrompt, maxTokens);
            return new ChatResult(content, null, null,
                    "model_only", "no_builtin_search", "本次未启用内置联网搜索。",
                    content != null && !content.isBlank() ? "success" : "api_call_failed",
                    content != null && !content.isBlank() ? "所选模型已返回正文。" : "所选模型未返回正文。");
        }
        return callOpenAiWithEvidence(entry, entry.getModelId(), systemPrompt, userPrompt, maxTokens, true,
                "model_only", "no_builtin_search", "本次未启用内置联网搜索。");
    }

    public ChatResult chatWithEvidence(String modelType, String systemPrompt, String userPrompt, Integer maxTokens) {
        ModelEntry entry = registry.getByModelId(modelType);
        if (entry == null || !entry.isEnabled()) {
            log.warn("Model {} not found or disabled in registry", modelType);
            return new ChatResult(null, null, null,
                    "unavailable", "missing_model", "当前模型未启用或不存在。",
                    "missing_model", "当前模型未启用或不存在。");
        }
        if ("claude-cli".equalsIgnoreCase(entry.getApiFormat())) {
            return callClaudeCli(entry, systemPrompt, userPrompt);
        }
        if ("claude".equalsIgnoreCase(entry.getApiFormat())) {
            return callClaudeWithEvidence(entry, systemPrompt, userPrompt, maxTokens);
        }
        return callOpenAiWithEvidence(entry, entry.getModelId(), systemPrompt, userPrompt, maxTokens,
                "model_only", "no_builtin_search", "本次未启用内置联网搜索。");
    }

    // ---- OpenAI 兼容格式 ----

    private ChatResult callOpenAiWithEvidence(ModelEntry entry, String modelType, String systemPrompt, String userPrompt,
                                              Integer maxTokens, String searchMode, String searchStatus, String searchNote) {
        return callOpenAiWithEvidence(entry, modelType, systemPrompt, userPrompt, maxTokens, false,
                searchMode, searchStatus, searchNote);
    }

    /**
     * roomToReason: reasoning models count their thinking in max_tokens and think for minutes, so without a
     * caller's own cap the fuse is sent instead of the 4096 default, and the call waits on
     * {@link #reasoningHttpClient} as a stream. A failed call says why in modelStatus: timeout_idle,
     * timeout_ceiling, connection_failed or http_&lt;status&gt;.
     */
    private ChatResult callOpenAiWithEvidence(ModelEntry entry, String modelType, String systemPrompt, String userPrompt,
                                              Integer maxTokens, boolean roomToReason,
                                              String searchMode, String searchStatus, String searchNote) {
        JSONArray messages = new JSONArray();
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", systemPrompt);
            messages.add(sys);
        }
        JSONObject user = new JSONObject();
        user.put("role", "user");
        user.put("content", userPrompt);
        messages.add(user);

        JSONObject body = new JSONObject();
        body.put("model", modelType);
        body.put("messages", messages);
        body.put("temperature", 0.7);
        body.put("max_tokens", roomToReason && (maxTokens == null || maxTokens <= 0)
                ? REASONING_FUSE_TOKENS : normalizeMaxTokens(maxTokens, 4096));
        if (roomToReason) {
            body.put("stream", true);
            body.put("stream_options", new JSONObject().fluentPut("include_usage", true));
        }

        // 直接调用，搜索在 MeetingDebateService Phase 1 中完成（Serper）
        ApiReply reply = callApiOnce(entry, body, roomToReason ? reasoningHttpClient : httpClient);
        if (reply.failure != null) {
            return new ChatResult(null, null, null,
                    searchMode, searchStatus, searchNote,
                    reply.failure, failureNote(reply.failure));
        }
        String raw = reply.body;
        try {
            JSONObject resp = JSON.parseObject(raw);
            JSONArray choices = resp.getJSONArray("choices");
            if (choices == null || choices.isEmpty()) {
                log.warn("No choices in response for model={}", modelType);
                return new ChatResult(null, null, null,
                        searchMode, searchStatus, searchNote,
                        "empty_choices", "模型响应中未包含可解析的候选答案。");
            }
            String content = choices.getJSONObject(0).getJSONObject("message").getString("content");
            if (content != null && !content.isEmpty()) {
                return new ChatResult(content, null, null,
                        searchMode, searchStatus, searchNote,
                        "success", "主模型已返回稳定正文。");
            }
        } catch (Exception e) {
            log.warn("Response parse failed for model={}: {}", modelType, e.getMessage());
            return new ChatResult(null, null, null,
                    searchMode, searchStatus, searchNote,
                    "response_parse_failed", "模型响应解析失败，未提取出可用正文。");
        }
        return new ChatResult(null, null, null,
                searchMode, searchStatus, searchNote,
                "blank_content", "模型返回了响应，但正文为空。");
    }

    /** A response body, or why there is none. */
    private static final class ApiReply {
        private final String body;
        private final String failure;

        private ApiReply(String body, String failure) {
            this.body = body;
            this.failure = failure;
        }
    }

    private ApiReply callApiOnce(ModelEntry entry, JSONObject body, OkHttpClient client) {
        String url = entry.getApiUrl();
        String modelId = body.getString("model");
        log.info("Calling API url={} model={}", url, modelId);
        Request request = new Request.Builder()
                .url(url)
                .header("Authorization", "Bearer " + entry.getApiKey())
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toJSONString(), JSON_TYPE))
                .build();
        long started = System.nanoTime();
        String failure;
        try (Response response = client.newCall(request).execute()) {
            String responseBody = isEventStream(response) ? assembleStream(response.body().source())
                    : response.body() != null ? response.body().string() : "";
            log.info("API response code={} bodyLen={}", response.code(), responseBody.length());
            recordCall(modelId, started, response.isSuccessful() ? "success" : "http_" + response.code(),
                    body, responseBody);
            if (!response.isSuccessful()) {
                log.warn("API error {} url={} body={}", response.code(), url, responseBody);
                return new ApiReply(null, "http_" + response.code());
            }
            return new ApiReply(responseBody, null);
        } catch (SocketTimeoutException silent) {
            failure = "timeout_idle";  // no byte within the read timeout, keep-alives included
        } catch (java.io.InterruptedIOException ceiling) {
            failure = "timeout_ceiling";  // the call timeout ended a call that was still receiving bytes
        } catch (Exception e) {
            failure = "connection_failed";
        }
        log.warn("API call failed url={} failure={}", url, failure);
        recordCall(modelId, started, failure, body, null);
        return new ApiReply(null, failure);
    }

    private static boolean isEventStream(Response response) {
        MediaType type = response.isSuccessful() && response.body() != null ? response.body().contentType() : null;
        return type != null && "event-stream".equals(type.subtype());
    }

    /**
     * A streamed reply put back in the shape of an ordinary one, so parsing and the usage log stay as they are.
     * Half an answer must never pass for an answer: a stream with no finish reason or with an error in it throws,
     * and fails as connection_failed.
     */
    private static String assembleStream(BufferedSource source) throws IOException {
        StringBuilder content = new StringBuilder();
        String finishReason = null;
        JSONObject usage = null;
        String line;
        while ((line = source.readUtf8Line()) != null) {
            if (!line.startsWith("data:")) continue;  // blank separators and keep-alive comments
            String data = line.substring(5).trim();
            if (data.equals("[DONE]")) break;
            JSONObject chunk = JSON.parseObject(data);
            if (chunk.containsKey("error")) throw new IOException("error inside the stream: " + chunk.getString("error"));
            if (chunk.getJSONObject("usage") != null) usage = chunk.getJSONObject("usage");
            JSONArray choices = chunk.getJSONArray("choices");
            if (choices == null || choices.isEmpty()) continue;
            JSONObject choice = choices.getJSONObject(0);
            JSONObject delta = choice.getJSONObject("delta");
            if (delta != null && delta.getString("content") != null) content.append(delta.getString("content"));
            if (choice.getString("finish_reason") != null) finishReason = choice.getString("finish_reason");
        }
        if (finishReason == null) throw new IOException("the stream ended before the answer did");
        JSONObject message = new JSONObject().fluentPut("role", "assistant").fluentPut("content", content.toString());
        JSONObject choice = new JSONObject().fluentPut("finish_reason", finishReason).fluentPut("message", message);
        return new JSONObject().fluentPut("choices", new JSONArray().fluentAdd(choice)).fluentPut("usage", usage).toJSONString();
    }

    private static String failureNote(String failure) {
        switch (failure) {
            case "timeout_idle":
                return "模型长时间没有任何响应，连接可能已卡死。";
            case "timeout_ceiling":
                return "模型仍在思考，但超过了单次调用的总时长上限。";
            case "connection_failed":
                return "连接模型 API 失败。";
            default:
                return "模型 API 返回 " + failure.replace("http_", "HTTP ") + "。";
        }
    }

    /** Usage accounting is best-effort and must never change the outcome of a model call. */
    private void recordCall(String model, long startedNanos, String status, JSONObject requestBody,
                            String responseBody) {
        if (callLog == null) return;
        try {
            callLog.recordApiCall(model, (System.nanoTime() - startedNanos) / 1_000_000L, status,
                    requestBody, responseBody);
        } catch (RuntimeException accountingFailure) {
            log.warn("Model call usage could not be recorded: {}", accountingFailure.getMessage());
        }
    }

    // ---- 本机 Claude 订阅（claude 命令行） ----

    /**
     * Runs the local claude binary on the prompt alone: no tools, no user settings (their hooks and plugins add
     * context the member must not see), no saved session, and a working directory with no project instructions.
     * The prompt goes in on stdin; the system prompt replaces Claude Code's own. A failure keeps its kind:
     * http_401 for an expired login, http_429 for a used-up subscription window, timeout_ceiling, cli_missing.
     */
    private ChatResult callClaudeCli(ModelEntry entry, String systemPrompt, String userPrompt) {
        return callClaudeCli(entry, entry.getModelId(), systemPrompt, userPrompt, claudeCliCeilingMillis, true);
    }

    /** A bounded CLI call whose caller owns usage recording, including subscription calls with no paid tokens. */
    public ChatResult chatClaudeCli(ModelEntry entry, String model, String systemPrompt, String userPrompt, long timeoutMs) {
        if (entry == null || !entry.isEnabled() || !"claude-cli".equalsIgnoreCase(entry.getApiFormat())) {
            return claudeCliFailure("missing_model", "所选本机 Claude 模型不可用。");
        }
        if (timeoutMs <= 0) return claudeCliFailure("timeout_ceiling", failureNote("timeout_ceiling"));
        return callClaudeCli(entry, model, systemPrompt, userPrompt, Math.min(timeoutMs, claudeCliCeilingMillis), false);
    }

    private ChatResult callClaudeCli(ModelEntry entry, String model, String systemPrompt, String userPrompt,
                                    long timeoutMs, boolean recordUsage) {
        String binary = StringUtils.hasText(entry.getApiUrl()) ? entry.getApiUrl().trim() : "claude";
        String effort = StringUtils.hasText(entry.getEffort()) ? entry.getEffort().trim() : DEFAULT_CLAUDE_CLI_EFFORT;
        List<String> command = new ArrayList<>(Arrays.asList(binary, "-p", "--model", model,
                "--effort", effort, "--tools", "", "--setting-sources", "project", "--strict-mcp-config",
                "--no-session-persistence", "--output-format", "json", "--system-prompt",
                StringUtils.hasText(systemPrompt) ? systemPrompt : "只按用户的要求作答。"));
        JSONObject logged = new JSONObject();
        logged.put("model", model);
        logged.put("system", systemPrompt);
        logged.put("prompt", userPrompt);
        long started = System.nanoTime();
        BiConsumer<String, String> record = (status, raw) -> {
            if (recordUsage) recordCall(model, started, status, logged, raw);
        };
        Path output = null;
        Process process = null;
        ScheduledExecutorService timer = null;
        AtomicBoolean timedOut = new AtomicBoolean();
        try {
            output = Files.createTempFile("claude-cli-", ".json");
            try {
                process = new ProcessBuilder(command).directory(claudeCliWorkDir().toFile())
                        .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            } catch (IOException missing) {
                record.accept("cli_missing", null);
                return claudeCliFailure("cli_missing", "找不到本机 claude 命令：" + binary + "。");
            }
            Process running = process;
            timer = Executors.newSingleThreadScheduledExecutor();
            // Include writing stdin in the ceiling: a child that stops reading must not hold the caller forever.
            timer.schedule(() -> {
                if (running.isAlive()) {
                    timedOut.set(true);
                    running.destroyForcibly();
                }
            }, Math.max(1, timeoutMs - (System.nanoTime() - started) / 1_000_000L), TimeUnit.MILLISECONDS);
            try (OutputStream stdin = process.getOutputStream()) {
                stdin.write((userPrompt == null ? "" : userPrompt).getBytes(StandardCharsets.UTF_8));
            } catch (IOException closedEarly) {
                log.warn("claude closed its input early: {}", closedEarly.getMessage());
            }
            long remaining = timeoutMs - (System.nanoTime() - started) / 1_000_000L;
            if (timedOut.get() || remaining <= 0 || !process.waitFor(remaining, TimeUnit.MILLISECONDS) || timedOut.get()) {
                process.destroyForcibly();
                record.accept("timeout_ceiling", null);
                return claudeCliFailure("timeout_ceiling", failureNote("timeout_ceiling"));
            }
            String raw = new String(Files.readAllBytes(output), StandardCharsets.UTF_8).trim();
            JSONObject reply;
            try {
                reply = JSON.parseObject(raw);
            } catch (RuntimeException notJson) {
                reply = null;
            }
            if (reply == null) {
                String status = process.exitValue() == 0 ? "response_parse_failed" : "cli_failed";
                record.accept(status, raw);
                return claudeCliFailure(status, "本机 claude 没有返回可解析的结果（退出码 " + process.exitValue() + "）。");
            }
            String text = reply.getString("result");
            if (reply.getBooleanValue("is_error")) {
                String status = claudeCliErrorKind(text);
                record.accept(status, raw);
                return claudeCliFailure(status, "http_401".equals(status)
                        ? "本机 Claude 登录已失效，请在终端运行 claude /login 后再继续。"
                        : "http_429".equals(status) ? "Claude 订阅额度已用完或被限流：" + text : "本机 Claude 报错：" + text);
            }
            if (text == null || text.isBlank()) {
                record.accept("blank_content", raw);
                return claudeCliFailure("blank_content", "模型返回了响应，但正文为空。");
            }
            record.accept("success", raw);
            return new ChatResult(text, null, null,
                    "model_only", "no_builtin_search", "本次未启用内置联网搜索。",
                    "success", "所选模型已返回正文。");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return claudeCliFailure("connection_failed", "调用本机 claude 时线程被中断。");
        } catch (IOException io) {
            record.accept("connection_failed", null);
            return claudeCliFailure("connection_failed", "调用本机 claude 失败：" + io.getMessage());
        } finally {
            if (timer != null) timer.shutdownNow();
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (output != null) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException ignored) {
                    // a leftover temp file is harmless
                }
            }
        }
    }

    private static String claudeCliErrorKind(String text) {
        String message = text == null ? "" : text;
        Matcher code = CLAUDE_CLI_API_ERROR.matcher(message);
        if (code.find()) return "http_" + code.group(1);
        if (CLAUDE_CLI_LIMIT.matcher(message).find()) return "http_429";
        if (message.contains("authenticate") || message.contains("/login")) return "http_401";
        return "cli_error";
    }

    private static ChatResult claudeCliFailure(String status, String note) {
        return new ChatResult(null, null, null,
                "model_only", "no_builtin_search", "本次未启用内置联网搜索。", status, note);
    }

    /** An empty directory, so the binary finds no CLAUDE.md or project settings. */
    private Path claudeCliWorkDir() throws IOException {
        Path dir = claudeCliWorkDir;
        if (dir == null || !Files.isDirectory(dir)) {
            synchronized (this) {
                dir = claudeCliWorkDir;
                if (dir == null || !Files.isDirectory(dir)) {
                    dir = Files.createTempDirectory("claude-cli-member");
                    claudeCliWorkDir = dir;
                }
            }
        }
        return dir;
    }

    // ---- Claude 原生格式 ----

    private String callClaude(ModelEntry entry, String systemPrompt, String userPrompt, Integer maxTokens) {
        JSONObject body = new JSONObject();
        body.put("model", entry.getModelId());
        body.put("max_tokens", normalizeMaxTokens(maxTokens, 4096));
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            body.put("system", systemPrompt);
        }
        JSONArray messages = new JSONArray();
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        userMsg.put("content", userPrompt);
        messages.add(userMsg);
        body.put("messages", messages);

        Request request = new Request.Builder()
                .url(entry.getApiUrl())
                .header("x-api-key", entry.getApiKey())
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toJSONString(), JSON_TYPE))
                .build();

        long started = System.nanoTime();
        try (Response response = httpClient.newCall(request).execute()) {
            String responseBody = response.body().string();
            recordCall(entry.getModelId(), started, response.isSuccessful() ? "success" : "http_" + response.code(),
                    body, responseBody);
            if (!response.isSuccessful()) {
                log.warn("Claude API error {}: {}", response.code(), responseBody);
                return null;
            }
            JSONObject resp = JSON.parseObject(responseBody);
            JSONArray content = resp.getJSONArray("content");
            if (content != null && !content.isEmpty()) {
                return content.getJSONObject(0).getString("text");
            }
            log.warn("No content in Claude response: {}", responseBody);
            return null;
        } catch (Exception e) {
            log.warn("Claude call failed ({}), using mock for model={}", e.getMessage(), entry.getModelId());
            recordCall(entry.getModelId(), started, "call_failed", body, null);
            return null;
        }
    }

    private ChatResult callClaudeWithEvidence(ModelEntry entry, String systemPrompt, String userPrompt, Integer maxTokens) {
        if (supportsExperimentalDeepSeekSearch(entry)) {
            log.info("Calling experimental DeepSeek built-in web_search model={}", entry.getModelId());
            ChatResult result = callClaudeWithExperimentalSearch(entry, systemPrompt, userPrompt, maxTokens);
            if (result != null && result.content != null && !result.content.isBlank()) {
                return result;
            }
            if (result != null && result.hasSearchEvidence()) {
                log.info("Experimental DeepSeek built-in web_search returned tool evidence without stable正文, modelStatus={}", result.modelStatus);
                return result;
            }
            String guardedUserPrompt = appendNoLiveSearchGuard(userPrompt);
            ModelEntry fallbackEntry = findExperimentalSearchFallbackEntry(entry);
            if (fallbackEntry != null) {
                log.info("Experimental DeepSeek web_search fallback to stable {} path for model={}",
                        fallbackEntry.getApiFormat(), entry.getModelId());
                if ("claude".equalsIgnoreCase(fallbackEntry.getApiFormat())) {
                    String plain = callClaude(fallbackEntry, systemPrompt, guardedUserPrompt, maxTokens);
                    return new ChatResult(plain, null, null,
                            "built_in_search", "fallback_to_stable",
                            "内置联网搜索超时或失败，已自动降级到稳定模型直连回答。当前未获得可核验的实时搜索结果。",
                            plain != null && !plain.isBlank() ? "success" : "fallback_model_failed",
                            plain != null && !plain.isBlank() ? "稳定回退模型已返回正文。" : "稳定回退模型也未返回可用正文。");
                }
                return callOpenAiWithEvidence(fallbackEntry, fallbackEntry.getModelId(), systemPrompt, guardedUserPrompt, maxTokens,
                        "built_in_search", "fallback_to_stable",
                        "内置联网搜索超时或失败，已自动降级到稳定模型直连回答。当前未获得可核验的实时搜索结果。");
            }
            log.warn("Experimental DeepSeek web_search failed and no stable fallback entry found for model={}", entry.getModelId());
            return new ChatResult(null, null, null,
                    "built_in_search", "timeout_without_fallback",
                    "内置联网搜索超时，且没有可用的稳定模型可回退。",
                    "timeout_without_fallback", "内置联网搜索超时，且没有可用稳定模型回退。");
        }
        String plain = callClaude(entry, systemPrompt, userPrompt, maxTokens);
        return new ChatResult(plain, null, null,
                "model_only", "no_builtin_search", "本次未启用内置联网搜索。",
                plain != null && !plain.isBlank() ? "success" : "api_call_failed",
                plain != null && !plain.isBlank() ? "主模型已返回稳定正文。" : "Claude/兼容接口调用失败、超时或正文为空。");
    }

    private ModelEntry findExperimentalSearchFallbackEntry(ModelEntry experimentalEntry) {
        if (experimentalEntry == null || experimentalEntry.getModelId() == null) {
            return null;
        }
        for (ModelEntry candidate : registry.getEnabled()) {
            if (candidate == null || candidate == experimentalEntry) {
                continue;
            }
            if (!experimentalEntry.getModelId().equals(candidate.getModelId())) {
                continue;
            }
            if ("claude".equalsIgnoreCase(candidate.getApiFormat())
                    && candidate.getApiUrl() != null
                    && candidate.getApiUrl().contains("/anthropic/")) {
                continue;
            }
            return candidate;
        }
        return null;
    }

    private boolean supportsExperimentalDeepSeekSearch(ModelEntry entry) {
        if (entry == null) {
            return false;
        }
        String modelId = entry.getModelId() != null ? entry.getModelId().toLowerCase() : "";
        return "claude".equalsIgnoreCase(entry.getApiFormat())
                && entry.getApiUrl() != null
                && entry.getApiUrl().contains("/anthropic/")
                && (modelId.startsWith("deepseek-v4") || modelId.startsWith("deepseek-v4-flash"));
    }

    private String appendNoLiveSearchGuard(String userPrompt) {
        String guard = "\n\n【联网搜索失败后的强约束】\n"
                + "当前没有拿到可核验的实时联网结果。\n"
                + "禁止编造“截至某日的最新价格、最新新闻、最新机构预测”这类具体实时数据。\n"
                + "如果没有已提供的真实搜索结果支撑，请明确写“未完成最新数据核验”，只做趋势判断或条件式分析。\n";
        return (userPrompt == null ? "" : userPrompt) + guard;
    }

    private ChatResult callClaudeWithExperimentalSearch(ModelEntry entry, String systemPrompt, String userPrompt, Integer maxTokens) {
        JSONObject body = new JSONObject();
        body.put("model", entry.getModelId());
        body.put("max_tokens", normalizeMaxTokens(maxTokens, 4096));
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            body.put("system", systemPrompt);
        }
        JSONArray messages = new JSONArray();
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        userMsg.put("content", userPrompt);
        messages.add(userMsg);
        body.put("messages", messages);

        JSONArray tools = new JSONArray();
        JSONObject tool = new JSONObject();
        tool.put("type", "web_search_20250305");
        tool.put("name", "web_search");
        tool.put("max_uses", 3);
        tools.add(tool);
        body.put("tools", tools);

        Request request = new Request.Builder()
                .url(entry.getApiUrl())
                .header("x-api-key", entry.getApiKey())
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .post(RequestBody.create(body.toJSONString(), JSON_TYPE))
                .build();

        for (int attempt = 1; attempt <= EXPERIMENTAL_SEARCH_MAX_ATTEMPTS; attempt++) {
            long started = System.nanoTime();
            try (Response response = experimentalSearchClient.newCall(request).execute()) {
                String responseBody = response.body() != null ? response.body().string() : "";
                recordCall(entry.getModelId(), started, response.isSuccessful() ? "success" : "http_" + response.code(),
                        body, responseBody);
                if (!response.isSuccessful()) {
                    log.warn("Experimental DeepSeek search API error attempt {}/{} {}: {}",
                            attempt, EXPERIMENTAL_SEARCH_MAX_ATTEMPTS, response.code(), responseBody);
                    return null;
                }
                JSONObject resp = JSON.parseObject(responseBody);
                JSONArray content = resp.getJSONArray("content");
                if (content == null || content.isEmpty()) {
                    log.warn("No content in experimental DeepSeek search response attempt {}/{}",
                            attempt, EXPERIMENTAL_SEARCH_MAX_ATTEMPTS);
                    return null;
                }

                StringBuilder text = new StringBuilder();
                java.util.List<String> queries = new java.util.ArrayList<>();
                java.util.List<WebSearchService.SearchResult> results = new java.util.ArrayList<>();
                for (int i = 0; i < content.size(); i++) {
                    JSONObject block = content.getJSONObject(i);
                    String type = block.getString("type");
                    if ("text".equals(type)) {
                        String piece = block.getString("text");
                        if (piece != null && !piece.isBlank()) {
                            if (text.length() > 0) text.append("\n");
                            text.append(piece.trim());
                        }
                    } else if ("server_tool_use".equals(type)) {
                        JSONObject input = block.getJSONObject("input");
                        if (input != null) {
                            String query = input.getString("query");
                            if (query != null && !query.isBlank()) {
                                queries.add(query.trim());
                            }
                        }
                    } else if ("web_search_tool_result".equals(type)) {
                        JSONArray toolResults = block.getJSONArray("content");
                        if (toolResults == null) continue;
                        for (int j = 0; j < toolResults.size(); j++) {
                            JSONObject item = toolResults.getJSONObject(j);
                            if (!"web_search_result".equals(item.getString("type"))) continue;
                            WebSearchService.SearchResult result = new WebSearchService.SearchResult();
                            result.source = item.getString("title");
                            result.url = item.getString("url");
                            result.snippet = item.getString("title");
                            String traceQuery = queries.isEmpty() ? null : queries.get(queries.size() - 1);
                            result.withTrace("deepseek_builtin_search", "WEB_PAGE", traceQuery, item.toJSONString());
                            results.add(result);
                        }
                    }
                }
                String stopReason = resp.getString("stop_reason");
                String normalizedText = text.toString().trim();
                String note = results.isEmpty()
                        ? "已触发内置联网搜索，但未返回可展示的搜索结果列表。"
                        : "已触发内置联网搜索，并返回了实时搜索结果。";
                if (attempt > 1) {
                    note += " 本次结果来自超时后的重试。";
                }
                if (StringUtils.hasText(stopReason) && !"end_turn".equalsIgnoreCase(stopReason)) {
                    note += " stop_reason=" + stopReason + "。";
                }
                if (normalizedText.isEmpty() && (queries.isEmpty() && results.isEmpty())) {
                    log.warn("Experimental DeepSeek search returned no text and no evidence attempt {}/{}",
                            attempt, EXPERIMENTAL_SEARCH_MAX_ATTEMPTS);
                    return null;
                }
                log.info("Experimental DeepSeek built-in web_search success attempt {}/{} queries={} results={} stopReason={}",
                        attempt, EXPERIMENTAL_SEARCH_MAX_ATTEMPTS, queries.size(), results.size(), stopReason);
                return new ChatResult(normalizedText, queries, results,
                        "built_in_search", "success", note,
                        normalizedText.isEmpty() ? "tool_only" : "success",
                        normalizedText.isEmpty()
                                ? "内置联网搜索已返回工具证据，但正文为空。"
                                : "主模型已返回稳定正文。");
            } catch (Exception e) {
                boolean timeout = isRetryableExperimentalSearchException(e);
                if (timeout && attempt < EXPERIMENTAL_SEARCH_MAX_ATTEMPTS) {
                    log.warn("Experimental DeepSeek search attempt {}/{} timed out ({}), retrying",
                            attempt, EXPERIMENTAL_SEARCH_MAX_ATTEMPTS, e.getMessage());
                    sleepBeforeExperimentalRetry();
                    continue;
                }
                log.warn("Experimental DeepSeek search call failed on attempt {}/{} ({}), model={}, falling back",
                        attempt, EXPERIMENTAL_SEARCH_MAX_ATTEMPTS, e.getMessage(), entry.getModelId());
                return null;
            }
        }
        return null;
    }

    private int normalizeMaxTokens(Integer maxTokens, int defaultValue) {
        if (maxTokens == null || maxTokens <= 0) {
            return defaultValue;
        }
        return Math.min(maxTokens, defaultValue);
    }

    private boolean isRetryableExperimentalSearchException(Exception e) {
        if (e instanceof SocketTimeoutException) {
            return true;
        }
        String message = e.getMessage();
        return message != null && message.toLowerCase().contains("timed out");
    }

    private void sleepBeforeExperimentalRetry() {
        try {
            Thread.sleep(EXPERIMENTAL_SEARCH_RETRY_SLEEP_MILLIS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
