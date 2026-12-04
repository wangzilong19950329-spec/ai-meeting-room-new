package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * What the plan path needs besides the search path: a model that writes fetch plans, a different model that reviews
 * the executed plans, the meeting's own daily series and other quotes.
 */
public final class PlanPath {

    private final BatchFinder router;
    private final BatchFinder reviewer;
    private final SeriesSource series;
    private final QuoteSource quotes;
    private final java.time.Clock clock;

    public PlanPath(BatchFinder router, BatchFinder reviewer, SeriesSource series) {
        this(router, reviewer, series, null, java.time.Clock.systemUTC());
    }

    public PlanPath(BatchFinder router, BatchFinder reviewer, SeriesSource series, java.time.Clock clock) {
        this(router, reviewer, series, null, clock);
    }

    /** The meeting's own daily series (null when it has none), other quotes (null when not wired) and the clock. */
    public PlanPath(BatchFinder router, BatchFinder reviewer, SeriesSource series, QuoteSource quotes, java.time.Clock clock) {
        this.router = Objects.requireNonNull(router, "router");
        this.reviewer = Objects.requireNonNull(reviewer, "reviewer");
        this.series = series;
        this.quotes = quotes;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    SeriesSource series() {
        return series;
    }

    QuoteSource quotes() {
        return quotes;
    }

    java.time.Clock clock() {
        return clock;
    }

    BatchFinder router() {
        return router;
    }

    BatchFinder reviewer() {
        return reviewer;
    }

}
