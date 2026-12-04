package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;

/**
 * Source for fetching raw official macro and market series data.
 */
public interface OfficialSeriesSource {

    String treasuryCsv(boolean real, int year);

    String cftcJson(String dataset, String contract, LocalDate from, LocalDate to);

    String blsJson(String seriesId);
}
