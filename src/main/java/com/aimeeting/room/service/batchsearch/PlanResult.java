package com.aimeeting.room.service.batchsearch;

/** The value a fetch plan produced, with the plain-language recipe shown to the reviewer and kept in the fact note. */
public final class PlanResult {

    private final double value;
    private final String recipe;
    private final String source;
    private final String lastDate;

    PlanResult(double value, String recipe, String source, String lastDate) {
        this.value = value;
        this.recipe = recipe;
        this.source = source;
        this.lastDate = lastDate;
    }

    public double value() {
        return value;
    }

    public String recipe() {
        return recipe;
    }

    public String source() {
        return source;
    }

    /** The latest data date the result depends on. */
    public String lastDate() {
        return lastDate;
    }
}
