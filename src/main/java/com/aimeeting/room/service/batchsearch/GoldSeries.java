package com.aimeeting.room.service.batchsearch;

import java.util.List;
import java.util.Map;

/** The meeting's gold daily closes: a daily series with one field, final at 07:00 Beijing time on the next day. */
public final class GoldSeries extends DailySeries {

    public GoldSeries(List<String> dates, List<Double> closes, String label) {
        super(dates, Map.of("close", closes), label, Map.of("close", "收盘价"), BarFinality.gold());
    }
}
