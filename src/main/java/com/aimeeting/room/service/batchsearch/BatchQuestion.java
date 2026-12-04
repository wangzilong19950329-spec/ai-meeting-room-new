package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * A single research question submitted in a batch search request.
 */
public final class BatchQuestion {

    private final String id;
    private final String text;

    public BatchQuestion(String id, String text) {
        this.id = id;
        this.text = text;
    }

    public String id() {
        return id;
    }

    public String text() {
        return text;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BatchQuestion)) {
            return false;
        }
        BatchQuestion that = (BatchQuestion) o;
        return Objects.equals(id, that.id) && Objects.equals(text, that.text);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, text);
    }

    @Override
    public String toString() {
        return "BatchQuestion{id='" + id + "', text='" + text + "'}";
    }
}
