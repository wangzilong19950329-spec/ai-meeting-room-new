package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * Final resolved fact produced for a batch research question.
 */
public final class BatchFact {

    private final String questionId;
    private final String tier;
    private final String value;
    private final Double officialValue;
    private final String method;
    private final String note;
    private final String source;
    private final String publishedDate;

    public BatchFact(
            String questionId,
            String tier,
            String value,
            Double officialValue,
            String method,
            String note,
            String source,
            String publishedDate) {
        this.questionId = questionId;
        this.tier = tier;
        this.value = value;
        this.officialValue = officialValue;
        this.method = method;
        this.note = note;
        this.source = source;
        this.publishedDate = publishedDate;
    }

    public String questionId() {
        return questionId;
    }

    public String tier() {
        return tier;
    }

    public String value() {
        return value;
    }

    public Double officialValue() {
        return officialValue;
    }

    public String method() {
        return method;
    }

    public String note() {
        return note;
    }

    public String source() {
        return source;
    }

    public String publishedDate() {
        return publishedDate;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BatchFact)) {
            return false;
        }
        BatchFact batchFact = (BatchFact) o;
        return Objects.equals(questionId, batchFact.questionId)
                && Objects.equals(tier, batchFact.tier)
                && Objects.equals(value, batchFact.value)
                && Objects.equals(officialValue, batchFact.officialValue)
                && Objects.equals(method, batchFact.method)
                && Objects.equals(note, batchFact.note)
                && Objects.equals(source, batchFact.source)
                && Objects.equals(publishedDate, batchFact.publishedDate);
    }

    @Override
    public int hashCode() {
        return Objects.hash(questionId, tier, value, officialValue, method, note, source, publishedDate);
    }

    @Override
    public String toString() {
        return "BatchFact{"
                + "questionId='" + questionId + '\''
                + ", tier='" + tier + '\''
                + ", value='" + value + '\''
                + ", officialValue=" + officialValue
                + ", method='" + method + '\''
                + ", note='" + note + '\''
                + ", source='" + source + '\''
                + ", publishedDate='" + publishedDate + '\''
                + '}';
    }
}
