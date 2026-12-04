package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * Outcome of comparing a searched answer against an official series.
 */
public final class Verification {

    public enum Status {
        MATCH,
        MISMATCH,
        UNAVAILABLE
    }

    private final Status status;
    private final Double officialValue;
    private final String note;

    public Verification(Status status, Double officialValue, String note) {
        this.status = status;
        this.officialValue = officialValue;
        this.note = note;
    }

    public Status status() {
        return status;
    }

    public Double officialValue() {
        return officialValue;
    }

    public String note() {
        return note;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Verification)) {
            return false;
        }
        Verification that = (Verification) o;
        return status == that.status
                && Objects.equals(officialValue, that.officialValue)
                && Objects.equals(note, that.note);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, officialValue, note);
    }

    @Override
    public String toString() {
        return "Verification{"
                + "status=" + status
                + ", officialValue=" + officialValue
                + ", note='" + note + '\''
                + '}';
    }
}
