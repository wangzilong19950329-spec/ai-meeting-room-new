package com.aimeeting.room.service;

import com.aimeeting.room.service.batchsearch.AgyBatchFinder;
import com.aimeeting.room.service.batchsearch.BatchFact;
import com.aimeeting.room.service.batchsearch.BatchFinder;
import com.aimeeting.room.service.batchsearch.BatchQuestion;
import com.aimeeting.room.service.batchsearch.BatchResearchService;
import com.aimeeting.room.service.batchsearch.FetcherPageSource;
import com.aimeeting.room.service.batchsearch.PageSource;
import com.aimeeting.room.service.batchsearch.SearchCheck;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Research search through Neon batch search, the default for every meeting since 2026-12-06 (the old reviewed path
 * runs only with AI_MEETING_RESEARCH_SEARCH=reviewed). A batch of questions goes to Neon in one call, through the
 * local agy CLI by default, and the answers come back in the questions' order: L (仅搜索) when found, F (官方原页面核对)
 * when a judge model confirms the number on an official source page, G (查不到) when not found. A failing call is
 * asked once more; a second failure is an outage, never a gap: the caller pauses the meeting and a resume asks the
 * same questions again.
 */
@Slf4j
@Component
public class NeonResearchSearch {

    public static final String ENGINE_NEON = "neon";
    public static final String FINDER_AGY = "agy";
    public static final String FINDER_PROXY = "proxy";
    /** Meetings state their as-of day in Beijing time; that whole day counts, as in the reviewed path. */
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    /** How the search is set up; read from the environment in production. */
    public static final class Settings {
        final String engine;
        final String finder;
        final String agyBinary;
        final String model;
        final Duration timeout;
        final String judgeModel;
        final Duration retryWait;

        public Settings(String engine, String finder, String agyBinary, String model, Duration timeout,
                        String judgeModel, Duration retryWait) {
            this.engine = engine;
            this.finder = finder;
            this.agyBinary = agyBinary;
            this.model = model;
            this.timeout = timeout;
            this.judgeModel = judgeModel;
            this.retryWait = retryWait;
        }
    }

    /** The finder failed twice in a row: an outage the meeting waits out, not an answer. */
    public static final class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Settings settings;
    private final BatchFinder finder;
    private final PageSource pages;
    private final MeetingCallLogService callLog;
    /** A finder handed in (tests) is used as it is, so the agy binary is not checked. */
    private final boolean givenFinder;

    @Autowired
    public NeonResearchSearch(@Value("${AI_MEETING_RESEARCH_SEARCH:neon}") String engine,
                              @Value("${AI_MEETING_RESEARCH_FINDER:agy}") String finder,
                              @Value("${AI_MEETING_AGY_BINARY:${user.home}/.local/bin/agy}") String agyBinary,
                              @Value("${AI_MEETING_RESEARCH_MODEL:gemini-4-neon-xhigh}") String model,
                              @Value("${AI_MEETING_RESEARCH_TIMEOUT_MINUTES:60}") long timeoutMinutes,
                              @Value("${AI_MEETING_RESEARCH_JUDGE_MODEL:claude-sonnet-5-5}") String judgeModel,
                              @Value("${AI_MEETING_RESEARCH_RETRY_WAIT_SECONDS:60}") long retryWaitSeconds,
                              SourceDocumentFetcher fetcher, MeetingCallLogService callLog) {
        this(new Settings(engine, finder, agyBinary, model, Duration.ofMinutes(timeoutMinutes), judgeModel,
                Duration.ofSeconds(retryWaitSeconds)), null, new FetcherPageSource(fetcher), callLog, false);
    }

    /** For tests: this finder answers every batch and these pages serve the page check. */
    public NeonResearchSearch(Settings settings, BatchFinder finder, PageSource pages, MeetingCallLogService callLog) {
        this(settings, Objects.requireNonNull(finder, "finder"), pages, callLog, true);
    }

    private NeonResearchSearch(Settings settings, BatchFinder finder, PageSource pages, MeetingCallLogService callLog,
                               boolean givenFinder) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.finder = finder != null ? finder
                : new AgyBatchFinder(Path.of(text(settings.agyBinary)), text(settings.model), settings.timeout);
        this.pages = pages;
        this.callLog = callLog;
        this.givenFinder = givenFinder;
    }

    public boolean enabled() {
        return ENGINE_NEON.equalsIgnoreCase(text(settings.engine));
    }

    public String finder() {
        return text(settings.finder).toLowerCase(Locale.ROOT);
    }

    /** The registry model that judges found answers against their pages; blank means no page check. */
    public String judgeModel() {
        return text(settings.judgeModel);
    }

    /** Why a meeting cannot search this way, or null when it can. */
    public String configurationProblem() {
        if (!enabled()) return null;
        String kind = finder();
        if (FINDER_PROXY.equals(kind)) return "代理找法还没接入，请把 AI_MEETING_RESEARCH_FINDER 设为 agy";
        if (!FINDER_AGY.equals(kind)) return "找资料方式无效：" + settings.finder + "（只支持 agy 或 proxy）";
        if (givenFinder) return null;
        File binary = new File(text(settings.agyBinary));
        if (binary.isFile() && binary.canExecute()) return null;
        return "找不到可执行的 agy：" + settings.agyBinary;
    }

    /**
     * Searches the questions in one batch and returns one fact per question, in order. The judge, when given, checks
     * found answers against their source pages; without one nothing found is upgraded beyond L.
     *
     * @throws Unavailable when the finder fails twice in a row
     */
    public List<BatchFact> resolve(List<String> questions, String asOf, BatchFinder judge) {
        if (questions == null || questions.isEmpty()) return Collections.emptyList();
        List<BatchQuestion> batch = new ArrayList<>(questions.size());
        for (int i = 0; i < questions.size(); i++) batch.add(new BatchQuestion("Q" + (i + 1), questions.get(i)));
        SearchCheck check = judge == null || pages == null ? SearchCheck.none() : new SearchCheck(pages, judge);
        return BatchResearchService.resolve(batch, this::askWithOneRetry, cutoff(asOf), check);
    }

    /** The end of the card's as-of day in Beijing: information published on that day still counts. */
    static ZonedDateTime cutoff(String asOf) {
        LocalDate day = LocalDate.parse(text(asOf).substring(0, 10));
        return day.plusDays(1).atStartOfDay(BEIJING);
    }

    private String askWithOneRetry(String prompt) {
        try {
            return logged(prompt);
        } catch (RuntimeException first) {
            log.warn("Neon batch search failed ({}), asking again in {} s", first.getMessage(),
                    settings.retryWait.getSeconds());
            pause(settings.retryWait);
            try {
                return logged(prompt);
            } catch (RuntimeException second) {
                throw new Unavailable(firstNonBlank(second.getMessage(), second.getClass().getSimpleName()), second);
            }
        }
    }

    private String logged(String prompt) {
        long start = System.currentTimeMillis();
        try {
            String reply = finder.run(prompt);
            record("ok", start, prompt, reply);
            return reply;
        } catch (RuntimeException failure) {
            record("error", start, prompt, null);
            throw failure;
        }
    }

    private void record(String status, long start, String prompt, String reply) {
        if (callLog == null) return;
        String channel = finder();
        callLog.record(channel, channel + ":" + text(settings.model), System.currentTimeMillis() - start, status,
                null, null, null, prompt.length(), reply == null ? null : reply.length());
    }

    private static void pause(Duration wait) {
        if (wait == null || wait.isZero() || wait.isNegative()) return;
        try {
            Thread.sleep(wait.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unavailable("等待重试时被中断", interrupted);
        }
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
