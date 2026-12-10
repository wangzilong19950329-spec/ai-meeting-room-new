package com.aimeeting.room.service;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * User decisions 2026-12-07: requests name this program, carry no Referer claiming they come from Eastmoney's page,
 * and a Hong Kong daily-bar request that Eastmoney drops falls back to Tencent like A shares already did. Since the
 * honest identifier, Eastmoney's daily kline endpoint dropped every live request.
 */
class EastmoneyDailyKlineFallbackTest {
    private static final String TENCENT_HK = "{\"code\":0,\"msg\":\"\",\"data\":{\"hk09988\":{\"day\":["
            + "[\"2026-12-03\",\"87.050\",\"86.200\",\"87.100\",\"85.250\",\"44001389.000\"],"
            + "[\"2026-12-04\",\"85.300\",\"83.750\",\"86.000\",\"83.500\",\"52001389.000\"]]}}}";

    private final List<Request> seen = new ArrayList<>();

    @Test
    void aHongKongDailyKlineEastmoneyDropsFallsBackToTencentUnadjustedBars() {
        EastmoneyMarketDataService service = serviceWith(chain -> {
            seen.add(chain.request());
            if (chain.request().url().host().equals("push2his.eastmoney.com")) throw new IOException("unexpected end of stream");
            return json(chain.request(), TENCENT_HK);
        });

        List<Map<String, Object>> bars = ReflectionTestUtils.invokeMethod(service, "fetchCanonicalDailyKlines",
                "09988", "hk", 30, null);

        assertEquals(2, bars.size());
        assertEquals("2026-12-04", bars.get(1).get("date"));
        assertEquals(83.75, ((Number) bars.get(1).get("close")).doubleValue(), 1e-9);
        assertEquals("none", bars.get(1).get("adjustment"), "Tencent serves Hong Kong bars unadjusted");
        // Tencent's WAF has refused web.ifzq.gtimg.cn's fqkline path since 2026-12-10; the same interface on
        // ifzq.gtimg.cn served identical bars (user decision to switch, 2026-12-10).
        assertTrue(seen.stream().anyMatch(r -> r.url().host().equals("ifzq.gtimg.cn")
                && r.url().encodedPath().equals("/appstock/app/fqkline/get")));
        assertTrue(seen.stream().noneMatch(r -> r.url().host().equals("web.ifzq.gtimg.cn")));
    }

    @Test
    void marketDataRequestsNameThisProgramAndClaimNoReferringPage() {
        EastmoneyMarketDataService service = serviceWith(chain -> {
            seen.add(chain.request());
            if (chain.request().url().host().equals("push2his.eastmoney.com")) throw new IOException("unexpected end of stream");
            return json(chain.request(), TENCENT_HK);
        });

        ReflectionTestUtils.invokeMethod(service, "fetchCanonicalDailyKlines", "09988", "hk", 30, null);

        assertFalse(seen.isEmpty());
        for (Request request : seen) {
            assertNull(request.header("Referer"), request.url().host());
            assertEquals(HttpIdentity.USER_AGENT, request.header("User-Agent"), request.url().host());
        }
    }

    private static EastmoneyMarketDataService serviceWith(Interceptor interceptor) {
        EastmoneyMarketDataService service = new EastmoneyMarketDataService(mock(StockQuoteService.class));
        ReflectionTestUtils.setField(service, "http", new OkHttpClient.Builder().addInterceptor(interceptor).build());
        return service;
    }

    private static Response json(Request request, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
    }
}
