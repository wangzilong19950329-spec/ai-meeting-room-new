package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgyBatchFinderTest {

    @TempDir
    Path tempDir;

    @Test
    void success_recordsArgsAndRunsInEmptyWorkingDir() throws Exception {
        assumePosix();
        Path cwdFile = tempDir.resolve("cwd.txt");
        Path entriesFile = tempDir.resolve("entries.txt");
        Path argsFile = tempDir.resolve("args.txt");

        String okScript = String.join("\n",
                "#!/bin/sh",
                "pwd > '" + cwdFile + "'",
                "ls -A > '" + entriesFile + "'",
                "for arg in \"$@\"; do",
                "  printf '__ARG__\\n%s\\n' \"$arg\" >> '" + argsFile + "'",
                "done",
                "printf '%s\\n' '{\"status\":\"SUCCESS\",\"response\":\"OK-REPLY\"}'",
                "");
        Path script = writeScript("fake-agy-ok.sh", okScript);

        String prompt = "请检索市场数据";
        AgyBatchFinder finder = new AgyBatchFinder(script, "gemini-4-neon-xhigh", Duration.ofSeconds(10));
        assertEquals("OK-REPLY", finder.run(prompt));

        String recordedCwd = Files.readString(cwdFile, StandardCharsets.UTF_8).trim();
        assertNotEquals("", recordedCwd);
        assertNotEquals(Path.of("").toAbsolutePath().toString(), recordedCwd);
        assertNotEquals(Path.of("").toAbsolutePath().toRealPath().toString(), recordedCwd);
        assertTrue(Files.readString(entriesFile, StandardCharsets.UTF_8).trim().isEmpty(),
                "Expected empty working directory");

        List<String> args = parseRecordedArgs(Files.readString(argsFile, StandardCharsets.UTF_8));
        assertTrue(args.contains("--disable-slash-commands"));
        assertHasFlagValue(args, "--model", "gemini-4-neon-xhigh");
        assertHasFlagValue(args, "--print-timeout", "10s");
        assertHasFlagValue(args, "--output-format", "json");
        assertHasFlagValue(args, "-p", prompt);

        int settingsIdx = args.indexOf("--settings");
        assertTrue(settingsIdx >= 0 && settingsIdx + 1 < args.size(), "Missing --settings");
        String settingsArg = args.get(settingsIdx + 1);
        String settingsJson = Files.isRegularFile(Path.of(settingsArg))
                ? Files.readString(Path.of(settingsArg), StandardCharsets.UTF_8)
                : settingsArg;
        Set<String> denied = collectDenyValues(JSON.parse(settingsJson));
        // agy 1.5.25 ignores a bare tool name: "command" let Neon run 184 shell commands in meeting 110 (2026-12-06
        // probe: bare "command" ran `date`, "command(*)" refused it). MCP tools could also act on this machine.
        assertEquals(Set.of("command(*)", "read_file(*)", "write_file(*)", "edit_file(*)", "mcp(*)"), denied);
    }

    @Test
    void errorStatus_throwsBatchFinderExceptionMentioningError() throws Exception {
        assumePosix();
        Path script = writeScript("fake-agy-err.sh",
                "#!/bin/sh\n"
                        + "printf '%s\\n' '{\"status\":\"ERROR\",\"error\":\"quota\"}'\n");

        AgyBatchFinder finder = new AgyBatchFinder(script, "gemini-4-neon-xhigh", Duration.ofSeconds(10));
        BatchFinderException ex = assertThrows(BatchFinderException.class, () -> finder.run("hello"));
        assertTrue(ex.getMessage().contains("quota"), "Expected message to mention quota: " + ex.getMessage());
    }

    @Test
    void timeout_killsProcessAndReturnsQuickly() throws Exception {
        assumePosix();
        Path script = writeScript("fake-agy-slow.sh",
                "#!/bin/sh\n"
                        + "sleep 5\n"
                        + "printf '%s\\n' '{\"status\":\"SUCCESS\",\"response\":\"LATE\"}'\n");

        AgyBatchFinder finder = new AgyBatchFinder(script, "gemini-4-neon-xhigh", Duration.ofSeconds(1));
        long startNanos = System.nanoTime();
        assertThrows(BatchFinderException.class, () -> finder.run("hello"));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        assertTrue(elapsedMs < 4000, "Expected timeout within 4s, took " + elapsedMs + " ms");
    }

    private static void assumePosix() {
        Assumptions.assumeTrue(
                FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
                "POSIX filesystem required for shell script test"
        );
    }

    private Path writeScript(String name, String content) throws IOException {
        Path script = tempDir.resolve(name);
        Files.writeString(script, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return script;
    }

    private static List<String> parseRecordedArgs(String raw) {
        String[] parts = raw.split("__ARG__\\n", -1);
        List<String> args = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            if (part.endsWith("\n")) {
                part = part.substring(0, part.length() - 1);
            }
            args.add(part);
        }
        return args;
    }

    private static void assertHasFlagValue(List<String> args, String flag, String value) {
        int idx = args.indexOf(flag);
        assertTrue(idx >= 0 && idx + 1 < args.size(), "Missing flag " + flag + " in " + args);
        assertEquals(value, args.get(idx + 1), "Unexpected value for " + flag);
    }

    private static Set<String> collectDenyValues(Object node) {
        Set<String> result = new HashSet<>();
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            for (String key : obj.keySet()) {
                Object val = obj.get(key);
                if ("deny".equals(key) && val instanceof JSONArray) {
                    JSONArray arr = (JSONArray) val;
                    for (int i = 0; i < arr.size(); i++) {
                        result.add(arr.getString(i));
                    }
                } else {
                    result.addAll(collectDenyValues(val));
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.size(); i++) {
                result.addAll(collectDenyValues(arr.get(i)));
            }
        }
        return result;
    }
}
