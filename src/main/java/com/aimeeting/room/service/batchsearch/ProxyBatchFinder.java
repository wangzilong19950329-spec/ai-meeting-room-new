package com.aimeeting.room.service.batchsearch;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Asks Neon through the local proxy one question per call, as the 2026-12-05 replay of meeting 108 did (the proxy's
 * Google search runs inside a single request), several questions at a time, and joins the replies into one batch
 * reply. The batch prompt's rules (time limit, answer format) travel with every question. A failing question is asked
 * once more; a second failure fails the whole batch, so an outage never reads as "not found".
 */
public class ProxyBatchFinder implements BatchFinder {

    /** One single-question prompt in, Neon's reply text out. */
    public interface Call {
        String generate(String prompt);
    }

    private static final Pattern BLOCK = Pattern.compile("【问题 \\d+｜编号 [^】]+】");
    /** Where the answer-format rules start, after the last question (see {@link BatchSearchPrompt}). */
    private static final String FORMAT_RULES = "请严格按以下格式";

    private final Call call;
    private final int parallel;

    public ProxyBatchFinder(Call call, int parallel) {
        this.call = Objects.requireNonNull(call, "call");
        this.parallel = Math.max(1, parallel);
    }

    @Override
    public String run(String prompt) {
        List<Integer> starts = new ArrayList<>();
        Matcher m = BLOCK.matcher(prompt);
        while (m.find()) starts.add(m.start());
        int rules = starts.isEmpty() ? -1 : prompt.indexOf(FORMAT_RULES, starts.get(starts.size() - 1));
        if (starts.size() <= 1 || rules < 0) return ask(prompt);

        String head = prompt.substring(0, starts.get(0));
        String tail = prompt.substring(rules);
        List<String> singles = new ArrayList<>(starts.size());
        for (int i = 0; i < starts.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1) : rules;
            singles.add(head + prompt.substring(starts.get(i), end) + tail);
        }

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(parallel, singles.size()));
        try {
            List<Future<String>> futures = new ArrayList<>(singles.size());
            for (String single : singles) futures.add(pool.submit(() -> ask(single)));
            List<String> replies = new ArrayList<>(singles.size());
            for (Future<String> f : futures) replies.add(f.get());
            return String.join("\n\n", replies);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof BatchFinderException) throw (BatchFinderException) cause;
            throw new BatchFinderException(String.valueOf(cause == null ? failed.getMessage() : cause.getMessage()), cause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new BatchFinderException("interrupted while asking the proxy", interrupted);
        } finally {
            pool.shutdownNow();
        }
    }

    private String ask(String single) {
        try {
            return call.generate(single);
        } catch (RuntimeException first) {
            try {
                return call.generate(single);
            } catch (BatchFinderException second) {
                throw second;
            } catch (RuntimeException second) {
                throw new BatchFinderException(String.valueOf(second.getMessage()), second);
            }
        }
    }
}
