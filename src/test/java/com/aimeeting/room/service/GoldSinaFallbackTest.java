package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GoldSinaFallbackTest extends GoldSinaHttpFixture {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void eastmoneySuccessIncludingItsRetryKeepsTodaysFactsAndStoresItsSource(boolean retry) {
        String body = eastmoney(weekdays(252, "2026-12-01"));
        serve(EASTMONEY, retry ? EMPTY_EASTMONEY : body, body);

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        assertNotNull(evidence.outcomeQuestion);
        assertAll(
                () -> assertEquals(EASTMONEY, evidence.outcomeQuestion.getString("priceSource")),
                () -> assertEquals("东方财富现货黄金 XAU/USD", evidence.outcomeQuestion.getString("priceCaliber")),
                () -> assertEquals("东方财富", closeFact(evidence).getString("source")),
                () -> assertEquals("现货黄金收盘价（2026-12-01，XAU/USD 日K）：100.00美元/盎司", closeFact(evidence).getString("statement")),
                () -> assertEquals("历史参照（2025-12-15 至 2026-12-01，共252个交易日，样本期累计涨跌 0.00%；滚动1个交易日涨跌幅，程序按东财现货黄金日K计算）："
                        + "P10 0.00%，P25 0.00%，P50 0.00%，P75 0.00%，P90 0.00%，上涨占比 0.00%"
                        + "；按结果题五档：A（跌幅超过2%）0.00%，B（下跌1%–2%）0.00%，C（在±1%以内）100.00%，"
                        + "D（上涨1%–2%）0.00%，E（涨幅超过2%）0.00%；滚动窗口共251个，按互不重叠计为251段",
                        reference(evidence).getString("statement")),
                () -> assertEquals(retry ? List.of(EASTMONEY, EASTMONEY) : List.of(EASTMONEY), requestedSources));
        assertEquals("122.XAU", requests.get(0).url().queryParameter("secid"));
    }

    @Test
    void twoEmptyEastmoneyResponsesFallBackToSinaWithVisibleSourceAndFailureNotes() {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        List<JSONObject> rows = weekdays(252, "2026-12-01");
        rows.set(251, row("2026-12-01", "3606.410"));
        serve(SINA, sina(rows));

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        assertNotNull(evidence.outcomeQuestion, evidence.facts.toString());
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA), requestedSources);
        assertEquals(SINA, evidence.outcomeQuestion.getString("priceSource"));
        assertEquals("新浪财经现货黄金 XAU/USD", evidence.outcomeQuestion.getString("priceCaliber"));
        assertEquals("3606.41", closeFact(evidence).getString("value"));
        for (JSONObject fact : List.of(closeFact(evidence), reference(evidence))) {
            assertEquals("F", fact.getString("tier"));
            assertEquals("新浪财经", fact.getString("source"));
            assertTrue(fact.getBooleanValue("singleSource"));
            String text = fact.getString("statement");
            assertTrue(text.contains("东方财富") && text.contains("失败") && text.contains("empty_kline"), text);
        }
        assertTrue(reference(evidence).getString("statement").contains("程序按新浪财经现货黄金日K计算"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"connection", "empty-reply"})
    void transportFailuresExhaustExistingEastmoneyRetriesBeforeTheSingleSinaRequest(String failure) {
        if (failure.equals("connection")) disconnect(EASTMONEY);
        else serve(EASTMONEY, "");
        serve(SINA, sina(weekdays(252, "2026-12-01")));

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        assertNotNull(evidence.outcomeQuestion);
        assertEquals(List.of(EASTMONEY, EASTMONEY, EASTMONEY, EASTMONEY, EASTMONEY, EASTMONEY, SINA), requestedSources);
        assertTrue(closeFact(evidence).getString("statement").contains(
                failure.equals("connection") ? "fixture connection closed" : "invalid_json"));
    }

    @Test
    void twoUnavailableProvidersLeaveOneGapContainingBothReasons() {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        failHttp(SINA, 401);

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        assertEquals("EASTMONEY_XAU_UNAVAILABLE: empty_kline; SINA_XAU_UNAVAILABLE: http_401", gapReason(evidence));
        assertEquals(1, evidence.facts.size());
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA), requestedSources);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "var x=([]);", "<html>暂不可用</html>", "var x=([", "var x=({\"error\":401});",
            "var x=([{}]);", "var x=([null]);"})
    void invalidOrEmptySinaBodiesAreSourceFailuresRatherThanShortHistories(String body) {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, body);

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        String reason = gapReason(evidence);
        assertTrue(reason.startsWith("EASTMONEY_XAU_UNAVAILABLE: empty_kline; SINA_XAU_UNAVAILABLE: "), reason);
        assertFalse(reason.endsWith(": "));
        assertFalse(reason.contains("HISTORY_TOO_SHORT"), reason);
        assertEquals(1, evidence.facts.size());
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA), requestedSources);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zero", "negative", "missing-close", "null-close", "not-a-number", "infinite",
            "missing-date", "invalid-date", "duplicate-date", "descending-date", "weekend"})
    void aCorruptRowRejectsTheSeriesWithoutSilentlyChangingItsCalendar(String defect) {
        List<JSONObject> rows = weekdays(252, "2026-12-01");
        JSONObject broken = rows.get(125);
        switch (defect) {
            case "zero": broken.put("close", "0"); break;
            case "negative": broken.put("close", "-1"); break;
            case "missing-close": broken.remove("close"); break;
            case "null-close": broken.put("close", null); break;
            case "not-a-number": broken.put("close", "oops"); break;
            case "infinite": broken.put("close", "Infinity"); break;
            case "missing-date": broken.remove("date"); break;
            case "invalid-date": broken.put("date", "2026-02-30"); break;
            case "duplicate-date": broken.put("date", rows.get(124).getString("date")); break;
            case "descending-date": java.util.Collections.swap(rows, 124, 125); break;
            case "weekend": rows.add(0, row("2025-12-14", "100")); break;
            default: throw new AssertionError(defect);
        }
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, sina(rows));

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        String reason = gapReason(evidence);
        assertTrue(reason.contains("; SINA_XAU_UNAVAILABLE: "), reason);
        assertEquals(1, evidence.facts.size(), "do not publish a close from an invalid series");
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA), requestedSources);
    }

    @Test
    void validButInsufficientEastmoneyHistoryDoesNotTriggerSina() {
        serve(EASTMONEY, eastmoney(weekdays(10, "2026-12-01")));
        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());
        assertTrue(gapReason(evidence).contains("HISTORY_TOO_SHORT: 10 bars"));
        assertEquals("东方财富", closeFact(evidence).getString("source"));
        assertEquals(List.of(EASTMONEY), requestedSources);
    }

    @Test
    void validButInsufficientSinaHistoryKeepsItsCloseAndReportsTheSampleGap() throws Exception {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, resource("sina-xau-daily.txt"));
        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());
        assertTrue(gapReason(evidence).contains("HISTORY_TOO_SHORT: 3 bars"));
        assertEquals("新浪财经", closeFact(evidence).getString("source"));
        assertEquals("3610.00", closeFact(evidence).getString("value"));
    }

    @Test
    void theGoldCardHintAndNonGoldDispatchStayUnchanged() {
        GoldMeetingDomain domain = gold("2026-12-03T09:00:00");
        assertEquals("如果议题是现货黄金（国际金价、伦敦金、XAU）的价格走势，priceSeries 写 \"XAU\"，否则写 null；"
                + "人民币金价（沪金、上海金）不算，具体公司或 ETF 按股票处理。写了 XAU，系统会自动提供最新收盘价和近五年的历史参照，"
                + "并生成“未来 N 个交易日收益率”的结果区间题：取证题不要再问最新金价和历史涨跌分布，"
                + "子问题不要再问金价涨跌方向或幅度，只拆推动走势的驱动因素。", domain.issueCardHint());
        assertEquals("\"priceSeries\":null", domain.issueCardField());
        List<JSONObject> cards = new ArrayList<>();
        cards.add(null);
        cards.add(new JSONObject());
        cards.add(JSON.parseObject("{\"priceSeries\":\"XAG\"}"));
        cards.add(JSON.parseObject("{\"priceSeries\":\"XAU\",\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}}"));
        for (JSONObject card : cards) {
            assertFalse(domain.appliesTo(card));
            assertNull(domain.observeOutcome(card, question(SINA, "2026-12-01", 1)));
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void stockExpiryStillUsesItsTencentFallbackAndNeverSina() {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(TENCENT, "{\"data\":{\"sz300750\":{\"qfqday\":[[\"2026-11-30\",\"100\",\"100\",\"100\",\"100\",\"1\"],"
                + "[\"2026-12-01\",\"103\",\"103\",\"103\",\"103\",\"1\"]]}}}");
        MeetingDomain.OutcomeObservation observed = new StockMeetingDomain(data, at("2026-12-03T09:00:00"))
                .observeOutcome(JSON.parseObject("{\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}}"), question(null, "2026-11-30", 1));
        assertEquals(MeetingDomain.OutcomeObservation.DUE, observed.status);
        assertEquals("腾讯证券前复权", observed.priceCaliber);
        // Since 2026-12-07 Tencent is asked for one earlier page when a reply is shorter than the window.
        assertEquals(List.of(EASTMONEY, EASTMONEY), requestedSources.subList(0, 2));
        assertTrue(requestedSources.size() > 2 && requestedSources.subList(2, requestedSources.size()).stream()
                .allMatch(TENCENT::equals), requestedSources.toString());
    }
}
