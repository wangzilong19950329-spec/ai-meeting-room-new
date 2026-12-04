package com.aimeeting.room.service.batchsearch;

/** A gold meeting's own daily series. */
public interface GoldSeriesSource extends SeriesSource {
    @Override
    GoldSeries load();
}
