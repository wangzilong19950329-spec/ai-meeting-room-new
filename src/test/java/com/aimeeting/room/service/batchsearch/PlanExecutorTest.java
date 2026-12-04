package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanExecutorTest {

    private final PlanExecutor at106 = new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), PlanFixtures.goldSource(), PlanFixtures.CUTOFF_106);
    private final PlanExecutor at108 = new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), PlanFixtures.goldSource(), PlanFixtures.CUTOFF_108);

    private static String treasuryPlan(String id, String src, String col, String date) {
        return "{\"id\":\"" + id + "\",\"route\":\"data\",\"inputs\":{\"a\":{\"src\":\"" + src + "\",\"col\":\"" + col
                + "\",\"date\":\"" + date + "\"}},\"formula\":\"a\",\"unit\":\"%\"}";
    }

    private static String goldPlan(String id, String spec) {
        return "{\"id\":\"" + id + "\",\"route\":\"data\",\"inputs\":{\"a\":" + spec + "},\"formula\":\"a\",\"unit\":\"美元/盎司\"}";
    }

    @Test
    void treasuryChangeUsesBothEndpointsAndShowsThemInTheRecipe() {
        PlanResult r = at106.execute(PlanFixtures.plan("617"));
        assertEquals(81.0, r.value(), 1e-9);
        for (String part : new String[]{"2026-06-01", "2.07", "2026-12-01", "2.88", "10 YR"}) {
            assertTrue(r.recipe().contains(part), part + " missing from: " + r.recipe());
        }
        assertEquals("2026-12-01", r.lastDate());
    }

    @Test
    void theCutoffDaysTreasuryValueCountsBecauseItIsTheHalfPastThreeQuote() {
        PlanResult latest = at106.execute(PlanFixtures.plan("627"));
        assertEquals(2.88, latest.value(), 1e-12);
        assertTrue(latest.recipe().contains("2026-12-01"), latest.recipe());

        ZonedDateTime before = ZonedDateTime.of(LocalDateTime.of(2026, 12, 1, 15, 0), PlanFixtures.NEW_YORK);
        PlanExecutor early = new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), PlanFixtures.goldSource(), before);
        assertEquals(2.78, early.execute(PlanFixtures.plan("627")).value(), 1e-12);
    }

    @Test
    void aDateAfterTheCutoffOrWithoutARowFailsInsteadOfBeingReplaced() {
        PlanException late = assertThrows(PlanException.class,
                () -> at106.execute(PlanFixtures.plan(treasuryPlan("1", "treasury_real", "10 YR", "2026-12-02"), "1")));
        assertTrue(late.getMessage().contains("截止"), late.getMessage());

        PlanException weekend = assertThrows(PlanException.class,
                () -> at106.execute(PlanFixtures.plan(treasuryPlan("2", "treasury_real", "10 YR", "2026-11-28"), "2")));
        assertTrue(weekend.getMessage().contains("2026-11-28"), weekend.getMessage());

        assertThrows(PlanException.class,
                () -> at108.execute(PlanFixtures.plan(goldPlan("3", "{\"src\":\"gold\",\"op\":\"close\",\"date\":\"2026-12-03\"}"), "3")));
    }

    @Test
    void goldWindowsFollowTheIncludeEndFlag() {
        PlanResult r = at106.execute(PlanFixtures.plan("704"));
        assertEquals(PlanFixtures.expected().get("704"), r.value(), 1e-9);
        assertTrue(r.recipe().contains("不含当日"), r.recipe());
        assertTrue(r.source().contains("新浪财经现货黄金日K"), r.source());
    }

    @Test
    void invalidOrUnsupportedPlansAreRefusedWithAReason() {
        String[] bad = {
                treasuryPlan("10", "treasury_real", "11 YR", "2026-11-30"),
                treasuryPlan("11", "fred", "DFII10", "2026-11-30"),
                goldPlan("12", "{\"src\":\"gold\",\"op\":\"median\",\"n\":20,\"end\":\"2026-11-30\"}"),
                goldPlan("13", "{\"src\":\"gold\",\"op\":\"mean\",\"end\":\"2026-11-30\"}"),
                goldPlan("14", "{\"src\":\"gold\",\"op\":\"mean\",\"n\":0,\"end\":\"2026-11-30\"}"),
                goldPlan("15", "{\"src\":\"gold\",\"op\":\"close\",\"date\":\"30/11/2026\"}"),
                "{\"id\":\"16\",\"route\":\"data\",\"inputs\":{\"a\":{\"src\":\"gold\",\"op\":\"close\",\"date\":\"2026-11-30\"}},\"formula\":\"a+b\",\"unit\":\"%\"}",
        };
        for (int i = 0; i < bad.length; i++) {
            String id = String.valueOf(10 + i);
            FetchPlan plan = PlanFixtures.plan(bad[i], id);
            PlanException e = assertThrows(PlanException.class, () -> at106.execute(plan), id);
            assertTrue(e.getMessage() != null && !e.getMessage().isBlank(), id);
        }
        // CFTC and BLS plans are valid routes, but this program cannot execute them yet; a search plan is not executable
        assertThrows(PlanException.class, () -> at106.execute(PlanFixtures.plan("623")));
        assertThrows(PlanException.class, () -> at106.execute(PlanFixtures.plan("631")));
        assertThrows(PlanException.class, () -> at106.execute(PlanFixtures.plan("618")));
    }

    @Test
    void sourceFailuresBecomePlanFailures() {
        OfficialSeriesSource broken = new OfficialSeriesSource() {
            @Override
            public String treasuryCsv(boolean real, int year) {
                throw new IllegalStateException("timeout");
            }

            @Override
            public String cftcJson(String dataset, String contract, LocalDate from, LocalDate to) {
                throw new IllegalStateException("timeout");
            }

            @Override
            public String blsJson(String seriesId) {
                throw new IllegalStateException("timeout");
            }
        };
        PlanExecutor noTreasury = new PlanExecutor(broken, PlanFixtures.goldSource(), PlanFixtures.CUTOFF_106);
        assertThrows(PlanException.class, () -> noTreasury.execute(PlanFixtures.plan("617")));

        PlanExecutor noGold = new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), () -> {
            throw new IllegalStateException("EASTMONEY_XAU_UNAVAILABLE");
        }, PlanFixtures.CUTOFF_106);
        assertThrows(PlanException.class, () -> noGold.execute(PlanFixtures.plan("704")));
    }
}
