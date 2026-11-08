package com.aimeeting.room.service;

import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.entity.AiMeetingTrackingItem;
import com.aimeeting.room.entity.AiMeetingV2Record;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The verdict names the price series it was judged on, instead of always saying forward-adjusted. */
class OutcomePriceCaliberTest {
    private static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");
    private static final long MEETING = 5L;
    private static final JSONObject QUESTION = JSON.parseObject("{\"baseDate\":\"2026-10-16\",\"horizonTradingDays\":2}");

    @Test
    void anAShareIsJudgedOnForwardAdjustedPrices() {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchDailyHistory(eq("300750"), eq("sz"), anyInt())).thenReturn(bars());

        MeetingDomain.OutcomeObservation observed = new StockMeetingDomain(eastmoney, afterTheClose())
                .observeOutcome(JSON.parseObject("{\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}}"), QUESTION);

        assertEquals("东方财富", observed.source);
        assertEquals("东方财富前复权", observed.priceCaliber);
    }

    @Test
    void anUnadjustedHongKongSeriesSaysSo() {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchDailyHistory(eq("09988"), eq("hk"), anyInt())).thenThrow(new IllegalStateException("closed"));
        List<Map<String, Object>> unadjusted = bars();
        for (Map<String, Object> bar : unadjusted) bar.put("adjustment", "none");
        when(eastmoney.fetchTencentDailyHistory(eq("09988"), eq("hk"), anyInt())).thenReturn(unadjusted);

        MeetingDomain.OutcomeObservation observed = new StockMeetingDomain(eastmoney, afterTheClose())
                .observeOutcome(JSON.parseObject("{\"stock\":{\"symbol\":\"09988\",\"market\":\"hk\"}}"), QUESTION);

        assertEquals("腾讯证券（不复权）", observed.priceCaliber);
    }

    @Test
    void aGoldVerdictKeepsTheCaliberAndTheNoteDoesNotSayForwardAdjusted() {
        AiMeetingV2RecordMapper records = mock(AiMeetingV2RecordMapper.class);
        stored(records, RoundtableV2Service.ISSUE_CARD, "{\"priceSeries\":\"XAU\"}");
        stored(records, RoundtableV2Service.OUTCOME, "{\"id\":\"OUTCOME\",\"baseDate\":\"2026-10-16\",\"horizonTradingDays\":2,"
                + "\"sigmaPct\":5,\"options\":[{\"id\":\"A\",\"label\":\"下跌\",\"lowerPct\":null,\"upperPct\":0},"
                + "{\"id\":\"B\",\"label\":\"上涨\",\"lowerPct\":0,\"upperPct\":null}]}");
        stored(records, RoundtableV2Service.RESULT, "{\"outcome\":{\"options\":[{\"id\":\"A\",\"mean\":0.4},{\"id\":\"B\",\"mean\":0.6}]}}");
        when(records.selectByMeetingId(MEETING)).thenReturn(new ArrayList<>());
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchSpotGoldDailyHistory(anyInt())).thenReturn(bars());
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(records,
                List.of(new StockMeetingDomain(eastmoney, afterTheClose()), new GoldMeetingDomain(eastmoney, afterTheClose())));

        ProgramTrackingHandler.Check check = judge.refresh(item());

        assertEquals("success", check.status, check.note);
        assertTrue(check.note.contains("东方财富现货黄金 XAU/USD"), check.note);
        assertFalse(check.note.contains("复权"), check.note);
    }

    @Test
    void aVerdictStoredBeforeTheFieldExistedReadsAsItAlwaysDid() {
        AiMeetingV2RecordMapper records = mock(AiMeetingV2RecordMapper.class);
        stored(records, RoundtableV2OutcomeJudge.OUTCOME_JUDGEMENT, "{\"status\":\"JUDGED\",\"returnPct\":10,"
                + "\"baseDate\":\"2026-10-16\",\"baseClose\":102,\"endDate\":\"2027-01-13\",\"endClose\":112.2,"
                + "\"source\":\"东方财富\",\"observedLabel\":\"上涨\",\"pooled\":{\"rps\":0.14},\"uniform\":{\"rps\":0.15},\"members\":[]}");

        ProgramTrackingHandler.Check check = new RoundtableV2OutcomeJudge(records, List.of()).refresh(item());

        assertTrue(check.note.contains("东方财富前复权"), check.note);
    }

    private static AiMeetingTrackingItem item() {
        AiMeetingTrackingItem item = new AiMeetingTrackingItem();
        item.setMeetingId(MEETING);
        return item;
    }

    private static void stored(AiMeetingV2RecordMapper records, String kind, String payload) {
        AiMeetingV2Record record = new AiMeetingV2Record();
        record.setKind(kind);
        record.setPayload(payload);
        when(records.selectOne(eq(MEETING), eq(kind), anyLong())).thenReturn(record);
    }

    private static Clock afterTheClose() {
        return Clock.fixed(ZonedDateTime.of(LocalDate.of(2026, 10, 21).atTime(20, 0), MARKET).toInstant(), MARKET);
    }

    /** Base 2026-10-16 at 100 (a Friday), then two more bars ending at 110. */
    private static List<Map<String, Object>> bars() {
        List<Map<String, Object>> bars = new ArrayList<>();
        bars.add(bar("2026-10-16", "100"));
        bars.add(bar("2026-10-19", "105"));
        bars.add(bar("2026-10-20", "110"));
        return bars;
    }

    private static Map<String, Object> bar(String date, String close) {
        Map<String, Object> bar = new LinkedHashMap<>();
        bar.put("date", date);
        bar.put("close", new BigDecimal(close));
        return bar;
    }
}
