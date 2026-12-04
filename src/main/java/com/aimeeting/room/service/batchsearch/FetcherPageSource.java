package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.SourceDocumentFetcher;

import java.util.Objects;

/**
 * {@link PageSource} backed by {@link SourceDocumentFetcher#fetchText(String)}.
 */
public final class FetcherPageSource implements PageSource {

    private final SourceDocumentFetcher fetcher;

    public FetcherPageSource(SourceDocumentFetcher fetcher) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    }

    @Override
    public String text(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        return fetcher.fetchText(url);
    }
}
