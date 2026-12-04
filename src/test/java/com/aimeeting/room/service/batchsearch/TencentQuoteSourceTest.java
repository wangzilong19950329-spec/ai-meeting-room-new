package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TencentQuoteSourceTest {

    @Test
    void parsesTencentDailyBarsWithTheirFields() {
        DailySeries s = StockFixtures.alibaba();
        assertEquals("2026-12-04", s.lastDate());
        assertEquals(83.75, s.close("2026-12-04"), 1e-9);
        assertEquals(87304518.0, s.value("volume", "2026-12-04"), 1e-6);
        assertEquals(83.25, s.value("low", "2026-12-04"), 1e-9);
        assertTrue(s.label().contains("阿里巴巴（港股 09988）") && s.label().contains("腾讯证券") && s.label().contains("不复权"), s.label());
        assertTrue(s.describe().contains("volume（成交量，单位股）"), s.describe());
    }

    @Test
    void otherQuotesCarryPriceFieldsOnly() {
        DailySeries hstech = StockFixtures.quotes().daily("hk", "HSTECH");
        assertEquals(3469.14, hstech.close("2026-12-04"), 1e-9);
        assertThrows(PlanException.class, () -> hstech.value("volume", "2026-12-04"));
        assertFalse(hstech.describe().contains("volume"));
    }

    @Test
    void codesFollowTencentsMarketPrefixScheme() {
        assertEquals("hkHSTECH", TencentQuoteSource.code("hk", "HSTECH"));
        assertEquals("sh600519", TencentQuoteSource.code("sh", "600519"));
        assertEquals("sz399001", TencentQuoteSource.code("SZ", "399001"));
        assertEquals("bj430047", TencentQuoteSource.code("bj", "430047"));
        assertThrows(IllegalArgumentException.class, () -> TencentQuoteSource.code("us", "BABA"));
        assertThrows(IllegalArgumentException.class, () -> TencentQuoteSource.code("hk", "HSTECH&x=1"));
        assertFalse(TencentQuoteSource.USER_AGENT.contains("Mozilla"), "the client should not pose as a browser");
    }
}
