package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailySeriesTest {

    private static DailySeries stock(String market) {
        Map<String, List<Double>> fields = new LinkedHashMap<>();
        fields.put("close", List.of(10.0, 11.0, 9.0, 12.0));
        fields.put("low", List.of(9.5, 10.2, 8.8, 11.1));
        fields.put("volume", List.of(100.0, 300.0, 200.0, 400.0));
        return new DailySeries(List.of("2026-11-25", "2026-11-26", "2026-11-27", "2026-11-30"), fields, "测试股票日线",
                Map.of("volume", "成交量，单位股"), BarFinality.market(market));
    }

    @Test
    void everyOperationWorksOnAnyField() {
        DailySeries s = stock("hk");
        assertEquals(400.0, s.value("volume", "2026-11-30"));
        assertEquals(300.0, s.mean("volume", 3, "2026-11-30", true), 1e-12);
        assertEquals(8.8, s.min("low", 4, "2026-11-30", true));
        assertEquals(300.0, s.lag("volume", 2, "2026-11-30"));
        assertEquals(12.0, s.close("2026-11-30"));
        assertThrows(PlanException.class, () -> s.value("amount", "2026-11-30"));
    }

    @Test
    void aHongKongBarCountsFrom1630AndAShanghaiBarFrom1530() {
        ZonedDateTime hk1600 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 16, 0), StockFixtures.HONG_KONG);
        ZonedDateTime hk1630 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 16, 30), StockFixtures.HONG_KONG);
        assertEquals("2026-11-27", stock("hk").settledAt(hk1600).lastDate());
        assertEquals("2026-11-30", stock("hk").settledAt(hk1630).lastDate());
        ZonedDateTime bj1500 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 15, 0), StockFixtures.HONG_KONG);
        ZonedDateTime bj1530 = ZonedDateTime.of(LocalDateTime.of(2026, 11, 30, 15, 30), StockFixtures.HONG_KONG);
        assertEquals("2026-11-27", stock("sh").settledAt(bj1500).lastDate());
        assertEquals("2026-11-30", stock("sz").settledAt(bj1530).lastDate());
        assertThrows(IllegalArgumentException.class, () -> BarFinality.market("us"));
    }

    @Test
    void theDescriptionNamesTheSeriesItsStartAndItsFields() {
        String d = stock("hk").describe();
        assertTrue(d.startsWith("测试股票日线，2026-11-25 起每个交易日一根；字段："), d);
        assertTrue(d.contains("close、low、volume（成交量，单位股）"), d);
    }

    @Test
    void theGoldSeriesKeepsItsOwnRuleAndDescribesItsCloses() {
        GoldSeries g = PlanFixtures.goldSeries();
        assertTrue(g.describe().contains("close（收盘价）"), g.describe());
        assertEquals("2026-12-02", g.settledAt(PlanFixtures.CUTOFF_108).lastDate());
    }
}
