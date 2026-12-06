package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.service.batchsearch.AgyBatchFinder;
import com.aimeeting.room.service.batchsearch.BatchFact;
import com.aimeeting.room.service.batchsearch.BatchFinder;
import com.aimeeting.room.service.batchsearch.BatchFinderException;
import com.aimeeting.room.service.batchsearch.BatchQuestion;
import com.aimeeting.room.service.batchsearch.BatchResearchService;
import com.aimeeting.room.service.batchsearch.FetcherPageSource;
import com.aimeeting.room.service.batchsearch.HttpOfficialSeriesSource;
import com.aimeeting.room.service.batchsearch.OfficialSeriesSource;
import com.aimeeting.room.service.batchsearch.PageSource;
import com.aimeeting.room.service.batchsearch.PlanPath;
import com.aimeeting.room.service.batchsearch.ProxyBatchFinder;
import com.aimeeting.room.service.batchsearch.ProxyGenerateContent;
import com.aimeeting.room.service.batchsearch.QuoteSource;
import com.aimeeting.room.service.batchsearch.SearchCheck;
import com.aimeeting.room.service.batchsearch.SeriesSource;
import com.aimeeting.room.service.batchsearch.TencentQuoteSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Path;
import java.time.Clock;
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
 * runs only with AI_MEETING_RESEARCH_SEARCH=reviewed). A batch of questions first meets the plan path when the meeting
 * gives one: a router model writes a fetch plan per question, the program computes what it can from the meeting's own
 * series, official data and quotes, and a reviewer of another vendor must agree before a result is F (程序取数计算).
 * The rest goes to Neon in one batch, through the local agy CLI by default (AI_MEETING_RESEARCH_FINDER=proxy asks the
 * registry's Neon entry behind the local proxy instead, one question per call): L (仅搜索) when found, F (官方原页面核对)
 * when a judge model confirms the number on an official source page, G (查不到) when not found. A failing search call
 * is asked once more; a second failure is an outage, never a gap: the caller pauses the meeting and a resume asks the
 * same questions again.
 */
@Slf4j
@Component
public class NeonResearchSearch {

    public static final String ENGINE_NEON = "neon";
    public static final String FINDER_AGY = "agy";
    public static final String FINDER_PROXY = "proxy";
    /** The plan router whose routing was validated (458 questions, 2026-12-04/05) is Sonnet. */
    static final String DEFAULT_ROUTER_MODEL = "claude-sonnet-5-5";
    /** The plan reviewer must be another vendor's model than the router, so shared misreadings are caught. */
    static final String DEFAULT_REVIEWER_MODEL = "gemini-4-neon-xhigh";
    /** The proxy replay of meeting 108 (2026-12-05) ran four questions at a time; its single questions took 45–130 s. */
    static final int DEFAULT_PROXY_PARALLEL = 4;
    static final Duration DEFAULT_PROXY_TIMEOUT = Duration.ofMinutes(10);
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
        final String routerModel;
        final String reviewerModel;
        /** The registry entry (id or model id) of Neon behind the local proxy, how many questions run at once, per-question limit. */
        final String proxyModel;
        final int proxyParallel;
        final Duration proxyTimeout;

        public Settings(String engine, String finder, String agyBinary, String model, Duration timeout,
                        String judgeModel, Duration retryWait, String routerModel, String reviewerModel) {
            this(engine, finder, agyBinary, model, timeout, judgeModel, retryWait, routerModel, reviewerModel,
                    model, DEFAULT_PROXY_PARALLEL, DEFAULT_PROXY_TIMEOUT);
        }

        private Settings(String engine, String finder, String agyBinary, String model, Duration timeout,
                         String judgeModel, Duration retryWait, String routerModel, String reviewerModel,
                         String proxyModel, int proxyParallel, Duration proxyTimeout) {
            this.engine = engine;
            this.finder = finder;
            this.agyBinary = agyBinary;
            this.model = model;
            this.timeout = timeout;
            this.judgeModel = judgeModel;
            this.retryWait = retryWait;
            this.routerModel = routerModel;
            this.reviewerModel = reviewerModel;
            this.proxyModel = proxyModel;
            this.proxyParallel = proxyParallel;
            this.proxyTimeout = proxyTimeout;
        }

        /** The same settings with the proxy finder's registry entry, parallel questions and per-question limit. */
        public Settings withProxy(String proxyModel, int parallel, Duration perQuestion) {
            return new Settings(engine, finder, agyBinary, model, timeout, judgeModel, retryWait, routerModel,
                    reviewerModel, proxyModel, parallel, perQuestion);
        }

        /** Without a router or reviewer: search only. */
        public Settings(String engine, String finder, String agyBinary, String model, Duration timeout,
                        String judgeModel, Duration retryWait) {
            this(engine, finder, agyBinary, model, timeout, judgeModel, retryWait, "", "");
        }
    }

    /** The meeting's side of the plan path: its router and reviewer calls and its own daily series (may be null). */
    public static final class Plan {
        final BatchFinder router;
        final BatchFinder reviewer;
        final SeriesSource series;

        public Plan(BatchFinder router, BatchFinder reviewer, SeriesSource series) {
            this.router = Objects.requireNonNull(router, "router");
            this.reviewer = Objects.requireNonNull(reviewer, "reviewer");
            this.series = series;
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
    private final OfficialSeriesSource official;
    private final QuoteSource quotes;
    private final Clock clock;
    private final MeetingCallLogService callLog;
    private final ModelRegistryStore registry;
    /** The proxy call for the registry entry last read, kept while its address, model and key stay the same. */
    private ProxyGenerateContent proxyCall;
    private String proxyKey;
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
                              @Value("${AI_MEETING_RESEARCH_ROUTER_MODEL:" + DEFAULT_ROUTER_MODEL + "}") String routerModel,
                              @Value("${AI_MEETING_RESEARCH_REVIEWER_MODEL:" + DEFAULT_REVIEWER_MODEL + "}") String reviewerModel,
                              @Value("${AI_MEETING_RESEARCH_PROXY_MODEL:gemini-4-neon-xhigh}") String proxyModel,
                              @Value("${AI_MEETING_RESEARCH_PROXY_PARALLEL:4}") int proxyParallel,
                              @Value("${AI_MEETING_RESEARCH_PROXY_TIMEOUT_MINUTES:10}") long proxyTimeoutMinutes,
                              SourceDocumentFetcher fetcher, MeetingCallLogService callLog, ModelRegistryStore registry) {
        this(new Settings(engine, finder, agyBinary, model, Duration.ofMinutes(timeoutMinutes), judgeModel,
                        Duration.ofSeconds(retryWaitSeconds), routerModel, reviewerModel)
                        .withProxy(proxyModel, proxyParallel, Duration.ofMinutes(proxyTimeoutMinutes)),
                fetcher, callLog, registry);
    }

    /** As the environment would build it, with the default router, reviewer and proxy settings and no registry. */
    public NeonResearchSearch(String engine, String finder, String agyBinary, String model, long timeoutMinutes,
                              String judgeModel, long retryWaitSeconds, SourceDocumentFetcher fetcher,
                              MeetingCallLogService callLog) {
        this(new Settings(engine, finder, agyBinary, model, Duration.ofMinutes(timeoutMinutes), judgeModel,
                Duration.ofSeconds(retryWaitSeconds), DEFAULT_ROUTER_MODEL, DEFAULT_REVIEWER_MODEL), fetcher, callLog, null);
    }

    /** The finder the settings name (agy or the proxy), the fetched pages, official data and Tencent quotes. */
    public NeonResearchSearch(Settings settings, SourceDocumentFetcher fetcher, MeetingCallLogService callLog,
                              ModelRegistryStore registry) {
        this(settings, null, new FetcherPageSource(fetcher), new HttpOfficialSeriesSource(), new TencentQuoteSource(),
                Clock.systemUTC(), callLog, registry, false);
    }

    /** For tests: this finder answers every batch and these pages serve the page check; no plan sources. */
    public NeonResearchSearch(Settings settings, BatchFinder finder, PageSource pages, MeetingCallLogService callLog) {
        this(settings, finder, pages, null, null, Clock.systemUTC(), callLog);
    }

    /** For tests: also the official data and quotes the plan path reads. */
    public NeonResearchSearch(Settings settings, BatchFinder finder, PageSource pages, OfficialSeriesSource official,
                              QuoteSource quotes, MeetingCallLogService callLog) {
        this(settings, finder, pages, official, quotes, Clock.systemUTC(), callLog);
    }

    /** For tests: and the clock that caps the cutoff. */
    public NeonResearchSearch(Settings settings, BatchFinder finder, PageSource pages, OfficialSeriesSource official,
                              QuoteSource quotes, Clock clock, MeetingCallLogService callLog) {
        this(settings, Objects.requireNonNull(finder, "finder"), pages, official, quotes, clock, callLog, null, true);
    }

    private NeonResearchSearch(Settings settings, BatchFinder finder, PageSource pages, OfficialSeriesSource official,
                               QuoteSource quotes, Clock clock, MeetingCallLogService callLog,
                               ModelRegistryStore registry, boolean givenFinder) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.registry = registry;
        if (finder != null) {
            this.finder = finder;
        } else if (FINDER_PROXY.equals(text(settings.finder).toLowerCase(Locale.ROOT))) {
            this.finder = new ProxyBatchFinder(this::askProxy, settings.proxyParallel);
        } else {
            this.finder = new AgyBatchFinder(Path.of(text(settings.agyBinary)), text(settings.model), settings.timeout);
        }
        this.pages = pages;
        this.official = official;
        this.quotes = quotes;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.callLog = callLog;
        this.givenFinder = givenFinder;
    }

    /** One question through the proxy; the registry entry is read at each call, so a changed key or address applies. */
    private String askProxy(String prompt) {
        ModelEntry entry = proxyEntry();
        if (entry == null) throw new BatchFinderException("模型注册表里找不到代理条目：" + text(settings.proxyModel));
        ProxyGenerateContent call;
        synchronized (this) {
            String key = entry.getApiUrl() + "|" + entry.getModelId() + "|" + entry.getApiKey();
            if (!key.equals(proxyKey)) {
                proxyCall = new ProxyGenerateContent(entry.getApiUrl(), entry.getModelId(), entry.getApiKey(),
                        settings.proxyTimeout);
                proxyKey = key;
            }
            call = proxyCall;
        }
        return call.generate(prompt);
    }

    private ModelEntry proxyEntry() {
        if (registry == null) return null;
        ModelEntry entry = registry.getByModelId(text(settings.proxyModel));
        return entry == null || text(entry.getApiUrl()).isEmpty() ? null : entry;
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

    /** The registry model that writes fetch plans; blank (or no reviewer) means search only. */
    public String routerModel() {
        return text(settings.routerModel);
    }

    /** The registry model that must agree with each executed recipe. */
    public String reviewerModel() {
        return text(settings.reviewerModel);
    }

    /** Why a meeting cannot search this way, or null when it can. */
    public String configurationProblem() {
        if (!enabled()) return null;
        String kind = finder();
        if (FINDER_PROXY.equals(kind)) {
            if (givenFinder || proxyEntry() != null) return null;
            return "代理找法需要模型注册表里的 Neon 代理条目：" + text(settings.proxyModel);
        }
        if (!FINDER_AGY.equals(kind)) return "找资料方式无效：" + settings.finder + "（只支持 agy 或 proxy）";
        if (givenFinder) return null;
        File binary = new File(text(settings.agyBinary));
        if (binary.isFile() && binary.canExecute()) return null;
        return "找不到可执行的 agy：" + settings.agyBinary;
    }

    /** Search only; see {@link #resolve(List, String, BatchFinder, Plan)}. */
    public List<BatchFact> resolve(List<String> questions, String asOf, BatchFinder judge) {
        return resolve(questions, asOf, judge, null);
    }

    /**
     * Answers the questions and returns one fact per question, in order. With a plan the program first computes what
     * it can; the rest is searched in one batch. The judge, when given, checks found answers against their source
     * pages; without one nothing found is upgraded beyond L.
     *
     * @throws Unavailable when the search call fails twice in a row
     */
    public List<BatchFact> resolve(List<String> questions, String asOf, BatchFinder judge, Plan plan) {
        if (questions == null || questions.isEmpty()) return Collections.emptyList();
        List<BatchQuestion> batch = new ArrayList<>(questions.size());
        for (int i = 0; i < questions.size(); i++) batch.add(new BatchQuestion("Q" + (i + 1), questions.get(i)));
        SearchCheck check = judge == null || pages == null ? SearchCheck.none() : new SearchCheck(pages, judge);
        ZonedDateTime cutoff = cutoff(asOf);
        if (plan == null || official == null) {
            return BatchResearchService.resolve(batch, this::askWithOneRetry, cutoff, check);
        }
        PlanPath path = new PlanPath(plan.router, plan.reviewer, plan.series, quotes, clock);
        return BatchResearchService.resolve(batch, this::askWithOneRetry, official, cutoff, check, path);
    }

    /**
     * The end of the card's as-of day in Beijing (information published that day still counts), but never later than
     * now: a running session's bar must not count as a close.
     */
    ZonedDateTime cutoff(String asOf) {
        LocalDate day = LocalDate.parse(text(asOf).substring(0, 10));
        ZonedDateTime endOfDay = day.plusDays(1).atStartOfDay(BEIJING);
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(BEIJING);
        return now.isBefore(endOfDay) ? now : endOfDay;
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
