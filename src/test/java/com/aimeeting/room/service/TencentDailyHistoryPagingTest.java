package com.aimeeting.room.service;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * Tencent returns at most about 640 A-share daily bars per request (live 2026-12-07: 600519 and 300750 both 641),
 * so a five-year history (1300 bars) is fetched page by page backwards with an end date. Live, the ten days two pages
 * shared had identical forward-adjusted prices, so pages share one adjustment basis and can be joined.
 */
class TencentDailyHistoryPagingTest {
    private static final int CAP = 640;
    private final List<String> params = new ArrayList<>();

    @Test
    void anAShareFiveYearHistoryIsJoinedFromCappedPagesWithoutGapsOrDuplicates() {
        List<LocalDate> days = tradingDays(1600);
        List<Map<String, Object>> bars = service("sh600519", days, CAP).fetchTencentDailyHistory("600519", "sh", 1300);

        assertTrue(bars.size() >= 1300, "bars " + bars.size());
        List<LocalDate> tail = days.subList(days.size() - bars.size(), days.size());
        for (int i = 0; i < bars.size(); i++) {
            assertEquals(tail.get(i).toString(), bars.get(i).get("date"), "bar " + i);
            assertEquals((double) days.indexOf(tail.get(i)), ((Number) bars.get(i).get("close")).doubleValue(), 1e-9);
        }
        assertTrue(params.size() <= 4, "pages " + params);
        assertTrue(params.get(1).contains("," + days.get(days.size() - CAP).minusDays(1) + ","), params.get(1));
    }

    @Test
    void aStockListedForLessThanTheWindowStopsAtItsFirstDay() {
        List<LocalDate> days = tradingDays(900);
        List<Map<String, Object>> bars = service("sz300750", days, CAP).fetchTencentDailyHistory("300750", "sz", 1300);

        assertEquals(900, bars.size());
        assertEquals(days.get(0).toString(), bars.get(0).get("date"));
        assertTrue(params.size() <= 3, "pages " + params);
    }

    @Test
    void aMarketTencentServesInOneRequestIsNotPaged() {
        List<LocalDate> days = tradingDays(1700);
        List<Map<String, Object>> bars = service("hk09988", days, Integer.MAX_VALUE).fetchTencentDailyHistory("09988", "hk", 1300);

        assertTrue(bars.size() >= 1300);
        assertEquals(1, params.size(), params.toString());
    }

    private EastmoneyMarketDataService service(String instrument, List<LocalDate> days, int cap) {
        EastmoneyMarketDataService service = new EastmoneyMarketDataService(mock(StockQuoteService.class));
        ReflectionTestUtils.setField(service, "http", new OkHttpClient.Builder().addInterceptor(chain -> {
            String param = chain.request().url().queryParameter("param");
            params.add(param);
            String[] parts = param.split(",", -1);
            LocalDate end = parts[3].isEmpty() ? null : LocalDate.parse(parts[3]);
            int count = Math.min(Integer.parseInt(parts[4]), cap);
            List<String> rows = new ArrayList<>();
            for (int i = 0; i < days.size(); i++) {
                if (end != null && days.get(i).isAfter(end)) break;
                rows.add("[\"" + days.get(i) + "\",\"" + i + "\",\"" + i + "\",\"" + (i + 1) + "\",\"" + i + "\",\"1000\"]");
            }
            List<String> page = rows.subList(Math.max(0, rows.size() - count), rows.size());
            String key = instrument.startsWith("hk") ? "day" : "qfqday";
            return json(chain.request(), "{\"code\":0,\"data\":{\"" + instrument + "\":{\"" + key + "\":["
                    + String.join(",", page) + "]}}}");
        }).build());
        return service;
    }

    private static List<LocalDate> tradingDays(int n) {
        List<LocalDate> days = new ArrayList<>();
        LocalDate day = LocalDate.of(2019, 1, 2);
        while (days.size() < n) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) days.add(day);
            day = day.plusDays(1);
        }
        return days;
    }

    private static Response json(Request request, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
    }
}
