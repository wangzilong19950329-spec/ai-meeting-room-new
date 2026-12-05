package com.aimeeting.room.service.ai;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dto.ChatResult;
import com.aimeeting.room.service.ModelCallFailed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A member on the user's own Claude subscription is answered by the unmodified local claude binary in headless
 * mode. The fake binary below records how it was started and replies with what the real one prints.
 */
class GenericAiClientClaudeCliTest {
    @TempDir
    Path dir;

    /** No tools, no user settings (their hooks and plugins add context), no saved session: the member sees only the prompt. */
    @Test
    void aClaudeCliModelRunsTheLocalBinaryOnTheMeetingPromptAlone() throws Exception {
        GenericAiClient client = client(fakeClaude("{\"type\":\"result\",\"is_error\":false,\"result\":\"答案\","
                + "\"usage\":{\"input_tokens\":157,\"output_tokens\":6}}", 0));

        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        assertEquals("答案", result.content);
        assertEquals(Arrays.asList("-p", "--model", "claude-sonnet-5-5", "--effort", "medium", "--tools", "",
                "--setting-sources", "project", "--strict-mcp-config", "--no-session-persistence",
                "--output-format", "json", "--system-prompt", "system"), read("args.txt"));
        assertEquals("prompt", new String(Files.readAllBytes(dir.resolve("stdin.txt")), StandardCharsets.UTF_8));
        String cwd = read("cwd.txt").get(0);
        assertNotEquals(System.getProperty("user.dir"), cwd);
        assertTrue(Files.list(Path.of(cwd)).noneMatch(p -> p.getFileName().toString().startsWith("CLAUDE")),
                "the binary runs in a directory with no project instructions");
    }

    /** A model entry may carry its own effort (a Sonnet seat runs at high while the review side stays at medium). */
    @Test
    void anEntryWithItsOwnEffortPassesItToTheBinary() throws Exception {
        GenericAiClient client = client(fakeClaude("{\"type\":\"result\",\"is_error\":false,\"result\":\"答案\"}", 0), "high");

        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        assertEquals("success", result.modelStatus);
        List<String> args = read("args.txt");
        assertEquals("high", args.get(args.indexOf("--effort") + 1));
    }

    @Test
    void aBlankEffortStaysAtMedium() throws Exception {
        GenericAiClient client = client(fakeClaude("{\"type\":\"result\",\"is_error\":false,\"result\":\"答案\"}", 0), "  ");

        client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        List<String> args = read("args.txt");
        assertEquals("medium", args.get(args.indexOf("--effort") + 1));
    }

    @Test
    void anExpiredLoginStopsTheCallAndSaysHowToSignIn() throws Exception {
        GenericAiClient client = client(fakeClaude("{\"type\":\"result\",\"is_error\":true,"
                + "\"result\":\"Failed to authenticate. API Error: 401 OAuth access token is invalid.\"}", 1));

        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        assertNull(result.content);
        assertEquals("http_401", result.modelStatus);
        assertTrue(result.modelNote.contains("claude /login"), result.modelNote);
        assertFalse(new ModelCallFailed(result.modelStatus, result.modelNote).isTransient());
    }

    /** A used-up subscription window is a 429: asked again once, and the meeting pauses if it still fails. */
    @Test
    void aUsedUpSubscriptionCountsAsRateLimited() throws Exception {
        GenericAiClient client = client(fakeClaude("{\"type\":\"result\",\"is_error\":true,"
                + "\"result\":\"Claude AI usage limit reached|1793500000\"}", 1));

        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        assertNull(result.content);
        assertEquals("http_429", result.modelStatus);
        assertTrue(new ModelCallFailed(result.modelStatus, result.modelNote).isTransient());
    }

    @Test
    void aCallStillRunningAtTheCeilingIsStopped() throws Exception {
        GenericAiClient client = client(slowClaude());
        ReflectionTestUtils.setField(client, "claudeCliCeilingMillis", 500L);

        long started = System.nanoTime();
        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        assertNull(result.content);
        assertEquals("timeout_ceiling", result.modelStatus);
        assertTrue((System.nanoTime() - started) / 1_000_000L < 5_000L, "the binary is killed at the ceiling");
    }

    @Test
    void aMissingBinaryIsReportedAndNotAskedAgain() {
        GenericAiClient client = client(dir.resolve("no-such-claude").toString());

        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "system", "prompt", null);

        assertNull(result.content);
        assertEquals("cli_missing", result.modelStatus);
        assertFalse(new ModelCallFailed(result.modelStatus, result.modelNote).isTransient());
    }

    /** Calls the real binary on the user's own subscription; run with CLAUDE_CLI_LIVE=1 (and CLAUDE_CLI_PATH if needed). */
    @Test
    @EnabledIfEnvironmentVariable(named = "CLAUDE_CLI_LIVE", matches = "1")
    void theLocalClaudeAnswersAStrictCall() {
        String binary = System.getenv().getOrDefault("CLAUDE_CLI_PATH",
                System.getProperty("user.home") + "/.local/bin/claude");
        GenericAiClient client = client(binary, System.getenv("CLAUDE_CLI_EFFORT"));

        ChatResult result = client.chatWithEvidenceStrict("claude-sonnet-5-5", "只按用户要求作答。", "只回复两个字：收到", null);

        assertEquals("success", result.modelStatus, result.modelNote);
        assertTrue(result.content.contains("收到"), result.content);
    }

    private GenericAiClient client(String binary) {
        return client(binary, null);
    }

    private GenericAiClient client(String binary, String effort) {
        GenericAiClient client = new GenericAiClient();
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        ReflectionTestUtils.setField(client, "registry", registry);
        ModelEntry entry = new ModelEntry();
        entry.setEnabled(true);
        entry.setModelId("claude-sonnet-5-5");
        entry.setApiFormat("claude-cli");
        entry.setApiUrl(binary);
        entry.setEffort(effort);
        when(registry.getByModelId("claude-sonnet-5-5")).thenReturn(entry);
        return client;
    }

    private String fakeClaude(String reply, int exitCode) throws Exception {
        Files.write(dir.resolve("reply.json"), reply.getBytes(StandardCharsets.UTF_8));
        return script("printf '%s\\n' \"$@\" > '" + dir.resolve("args.txt") + "'\n"
                + "cat > '" + dir.resolve("stdin.txt") + "'\n"
                + "pwd -P > '" + dir.resolve("cwd.txt") + "'\n"
                + "cat '" + dir.resolve("reply.json") + "'\n"
                + "exit " + exitCode + "\n");
    }

    private String slowClaude() throws Exception {
        return script("cat > /dev/null\nsleep 20\necho '{\"is_error\":false,\"result\":\"迟到的答案\"}'\n");
    }

    private String script(String body) throws Exception {
        Path script = dir.resolve("claude");
        Files.write(script, ("#!/bin/sh\n" + body).getBytes(StandardCharsets.UTF_8));
        assertTrue(script.toFile().setExecutable(true));
        return script.toString();
    }

    private List<String> read(String name) throws Exception {
        return Files.readAllLines(dir.resolve(name), StandardCharsets.UTF_8);
    }
}
