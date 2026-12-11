package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An A-share fact base names where its daily bars really came from. Since requests name this program (2026-12-07)
 * Eastmoney's daily kline endpoint drops them, the bundle falls back to Tencent, and the facts computed from those
 * bars were still labelled 东方财富 and 东财前复权日K.
 */
class StockMeetingDomainKlineSourceTest {
    private static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");
    private static final JSONObject CARD = JSON.parseObject("{\"asOf\":\"2026-10-18\",\"horizonTradingDays\":60,"
            + "\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}}");

    @Test
    void factsFromTencentFallbackBarsNameTencentWhileQuoteAndValuationFactsStayEastmoney() {
        MeetingDomain.DomainEvidence evidence = evidence("tencent", "qfq");

        JSONObject close = fact(evidence, "收盘价");
        assertEquals("收盘价（2026-10-16，前复权日K，取自腾讯证券行情接口）", close.getString("question"));
        assertEquals("腾讯证券", close.getString("source"));
        for (String barFact : List.of("近5个交易日涨跌幅", "近20个交易日涨跌幅", "距近60个交易日最高价回撤",
                "收盘价相对MA20偏离", "收盘价相对MA60偏离", "20日历史波动率")) {
            assertEquals("腾讯证券", fact(evidence, barFact).getString("source"), barFact);
        }
        JSONObject sixty = fact(evidence, "近60个交易日涨跌幅（截至 2026-10-16，程序按");
        assertTrue(sixty.getString("question").contains("程序按本股前复权日K计算，日K取自腾讯证券行情接口"), sixty.getString("question"));
        assertEquals("腾讯证券", sixty.getString("source"));
        // Tencent appears only as the data channel, never as whose bars these are (meeting 20261211-090939-hk09988:
        // "程序按腾讯不复权日K计算" was read by all three members as Tencent Holdings' history).
        for (JSONObject f : evidence.facts) {
            String question = f.getString("question");
            assertFalse(question.contains("按腾讯") || question.contains("腾讯前复权") || question.contains("腾讯不复权"), question);
        }
        assertEquals("东方财富", fact(evidence, "当日涨跌幅（2026-10-16）").getString("source"));
        assertEquals("东方财富", fact(evidence, "市盈率TTM").getString("source"));
    }

    @Test
    void unadjustedFallbackBarsAreLabelledUnadjusted() {
        MeetingDomain.DomainEvidence evidence = evidence("tencent", "none");
        assertEquals("收盘价（2026-10-16，不复权日K，取自腾讯证券行情接口）", fact(evidence, "收盘价").getString("question"));
        assertTrue(fact(evidence, "近60个交易日涨跌幅（截至 2026-10-16，程序按").getString("question")
                .contains("程序按本股不复权日K计算，日K取自腾讯证券行情接口"));
    }

    @Test
    void eastmoneyBarsKeepTheirLabels() {
        MeetingDomain.DomainEvidence evidence = evidence("eastmoney", "qfq");
        assertEquals("收盘价（2026-10-16，前复权日K）", fact(evidence, "收盘价").getString("question"));
        assertEquals("东方财富", fact(evidence, "收盘价").getString("source"));
        assertTrue(fact(evidence, "近60个交易日涨跌幅（截至 2026-10-16，程序按").getString("question")
                .contains("程序按本股前复权日K计算，日K取自东方财富行情接口"));
    }

    private static MeetingDomain.DomainEvidence evidence(String provider, String adjustment) {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.buildBundle("300750", "sz", "DAY")).thenReturn(bundle(provider, adjustment));
        when(eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenThrow(new IllegalStateException("closed"));
        when(eastmoney.fetchTencentDailyHistory(eq("300750"), eq("sz"), anyInt())).thenThrow(new IllegalStateException("closed"));
        return new StockMeetingDomain(eastmoney, Clock.fixed(ZonedDateTime.of(LocalDate.of(2026, 10, 18).atTime(20, 0), MARKET)
                .toInstant(), MARKET)).evidence(CARD);
    }

    private static EastmoneyMarketDataService.MarketDataBundle bundle(String provider, String adjustment) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("symbol", "300750");
        payload.put("market", "sz");
        payload.put("stockDetail", Map.of("changePercent", new BigDecimal("1.23"), "marketCap", new BigDecimal("850000000000")));
        payload.put("valuation", Map.of("tradeDate", "2026-10-16", "peTtm", new BigDecimal("22.5"),
                "pePercentile1y", new BigDecimal("35.0"), "pbMrq", new BigDecimal("4.8"), "pbPercentile1y", new BigDecimal("40.0")));
        Map<String, Object> indicators = new LinkedHashMap<>();
        indicators.put("asOfDate", "2026-10-16");
        indicators.put("close", new BigDecimal("180.50"));
        indicators.put("ma60", new BigDecimal("175.00"));
        indicators.put("priceVsMa20Pct", new BigDecimal("2.10"));
        indicators.put("return5Pct", new BigDecimal("-1.20"));
        indicators.put("return20Pct", new BigDecimal("3.40"));
        indicators.put("historicalVolatility20Pct", new BigDecimal("28.50"));
        payload.put("technicalIndicators", indicators);
        List<Map<String, Object>> bars = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            Map<String, Object> bar = new LinkedHashMap<>();
            bar.put("date", "day-" + i);
            bar.put("close", new BigDecimal(150 + i));
            bar.put("high", new BigDecimal(151 + i));
            bars.add(bar);
        }
        bars.get(bars.size() - 1).put("close", new BigDecimal("180.50"));
        payload.put("dailyKline", bars);
        Map<String, Object> dailyKline = new LinkedHashMap<>();
        dailyKline.put("ok", true);
        dailyKline.put("selectedProvider", provider);
        dailyKline.put("adjustment", adjustment);
        dailyKline.put("fallbackUsed", "tencent".equals(provider));
        payload.put("dataQuality", Map.of("sourceStatus", Map.of("dailyKline", dailyKline)));
        return new EastmoneyMarketDataService.MarketDataBundle(payload, List.of(), List.of());
    }

    private static JSONObject fact(MeetingDomain.DomainEvidence evidence, String prefix) {
        for (JSONObject fact : evidence.facts) {
            if (fact.getString("question") != null && fact.getString("question").startsWith(prefix)) return fact;
        }
        throw new AssertionError("no fact starting with " + prefix + ": " + evidence.facts);
    }
}
