package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Runs the {@code agy} CLI in an isolated empty temporary directory and extracts its JSON response.
 */
public class AgyBatchFinder implements BatchFinder {

    /**
     * The finder only searches. agy (1.5.25) blocks a tool only in the {@code name(*)} form: with bare names Neon ran
     * 184 shell commands in meeting 110, 41 of them with a made-up browser User-Agent or contact e-mail. MCP tools are
     * denied too, since the user's global agy MCP servers start in every session.
     */
    private static final String SETTINGS_JSON = "{\"permissions\":{\"deny\":"
            + "[\"command(*)\",\"read_file(*)\",\"write_file(*)\",\"edit_file(*)\",\"mcp(*)\"]}}";

    private final Path binary;
    private final String model;
    private final Duration timeout;

    public AgyBatchFinder(Path binary, String model, Duration timeout) {
        this.binary = Objects.requireNonNull(binary, "binary");
        this.model = Objects.requireNonNull(model, "model");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    @Override
    public String run(String prompt) {
        Objects.requireNonNull(prompt, "prompt");
        long timeoutSeconds = Math.max(1L, timeout.toSeconds());

        Path workDir;
        try {
            workDir = Files.createTempDirectory("agy-batch-");
        } catch (IOException e) {
            throw new BatchFinderException("Failed to create temp working directory", e);
        }

        Process process = null;
        try {
            List<String> command = List.of(
                    binary.toString(),
                    "--disable-slash-commands",
                    "--settings", SETTINGS_JSON,
                    "--model", model,
                    "--print-timeout", timeoutSeconds + "s",
                    "--output-format", "json",
                    "-p", prompt
            );
            process = new ProcessBuilder(command)
                    .directory(workDir.toFile())
                    .start();
            process.getOutputStream().close();

            StreamGobbler stdoutGobbler = new StreamGobbler(process.getInputStream());
            StreamGobbler stderrGobbler = new StreamGobbler(process.getErrorStream());
            Thread stdoutThread = new Thread(stdoutGobbler, "agy-stdout");
            Thread stderrThread = new Thread(stderrGobbler, "agy-stderr");
            stdoutThread.setDaemon(true);
            stderrThread.setDaemon(true);
            stdoutThread.start();
            stderrThread.start();

            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                destroyProcessTree(process);
                throw new BatchFinderException("agy timed out after " + timeoutSeconds + "s");
            }

            stdoutThread.join(5000);
            stderrThread.join(5000);
            if (stdoutGobbler.error != null) {
                throw new BatchFinderException("Failed reading agy stdout", stdoutGobbler.error);
            }

            String stdout = stdoutGobbler.text;
            String stderr = stderrGobbler.text;
            return parseResponse(stdout, stderr, process.exitValue());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                destroyProcessTree(process);
            }
            throw new BatchFinderException("Interrupted while running agy", e);
        } catch (IOException e) {
            if (process != null) {
                destroyProcessTree(process);
            }
            throw new BatchFinderException("Failed to execute agy", e);
        } finally {
            if (process != null && process.isAlive()) {
                destroyProcessTree(process);
            }
            deleteRecursively(workDir);
        }
    }

    private static String parseResponse(String stdout, String stderr, int exitCode) {
        JSONObject obj = null;
        try {
            obj = JSON.parseObject(stdout);
        } catch (RuntimeException ignored) {
        }
        if (obj == null) {
            throw new BatchFinderException("agy exited with code " + exitCode + ": " + summarize(stdout, stderr));
        }

        String status = obj.getString("status");
        if ("SUCCESS".equals(status)) {
            String response = obj.getString("response");
            if (response == null) {
                throw new BatchFinderException("agy returned SUCCESS without response");
            }
            return response;
        }

        String error = obj.getString("error");
        String detail = error != null && !error.isBlank() ? error : summarize(stdout, stderr);
        throw new BatchFinderException("agy failed with status " + status + ": " + detail);
    }

    private static void destroyProcessTree(Process process) {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (RuntimeException ignored) {
        }
        process.destroyForcibly();
    }

    private static void deleteRecursively(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static String summarize(String stdout, String stderr) {
        String s = (stderr != null && !stderr.isBlank()) ? stderr.trim() : (stdout != null ? stdout.trim() : "");
        return s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }

    private static final class StreamGobbler implements Runnable {
        private final InputStream in;
        private volatile String text = "";
        private volatile IOException error;

        private StreamGobbler(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            try (InputStream stream = in) {
                text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                error = e;
            }
        }
    }
}
