package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * Parsed structured answer for one question from a batch search reply.
 */
public final class BatchAnswer {

    private final String id;
    private final String value;
    private final String unit;
    private final String period;
    private final String source;
    private final String publishedDate;
    private final String quote;
    private final boolean notFound;
    private final String raw;

    public BatchAnswer(
            String id,
            String value,
            String unit,
            String period,
            String source,
            String publishedDate,
            String quote,
            boolean notFound,
            String raw) {
        this.id = id;
        this.value = value;
        this.unit = unit;
        this.period = period;
        this.source = source;
        this.publishedDate = publishedDate;
        this.quote = quote;
        this.notFound = notFound;
        this.raw = raw;
    }

    public String id() {
        return id;
    }

    public String value() {
        return value;
    }

    public String unit() {
        return unit;
    }

    public String period() {
        return period;
    }

    public String source() {
        return source;
    }

    public String publishedDate() {
        return publishedDate;
    }

    public String quote() {
        return quote;
    }

    public boolean notFound() {
        return notFound;
    }

    public String raw() {
        return raw;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BatchAnswer)) {
            return false;
        }
        BatchAnswer that = (BatchAnswer) o;
        return notFound == that.notFound
                && Objects.equals(id, that.id)
                && Objects.equals(value, that.value)
                && Objects.equals(unit, that.unit)
                && Objects.equals(period, that.period)
                && Objects.equals(source, that.source)
                && Objects.equals(publishedDate, that.publishedDate)
                && Objects.equals(quote, that.quote)
                && Objects.equals(raw, that.raw);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, value, unit, period, source, publishedDate, quote, notFound, raw);
    }

    @Override
    public String toString() {
        return "BatchAnswer{"
                + "id='" + id + '\''
                + ", value='" + value + '\''
                + ", unit='" + unit + '\''
                + ", period='" + period + '\''
                + ", source='" + source + '\''
                + ", publishedDate='" + publishedDate + '\''
                + ", quote='" + quote + '\''
                + ", notFound=" + notFound
                + ", raw='" + raw + '\''
                + '}';
    }
}
