package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Structured specification for verifying a question against an official data series.
 */
public final class OfficialSeriesQuery {

    public enum Kind {
        TREASURY_REAL,
        TREASURY_NOMINAL,
        TREASURY_BREAKEVEN,
        CFTC_GOLD_MM_LONG,
        CFTC_GOLD_MM_SHORT,
        CFTC_GOLD_MM_NET_CHANGE,
        CFTC_GOLD_MM_NET_SHARE,
        BLS_UNEMPLOYMENT,
        BLS_PAYROLL_CHANGE
    }

    private final Kind kind;
    private final int tenorYears;
    private final LocalDate start;
    private final LocalDate end;

    public OfficialSeriesQuery(Kind kind, int tenorYears, LocalDate start, LocalDate end) {
        this.kind = kind;
        this.tenorYears = tenorYears;
        this.start = start;
        this.end = end;
    }

    public Kind kind() {
        return kind;
    }

    public int tenorYears() {
        return tenorYears;
    }

    public LocalDate start() {
        return start;
    }

    public LocalDate end() {
        return end;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof OfficialSeriesQuery)) {
            return false;
        }
        OfficialSeriesQuery that = (OfficialSeriesQuery) o;
        return tenorYears == that.tenorYears
                && kind == that.kind
                && Objects.equals(start, that.start)
                && Objects.equals(end, that.end);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, tenorYears, start, end);
    }

    @Override
    public String toString() {
        return "OfficialSeriesQuery{"
                + "kind=" + kind
                + ", tenorYears=" + tenorYears
                + ", start=" + start
                + ", end=" + end
                + '}';
    }
}
