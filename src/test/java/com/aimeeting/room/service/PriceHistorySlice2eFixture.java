package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Flat padding satisfies the existing volatility window; only the listed returns change the sample. */
final class PriceHistorySlice2eFixture {
    static final List<String> BINS = List.of("A", "B", "C", "D", "E");
    static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");

    private PriceHistorySlice2eFixture() { }

    static List<Map<String, Object>> flatThenReturns(int flatCloses, String... returns) {
        List<BigDecimal> closes = new ArrayList<>();
        BigDecimal close = new BigDecimal("100");
        for (int i = 0; i < flatCloses; i++) closes.add(close);
        for (String change : returns) {
            close = close.multiply(BigDecimal.ONE.add(new BigDecimal(change).movePointLeft(2)));
            closes.add(close);
        }
        return bars(closes);
    }

    static List<Map<String, Object>> longHorizonSample() {
        List<BigDecimal> closes = new ArrayList<>();
        closes.add(new BigDecimal("50"));
        for (int i = 1; i < 401; i++) closes.add(new BigDecimal("100"));
        return bars(closes);
    }

    static List<Map<String, Object>> bars(List<BigDecimal> closes) {
        List<Map<String, Object>> bars = new ArrayList<>();
        LocalDate date = LocalDate.of(2024, 1, 2);
        for (BigDecimal close : closes) {
            Map<String, Object> bar = new LinkedHashMap<>();
            bar.put("date", date.toString());
            bar.put("close", close);
            bars.add(bar);
            do { date = date.plusDays(1); }
            while (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY);
        }
        return bars;
    }

    static JSONObject card(String market, int horizon) {
        JSONObject card = JSON.parseObject("{\"asOf\":\"2026-12-01\",\"priceSeries\":\"XAU\"}");
        card.put("horizonTradingDays", horizon);
        if (!"gold".equals(market)) {
            card.remove("priceSeries");
            card.put("stock", JSON.parseObject("hk".equals(market)
                    ? "{\"symbol\":\"09988\",\"market\":\"hk\"}"
                    : "{\"symbol\":\"300750\",\"market\":\"sz\"}"));
        }
        return card;
    }

    static MeetingDomain domain(String market, List<Map<String, Object>> bars) {
        return domain(market, bars, Clock.fixed(ZonedDateTime.of(2026, 12, 2, 20, 0, 0, 0, MARKET).toInstant(), MARKET));
    }

    static MeetingDomain domain(String market, List<Map<String, Object>> bars, Clock clock) {
        EastmoneyMarketDataService provider = mock(EastmoneyMarketDataService.class);
        if ("gold".equals(market)) {
            when(provider.fetchSpotGoldDailyHistory(anyInt())).thenReturn(bars);
            return new GoldMeetingDomain(provider, clock);
        }
        String symbol = "hk".equals(market) ? "09988" : "300750";
        when(provider.fetchDailyHistory(eq(symbol), eq(market), anyInt())).thenReturn(bars);
        return new StockMeetingDomain(provider, clock);
    }
}
