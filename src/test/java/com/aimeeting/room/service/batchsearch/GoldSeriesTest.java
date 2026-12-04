package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GoldSeriesTest {

    // closes 8, 10, 6, 12, 15, 9 on six trading days (returns chosen so the threshold cases are exact in binary)
    private final GoldSeries series = new GoldSeries(
            List.of("2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27", "2026-11-30", "2026-12-01"),
            List.of(8.0, 10.0, 6.0, 12.0, 15.0, 9.0), "测试");

    @Test
    void pointAndLagValues() {
        assertEquals(12.0, series.close("2026-11-27"));
        assertEquals(6.0, series.lag(3, "2026-12-01"));
        assertThrows(PlanException.class, () -> series.close("2026-11-28"));
        assertThrows(PlanException.class, () -> series.lag(6, "2026-12-01"));
    }

    @Test
    void windowsIncludeOrExcludeTheEndDay() {
        assertEquals(12.0, series.mean(3, "2026-12-01", true), 1e-12);
        assertEquals(11.0, series.mean(3, "2026-12-01", false), 1e-12);
        assertEquals(15.0, series.max(3, "2026-12-01", true));
        assertEquals(12.0, series.max(2, "2026-11-30", false));
        assertEquals(6.0, series.min(4, "2026-11-30", true));
        assertThrows(PlanException.class, () -> series.mean(6, "2026-12-01", false));
    }

    @Test
    void volatilityIsTheAnnualisedSampleDeviationOfLogReturns() {
        double[] r = {Math.log(12 / 6.0), Math.log(15 / 12.0), Math.log(9 / 15.0)};
        double mean = (r[0] + r[1] + r[2]) / 3;
        double var = ((r[0] - mean) * (r[0] - mean) + (r[1] - mean) * (r[1] - mean) + (r[2] - mean) * (r[2] - mean)) / 2;
        assertEquals(Math.sqrt(var) * Math.sqrt(252), series.vol(3, "2026-12-01"), 1e-12);
    }

    @Test
    void windowShareCountsRollingReturnsInsideTheSample() {
        // h = 2 windows over the whole range: 6/8-1 = -0.25, 12/10-1 = +0.2, 15/6-1 = +1.5, 9/12-1 = -0.25
        assertEquals(0.5, series.windowShare(2, "2026-11-24", "2026-12-01", "<", -0.2), 1e-12);
        assertEquals(0.5, series.windowShare(2, "2026-11-24", "2026-12-01", "<=", -0.25), 1e-12);
        assertEquals(0.0, series.windowShare(2, "2026-11-24", "2026-12-01", "<", -0.25), 1e-12);
        assertEquals(0.25, series.windowShare(2, "2026-11-24", "2026-12-01", ">", 1.0), 1e-12);
        // a narrower sample keeps only windows whose two ends both lie inside it
        assertEquals(0.5, series.windowShare(2, "2026-11-26", "2026-12-01", ">", 1.0), 1e-12);
        assertThrows(PlanException.class, () -> series.windowShare(2, "2026-11-24", "2026-12-01", "!=", 0.1));
        assertThrows(PlanException.class, () -> series.windowShare(9, "2026-11-24", "2026-12-01", "<", 0.1));
    }

    @Test
    void onlyBarsFinalAtTheCutoffAreKept() {
        // bar D closes about 17:15 New York time; the system counts it from 07:00 Beijing on D+1 (18:00 New York in winter)
        ZonedDateTime at1800 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 18, 0), PlanFixtures.NEW_YORK);
        ZonedDateTime at1700 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 17, 0), PlanFixtures.NEW_YORK);
        assertEquals("2026-11-30", series.settledAt(at1800).lastDate());
        assertEquals("2026-11-27", series.settledAt(at1700).lastDate());
        assertThrows(PlanException.class, () -> series.settledAt(at1800).close("2026-12-01"));
    }
}
