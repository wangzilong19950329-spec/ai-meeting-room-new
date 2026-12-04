package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BLS plans run only in a live meeting: the API has no release times, so a value counts only when no BLS release
 * moment (08:30 or 10:00 New York time on a weekday) lies between the cutoff and the moment the program fetches.
 */
class BlsExecutionTest {

    private static ZonedDateTime ny(int month, int day, int hour, int minute) {
        return ZonedDateTime.of(LocalDateTime.of(2026, month, day, hour, minute), PlanFixtures.NEW_YORK);
    }

    private static final String QUARTERLY = "{\"status\":\"REQUEST_SUCCEEDED\",\"Results\":{\"series\":[{\"seriesID\":\"CIS2020000000000Q\",\"data\":["
            + "{\"year\":\"2026\",\"period\":\"Q03\",\"value\":\"0.8\",\"latest\":\"true\"},{\"year\":\"2026\",\"period\":\"Q02\",\"value\":\"0.9\"},"
            + "{\"year\":\"2026\",\"period\":\"Q01\",\"value\":\"1.0\"}]}]}}";
    private static final String QUOTA = "{\"status\":\"REQUEST_NOT_PROCESSED\",\"message\":[\"daily threshold reached\"],\"Results\":{}}";

    private static OfficialSeriesSource source() {
        OfficialSeriesSource base = BatchSearchFixtures.stubOfficialSource();
        return new OfficialSeriesSource() {
            @Override
            public String treasuryCsv(boolean real, int year) {
                return base.treasuryCsv(real, year);
            }

            @Override
            public String cftcJson(String dataset, String contract, LocalDate from, LocalDate to) {
                return base.cftcJson(dataset, contract, from, to);
            }

            @Override
            public String blsJson(String seriesId) {
                if ("CIS2020000000000Q".equals(seriesId)) return QUARTERLY;
                if ("QUOTA".equals(seriesId)) return QUOTA;
                return base.blsJson(seriesId);
            }
        };
    }

    private static PlanExecutor executor(ZonedDateTime cutoff, ZonedDateTime now) {
        return new PlanExecutor(source(), PlanFixtures.goldSource(), cutoff, Clock.fixed(now.toInstant(), PlanFixtures.NEW_YORK));
    }

    private static FetchPlan plan(String inputs, String formula) {
        return PlanFixtures.plan("{\"id\":\"b\",\"route\":\"data\",\"inputs\":{" + inputs + "},\"formula\":\"" + formula + "\",\"unit\":\"\"}", "b");
    }

    private static String bls(String series, String period) {
        return "{\"src\":\"bls\",\"series\":\"" + series + "\",\"period\":\"" + period + "\"}";
    }

    @Test
    void aLiveMeetingFetchingBeforeTheNextReleaseUsesTheApiAsItIs() {
        PlanResult r = executor(ny(12, 2, 18, 0), ny(12, 3, 6, 0)).execute(plan("\"a\":" + bls("LNS14000000", "latest"), "a"));
        assertEquals(4.1, r.value(), 1e-12);
        assertTrue(r.recipe().contains("2026-10"), r.recipe());
    }

    @Test
    void aReleaseMomentBetweenCutoffAndFetchRefusesTheValue() {
        PlanException e = assertThrows(PlanException.class,
                () -> executor(ny(12, 2, 18, 0), ny(12, 3, 9, 0)).execute(plan("\"a\":" + bls("LNS14000000", "latest"), "a")));
        assertTrue(e.getMessage().contains("实时"), e.getMessage());
        // a weekend holds no release: Friday 18:00 to Monday 08:00 is fine, Monday 08:31 is not
        assertEquals(4.1, executor(ny(11, 27, 18, 0), ny(11, 30, 8, 0)).execute(plan("\"a\":" + bls("LNS14000000", "latest"), "a")).value(), 1e-12);
        assertThrows(PlanException.class,
                () -> executor(ny(11, 27, 18, 0), ny(11, 30, 8, 31)).execute(plan("\"a\":" + bls("LNS14000000", "latest"), "a")));
        // a replay of an old meeting is refused as well
        assertThrows(PlanException.class,
                () -> executor(ny(12, 1, 18, 0), ny(12, 4, 12, 0)).execute(plan("\"a\":" + bls("LNS14000000", "latest"), "a")));
    }

    @Test
    void periodsLatestEarlierExplicitAndSameAs() {
        PlanExecutor ex = executor(ny(12, 2, 18, 0), ny(12, 2, 19, 0));
        assertEquals(159293 - 159128, ex.execute(plan("\"a\":" + bls("CES0000000001", "latest") + ",\"b\":" + bls("CES0000000001", "latest-1"), "a-b")).value(), 1e-9);
        assertEquals(4.2, ex.execute(plan("\"a\":" + bls("LNS14000000", "2026-09"), "a")).value(), 1e-12);
        assertEquals(159293 / 4.1, ex.execute(plan("\"a\":" + bls("CES0000000001", "latest") + ",\"b\":" + bls("LNS14000000", "same_as:a"), "a/b")).value(), 1e-6);
        assertEquals(0.8, ex.execute(plan("\"a\":" + bls("CIS2020000000000Q", "latest"), "a")).value(), 1e-12);
        assertEquals(0.9, ex.execute(plan("\"a\":" + bls("CIS2020000000000Q", "2026-Q2"), "a")).value(), 1e-12);
    }

    @Test
    void apiErrorsAndUnknownPeriodsAreRefused() {
        PlanExecutor ex = executor(ny(12, 2, 18, 0), ny(12, 2, 19, 0));
        String[] bad = {bls("QUOTA", "latest"), bls("LNS14000000", "2030-01"), bls("LNS14000000", "latest-99"), bls("LNS14000000", "same_as:zz"),
                bls("LNS14000000", "sometime")};
        for (String b : bad) {
            assertThrows(PlanException.class, () -> ex.execute(plan("\"a\":" + b, "a")), b);
        }
        PlanException quota = assertThrows(PlanException.class, () -> ex.execute(plan("\"a\":" + bls("QUOTA", "latest"), "a")));
        assertTrue(quota.getMessage().contains("daily threshold"), quota.getMessage());
    }
}
