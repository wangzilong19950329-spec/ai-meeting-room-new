package com.aimeeting.room.service.batchsearch;

import java.util.Objects;

/**
 * Outcome of checking a searched {@link BatchAnswer} against the text of an official page.
 */
public final class PageCheck {

    public enum Result {
        PASS,
        FAIL,
        SKIP
    }

    private final Result result;
    private final String reason;

    public PageCheck(Result result, String reason) {
        this.result = Objects.requireNonNull(result, "result");
        this.reason = reason != null ? reason : "";
    }

    public Result result() {
        return result;
    }

    public String reason() {
        return reason;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PageCheck)) {
            return false;
        }
        PageCheck pageCheck = (PageCheck) o;
        return result == pageCheck.result && Objects.equals(reason, pageCheck.reason);
    }

    @Override
    public int hashCode() {
        return Objects.hash(result, reason);
    }

    @Override
    public String toString() {
        return "PageCheck{result=" + result + ", reason='" + reason + "'}";
    }
}
