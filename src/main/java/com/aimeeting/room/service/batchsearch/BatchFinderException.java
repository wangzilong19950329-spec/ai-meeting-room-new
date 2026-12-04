package com.aimeeting.room.service.batchsearch;

/**
 * Unchecked exception thrown when a {@link BatchFinder} invocation fails or times out.
 */
public class BatchFinderException extends RuntimeException {

    public BatchFinderException(String message) {
        super(message);
    }

    public BatchFinderException(String message, Throwable cause) {
        super(message, cause);
    }
}
