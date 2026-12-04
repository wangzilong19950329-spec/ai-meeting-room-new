package com.aimeeting.room.service.batchsearch;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CFTC plans for any dataset and contract, on rows saved from the public API with their real release times
 * (":created_at"; the 2026-11-24 report was released 2026-11-30 15:30 New York time after Thanksgiving).
 */
class CftcExecutionTest {

    private static final ZonedDateTime NOV_27_1800 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 27, 18, 0), PlanFixtures.NEW_YORK);

    private static PlanExecutor at(ZonedDateTime cutoff) {
        return new PlanExecutor(BatchSearchFixtures.stubOfficialSource(), PlanFixtures.goldSource(), cutoff);
    }

    private static String spec(String dataset, String contract, String field, String date) {
        return "{\"src\":\"cftc\",\"dataset\":\"" + dataset + "\",\"contract\":\"" + contract + "\",\"field\":\"" + field + "\",\"date\":\"" + date + "\"}";
    }

    private static FetchPlan plan(String id, String inputs, String formula) {
        return PlanFixtures.plan("{\"id\":\"" + id + "\",\"route\":\"data\",\"inputs\":{" + inputs + "},\"formula\":\"" + formula + "\",\"unit\":\"张\"}", id);
    }

    private static double saved(String file, String date, String field) {
        JSONArray rows = JSON.parseArray(BatchSearchFixtures.read("cftc/" + file));
        for (int i = 0; i < rows.size(); i++) {
            JSONObject r = rows.getJSONObject(i);
            if (r.getString("report_date_as_yyyy_mm_dd").startsWith(date)) return r.getDoubleValue(field);
        }
        throw new IllegalArgumentException(date);
    }

    private static final String L = "m_money_positions_long_all", S = "m_money_positions_short_all";

    private static FetchPlan netChange(String from, String to) {
        return plan("net", "\"l1\":" + spec("disaggregated", "088691", L, from) + ",\"s1\":" + spec("disaggregated", "088691", S, from)
                + ",\"l2\":" + spec("disaggregated", "088691", L, to) + ",\"s2\":" + spec("disaggregated", "088691", S, to), "(l2-s2)-(l1-s1)");
    }

    @Test
    void managedMoneyNetChangeOnTwoReportsPublishedBeforeTheCutoff() {
        PlanResult r = at(PlanFixtures.CUTOFF_106).execute(netChange("2026-10-27", "2026-11-24"));
        assertEquals(-4151.0, r.value(), 1e-9);
        assertTrue(r.recipe().contains("GOLD - COMMODITY EXCHANGE INC."), r.recipe());
        assertTrue(r.recipe().contains("2026-11-30 15:30"), "release time missing: " + r.recipe());
        assertEquals("2026-11-24", r.lastDate());
    }

    @Test
    void aReportReleasedAfterTheCutoffIsNotUsed() {
        PlanException e = assertThrows(PlanException.class, () -> at(NOV_27_1800).execute(netChange("2026-10-27", "2026-11-24")));
        assertTrue(e.getMessage().contains("2026-11-24") && e.getMessage().contains("发布"), e.getMessage());
        // "latest" at that cutoff is the 2026-11-17 report, released 2026-11-20
        PlanResult latest = at(NOV_27_1800).execute(plan("l", "\"a\":" + spec("disaggregated", "088691", L, "latest"), "a"));
        assertEquals(saved("disaggregated-088691.json", "2026-11-17", L), latest.value(), 1e-9);
        assertTrue(latest.recipe().contains("2026-11-17"), latest.recipe());
    }

    @Test
    void anyDatasetAndContractNotOnlyGold() {
        PlanResult r = at(PlanFixtures.CUTOFF_108).execute(plan("t", "\"a\":" + spec("tff", "098662", "lev_money_positions_long", "latest"), "a"));
        assertEquals(saved("tff-098662.json", "2026-11-24", "lev_money_positions_long"), r.value(), 1e-9);
        assertTrue(r.recipe().contains("USD INDEX"), r.recipe());
        PlanResult legacy = at(PlanFixtures.CUTOFF_108).execute(plan("g", "\"a\":" + spec("legacy", "088691", "noncomm_positions_long_all", "2026-11-24"), "a"));
        assertEquals(saved("legacy-088691.json", "2026-11-24", "noncomm_positions_long_all"), legacy.value(), 1e-9);
    }

    @Test
    void badDatasetsContractsFieldsAndDatesAreRefused() {
        PlanExecutor ex = at(PlanFixtures.CUTOFF_106);
        String[] bad = {
                spec("cot", "088691", L, "2026-11-24"),                              // unknown dataset
                spec("disaggregated", "999999", L, "2026-11-24"),                    // contract with no rows
                spec("disaggregated", "088691", "m_money_positions_net", "2026-11-24"), // no such field
                spec("disaggregated", "088691", "market_and_exchange_names", "2026-11-24"), // not a number
                spec("disaggregated", "088691", L, "2026-11-25"),                    // not a report date
                "{\"src\":\"cftc\",\"dataset\":\"disaggregated\",\"field\":\"" + L + "\",\"date\":\"2026-11-24\"}", // no contract
        };
        for (int i = 0; i < bad.length; i++) {
            FetchPlan p = plan("b" + i, "\"a\":" + bad[i], "a");
            assertThrows(PlanException.class, () -> ex.execute(p), bad[i]);
        }
    }

    @Test
    void theDatasetNamesMapToTheCftcApiDatasets() {
        assertEquals("72hh-3qpy", HttpOfficialSeriesSource.cftcDataset("disaggregated"));
        assertEquals("gpe5-46if", HttpOfficialSeriesSource.cftcDataset("tff"));
        assertEquals("6dca-aqww", HttpOfficialSeriesSource.cftcDataset("legacy"));
        assertThrows(IllegalArgumentException.class, () -> HttpOfficialSeriesSource.cftcDataset("cot"));
        assertTrue(!HttpOfficialSeriesSource.USER_AGENT.contains("Mozilla"), "the client should not pose as a browser");
    }
}
