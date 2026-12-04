package com.aimeeting.room.service.batchsearch;

/** Supplies the meeting's own gold daily series (the one behind facts F-1 and F-2). */
public interface GoldSeriesSource {
    GoldSeries load();
}
