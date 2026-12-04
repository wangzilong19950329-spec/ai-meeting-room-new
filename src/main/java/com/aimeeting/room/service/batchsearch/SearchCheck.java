package com.aimeeting.room.service.batchsearch;

/**
 * How search answers are checked against their source pages: the pages to read and the model that judges them.
 * {@link #none()} checks nothing, so every found answer stays L.
 */
public final class SearchCheck {

    private static final SearchCheck NONE = new SearchCheck();

    private final PageSource pages;
    private final BatchFinder judge;

    private SearchCheck() {
        this.pages = null;
        this.judge = null;
    }

    public SearchCheck(PageSource pages, BatchFinder judge) {
        if (pages == null || judge == null) throw new IllegalArgumentException("pages and judge are both required");
        this.pages = pages;
        this.judge = judge;
    }

    public static SearchCheck none() {
        return NONE;
    }

    boolean enabled() {
        return pages != null;
    }

    PageSource pages() {
        return pages;
    }

    BatchFinder judge() {
        return judge;
    }
}
