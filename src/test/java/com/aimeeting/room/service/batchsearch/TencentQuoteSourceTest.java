package com.aimeeting.room.service.batchsearch;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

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

    @Test
    void dailyBarsComeFromTheTencentHostThatStillServesThem() {
        // Tencent's WAF has refused web.ifzq.gtimg.cn's fqkline path since 2026-12-10; the same interface on
        // ifzq.gtimg.cn served identical bars (user decision to switch, 2026-12-10).
        List<Request> seen = new ArrayList<>();
        TencentQuoteSource source = new TencentQuoteSource();
        ReflectionTestUtils.setField(source, "client", new OkHttpClient.Builder().addInterceptor(chain -> {
            seen.add(chain.request());
            String body = "{\"code\":0,\"data\":{\"hk09988\":{\"day\":["
                    + "[\"2026-12-03\",\"87.050\",\"86.200\",\"87.100\",\"85.250\",\"44001389.000\"],"
                    + "[\"2026-12-04\",\"85.300\",\"83.750\",\"86.000\",\"83.500\",\"52001389.000\"]]}}}";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
        }).build());

        assertEquals(83.75, source.daily("hk", "09988").close("2026-12-04"), 1e-9);
        assertEquals(1, seen.size());
        assertEquals("ifzq.gtimg.cn", seen.get(0).url().host());
        assertEquals("/appstock/app/fqkline/get", seen.get(0).url().encodedPath());
    }
}
