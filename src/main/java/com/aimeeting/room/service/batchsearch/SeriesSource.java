package com.aimeeting.room.service.batchsearch;

/** Supplies the meeting's own daily series (the one behind facts F-1 and F-2): gold or the meeting's stock. */
public interface SeriesSource {
    DailySeries load();
}
