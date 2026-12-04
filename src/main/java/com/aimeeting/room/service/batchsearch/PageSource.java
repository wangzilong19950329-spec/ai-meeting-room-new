package com.aimeeting.room.service.batchsearch;

/**
 * Fetches readable text for an official source URL during batch verification.
 */
@FunctionalInterface
public interface PageSource {

    /**
     * Returns readable text for {@code url}, or {@code null} when the page cannot be read.
     */
    String text(String url);
}
