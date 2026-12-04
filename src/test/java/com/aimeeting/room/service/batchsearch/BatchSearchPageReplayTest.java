package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.SourceDocumentFetcher;
import com.aimeeting.room.service.batchsearch.BatchSearchFixtures.QuestionFixture;
import com.alibaba.fastjson.JSON;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class BatchSearchPageReplayTest {

    private static final String CUTOFF = "2026-12-02 18:00 纽约时间（即 2026-12-03 07:00 北京时间）";

    private static final class BatchResult {
        private final String batch;
        private final double seconds;
        private final double pageCheckSeconds;
        private final List<BatchFact> facts;

        BatchResult(String batch, double seconds, double pageCheckSeconds, List<BatchFact> facts) {
            this.batch = batch;
            this.seconds = seconds;
            this.pageCheckSeconds = pageCheckSeconds;
            this.facts = facts;
        }

        String batch() {
            return batch;
        }

        double seconds() {
            return seconds;
        }

        double pageCheckSeconds() {
            return pageCheckSeconds;
        }

        List<BatchFact> facts() {
            return facts;
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "batchReplay", matches = "true")
    void replaysAll108QuestionsWithOfficialPageCheck() throws Exception {
        Path binary = Path.of(System.getProperty("agyBinary", "/Users/wangzilong/.local/bin/agy"));
        BatchFinder finder = new AgyBatchFinder(binary, "gemini-4-neon-xhigh", Duration.ofSeconds(3600));
        OfficialSeriesSource source = new HttpOfficialSeriesSource();
        PageSource realPages = new FetcherPageSource(new SourceDocumentFetcher());

        List<QuestionFixture> all = BatchSearchFixtures.loadQuestions108();
        Map<String, List<BatchQuestion>> byBatch = new LinkedHashMap<>();
        for (QuestionFixture q : all) {
            byBatch.computeIfAbsent(q.batch(), k -> new ArrayList<>())
                    .add(new BatchQuestion(q.id(), q.text()));
        }

        ExecutorService pool = Executors.newFixedThreadPool(byBatch.size());
        try {
            List<CompletableFuture<BatchResult>> futures = byBatch.entrySet().stream()
                    .map(entry -> CompletableFuture.supplyAsync(() -> {
                        AtomicLong pageNanos = new AtomicLong();
                        PageSource timedPages = url -> {
                            long t0 = System.nanoTime();
                            try {
                                return realPages.text(url);
                            } finally {
                                pageNanos.addAndGet(System.nanoTime() - t0);
                            }
                        };
                        long startNanos = System.nanoTime();
                        List<BatchFact> facts = BatchResearchService.resolve(
                                entry.getValue(), finder, source, CUTOFF, timedPages);
                        double seconds = (System.nanoTime() - startNanos) / 1_000_000_000.0;
                        double pageSeconds = pageNanos.get() / 1_000_000_000.0;
                        return new BatchResult(entry.getKey(), seconds, pageSeconds, facts);
                    }, pool))
                    .collect(Collectors.toList());

            Map<String, Double> batchSeconds = new LinkedHashMap<>();
            Map<String, Double> pageCheckSeconds = new LinkedHashMap<>();
            List<BatchFact> allFacts = new ArrayList<>(all.size());
            for (CompletableFuture<BatchResult> f : futures) {
                BatchResult r = f.join();
                batchSeconds.put(r.batch(), r.seconds());
                pageCheckSeconds.put(r.batch(), r.pageCheckSeconds());
                allFacts.addAll(r.facts());
            }

            Map<String, Object> output = new LinkedHashMap<>();
            output.put("batchSeconds", batchSeconds);
            output.put("pageCheckSeconds", pageCheckSeconds);
            output.put("facts", allFacts.stream().map(BatchSearchPageReplayTest::toMap).collect(Collectors.toList()));

            Path outPath = Path.of("target/batch-replay-pages.json");
            Files.createDirectories(outPath.getParent());
            Files.writeString(outPath, JSON.toJSONString(output, true), StandardCharsets.UTF_8);

            Map<String, BatchFact> byId = allFacts.stream()
                    .collect(Collectors.toMap(BatchFact::questionId, fact -> fact));
            assertEquals(all.size(), allFacts.size());
            for (QuestionFixture q : all) {
                assertNotNull(byId.get(q.id()), "Missing fact for question " + q.id());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static Map<String, Object> toMap(BatchFact fact) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("questionId", fact.questionId());
        map.put("tier", fact.tier());
        map.put("value", fact.value());
        map.put("officialValue", fact.officialValue());
        map.put("method", fact.method());
        map.put("note", fact.note());
        map.put("source", fact.source());
        map.put("publishedDate", fact.publishedDate());
        return map;
    }
}
