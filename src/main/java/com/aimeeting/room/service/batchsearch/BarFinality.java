package com.aimeeting.room.service.batchsearch;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * When the daily bar of a date becomes final. These are the system's own rules (GoldMeetingDomain and
 * StockMeetingDomain): gold at 07:00 Beijing time on the next day; A-shares (sh, sz, bj) at 15:30 Beijing time; Hong
 * Kong at 16:30 Hong Kong time, after the closing auction.
 */
public interface BarFinality {

    ZonedDateTime finalAt(LocalDate barDate);

    static BarFinality gold() {
        return d -> d.plusDays(1).atTime(7, 0).atZone(ZoneId.of("Asia/Shanghai"));
    }

    static BarFinality market(String market) {
        String m = market == null ? "" : market.trim().toLowerCase(Locale.ROOT);
        switch (m) {
            case "sh":
            case "sz":
            case "bj":
                return d -> d.atTime(15, 30).atZone(ZoneId.of("Asia/Shanghai"));
            case "hk":
                return d -> d.atTime(16, 30).atZone(ZoneId.of("Asia/Hong_Kong"));
            default:
                throw new IllegalArgumentException("no close rule for market " + market + " (only sh, sz, bj, hk)");
        }
    }
}
