package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * What the plan path needs besides the search path: a model that writes fetch plans, a different model that reviews
 * the executed plans, and the meeting's gold series (null when the meeting has none).
 */
public final class PlanPath {

    private final BatchFinder router;
    private final BatchFinder reviewer;
    private final GoldSeriesSource gold;
    private final java.time.Clock clock;

    public PlanPath(BatchFinder router, BatchFinder reviewer, GoldSeriesSource gold) {
        this(router, reviewer, gold, java.time.Clock.systemUTC());
    }

    public PlanPath(BatchFinder router, BatchFinder reviewer, GoldSeriesSource gold, java.time.Clock clock) {
        this.router = Objects.requireNonNull(router, "router");
        this.reviewer = Objects.requireNonNull(reviewer, "reviewer");
        this.gold = gold;
        this.clock = Objects.requireNonNull(clock, "clock");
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

    GoldSeriesSource gold() {
        return gold;
    }
}
