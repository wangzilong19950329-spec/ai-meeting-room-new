package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aimeeting.room.service.PriceHistorySlice2eFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class PriceSeriesHistoryBinsTest {
    @ParameterizedTest(name = "history frequencies: {0}")
    @ValueSource(strings = {"gold", "sz", "hk"})
    void questionStoresAllFiveSharesAndTheReferenceSampleDates(String market) {
        List<Map<String, Object>> bars = flatThenReturns(253, "-2.01", "-2", "-1.01", "-1", "1", "1.01", "2", "2.01");
        MeetingDomain.DomainEvidence evidence = domain(market, bars).evidence(card(market, 1));
        JSONObject question = evidence.outcomeQuestion;

        assertNotNull(question);
        assertEquals(-1, question.getJSONArray("options").getJSONObject(2).getIntValue("lowerPct"));
        assertEquals(2, question.getJSONArray("options").getJSONObject(3).getIntValue("upperPct"));
        // 252 flat returns, then A/B/B/C/C/D/D/E: 260 overlapping windows.
        assertHistory(question, bars, 260, 1, 2, 254, 2, 1);
        JSONObject reference = evidence.facts.stream().filter(f -> f.getBooleanValue("referenceClass")).findFirst().orElseThrow();
        assertTrue(reference.getString("statement").contains("滚动1个交易日"));
        assertTrue(reference.getString("statement").contains("P50 0.00%"));
        assertTrue(reference.getString("statement").contains("上涨占比 1.54%"));
    }

    @ParameterizedTest(name = "full rolling horizon sample: {0}")
    @ValueSource(strings = {"gold", "sz", "hk"})
    void usesEveryOverlappingHorizonWindowNotJustTheVolatilityYear(String market) {
        List<Map<String, Object>> bars = longHorizonSample();
        MeetingDomain.DomainEvidence evidence = domain(market, bars).evidence(card(market, 130));

        // Only the first of 271 windows doubles; the following 270 have zero return.
        assertHistory(evidence.outcomeQuestion, bars, 271, 0, 0, 270, 0, 1);
        String reference = evidence.facts.stream().filter(f -> f.getBooleanValue("referenceClass"))
                .findFirst().orElseThrow().getString("statement");
        assertTrue(reference.contains("滚动130个交易日"), reference);
        assertTrue(reference.contains("上涨占比 0.37%"), reference);
    }

    @ParameterizedTest(name = "historical and realized {0}% => {1}")
    @CsvSource({"-2.0001,A", "-2,B", "-1.9999,B", "-1.0001,B", "-1,C", "-0.9999,C",
            "0.9999,C", "1,C", "1.0001,D", "1.9999,D", "2,D", "2.0001,E"})
    void historicalBoundaryAndItsTwoSidesUseTheRealizedReturnBin(String change, String expectedBin) {
        List<Map<String, Object>> bars = flatThenReturns(251, change);
        JSONObject question = domain("gold", bars).evidence(card("gold", 1)).outcomeQuestion;
        int hit = RoundtableV2OutcomeJudge.bin(question.getJSONArray("options"), Double.parseDouble(change));
        assertEquals(expectedBin, question.getJSONArray("options").getJSONObject(hit).getString("id"));
        int[] counts = {0, 0, 250, 0, 0};
        counts[BINS.indexOf(expectedBin)]++;
        assertHistory(question, bars, 251, counts);
    }

    @Test
    void historyExcludesTheStillMovingGoldBarAndKeepsTheSameSampleAsF2() {
        List<Map<String, Object>> bars = longHorizonSample();
        String movingDate = bars.get(bars.size() - 1).get("date").toString();
        Clock early = Clock.fixed(ZonedDateTime.of(LocalDate.parse(movingDate).plusDays(1).atTime(6, 59), MARKET).toInstant(), MARKET);
        MeetingDomain.DomainEvidence evidence = domain("gold", bars, early).evidence(card("gold", 130));

        List<Map<String, Object>> settled = bars.subList(0, bars.size() - 1);
        assertHistory(evidence.outcomeQuestion, settled, 270, 0, 0, 269, 0, 1);
        String reference = evidence.facts.stream().filter(f -> f.getBooleanValue("referenceClass"))
                .findFirst().orElseThrow().getString("statement");
        assertTrue(reference.contains(settled.get(0).get("date") + " 至 " + settled.get(399).get("date")), reference);
        assertTrue(reference.contains("共400个交易日"), reference);
    }

    @ParameterizedTest(name = "F-2 states the stored shares: {0}")
    @ValueSource(strings = {"gold", "sz", "hk"})
    void referenceFactStatesTheStoredFiveSharesAndTheIndependentWindowCount(String market) {
        List<Map<String, Object>> bars = flatThenReturns(253, "-2.01", "-2", "-1.01", "-1", "1", "1.01", "2", "2.01");
        String reference = referenceStatement(domain(market, bars).evidence(card(market, 1)));

        // 260 one-day windows, A/B/C/D/E = 1/2/254/2/1, at two decimals; one-day windows never share a day.
        assertTrue(reference.contains("按结果题五档：A（跌幅超过2%）0.38%，B（下跌1%–2%）0.77%，C（在±1%以内）97.69%，"
                + "D（上涨1%–2%）0.77%，E（涨幅超过2%）0.38%；滚动窗口共260个，按互不重叠计为260段"), reference);
    }

    @ParameterizedTest(name = "F-2 on a long horizon: {0}")
    @ValueSource(strings = {"gold", "sz", "hk"})
    void longHorizonWindowsOverlapSoFewOfThemAreIndependent(String market) {
        List<Map<String, Object>> bars = longHorizonSample();
        String reference = referenceStatement(domain(market, bars).evidence(card(market, 130)));

        // 401 closes: 271 overlapping 130-day windows (270 flat, 1 doubling), but only 400 / 130 = 3 share no day.
        assertTrue(reference.contains("C（在±1%以内）99.63%") && reference.contains("E（涨幅超过2%）0.37%"), reference);
        assertTrue(reference.contains("滚动窗口共271个，按互不重叠计为3段"), reference);
    }

    /** Meeting 108's OUTCOME as stored on 2026-12-02: 1300 Eastmoney closes, 130-day horizon. */
    @Test
    void meeting108StoredQuestionGivesItsFiveSharesAndNineIndependentWindows() {
        JSONObject question = JSON.parseObject("{\"horizonTradingDays\":130,\"options\":["
                + "{\"id\":\"A\",\"label\":\"跌幅超过31%\",\"upperPct\":-31},"
                + "{\"id\":\"B\",\"label\":\"下跌10%–31%\",\"lowerPct\":-31,\"upperPct\":-10},"
                + "{\"id\":\"C\",\"label\":\"在±10%以内\",\"lowerPct\":-10,\"upperPct\":10},"
                + "{\"id\":\"D\",\"label\":\"上涨10%–31%\",\"lowerPct\":10,\"upperPct\":31},"
                + "{\"id\":\"E\",\"label\":\"涨幅超过31%\",\"lowerPct\":31}],"
                + "\"historyBins\":{\"A\":0.0,\"B\":0.11965811965811966,\"C\":0.33589743589743587,"
                + "\"D\":0.49230769230769234,\"E\":0.05213675213675214},\"historySampleCount\":1170}");

        assertEquals("按结果题五档：A（跌幅超过31%）0.00%，B（下跌10%–31%）11.97%，C（在±10%以内）33.59%，"
                + "D（上涨10%–31%）49.23%，E（涨幅超过31%）5.21%；滚动窗口共1170个，按互不重叠计为9段",
                PriceSeriesOutcome.historyBinsText(question));
    }

    private static String referenceStatement(MeetingDomain.DomainEvidence evidence) {
        return evidence.facts.stream().filter(f -> f.getBooleanValue("referenceClass"))
                .findFirst().orElseThrow().getString("statement");
    }

    static void assertHistory(JSONObject question, List<Map<String, Object>> sample, int count, int... frequencies) {
        assertNotNull(question);
        JSONObject bins = question.getJSONObject("historyBins");
        assertNotNull(bins, "OUTCOME must store historyBins at question time");
        assertEquals(Set.copyOf(BINS), bins.keySet());
        assertEquals(count, question.getIntValue("historySampleCount"), "count rolling returns, not close observations");
        assertEquals(sample.get(0).get("date"), question.getString("historyStartDate"));
        assertEquals(sample.get(sample.size() - 1).get("date"), question.getString("historyEndDate"));
        double sum = 0;
        for (int i = 0; i < BINS.size(); i++) {
            double actual = bins.getDoubleValue(BINS.get(i));
            assertEquals((double) frequencies[i] / count, actual, 1e-12, BINS.get(i));
            sum += actual;
        }
        assertEquals(1, sum, 1e-12, "do not round each frequency to four places before scoring");
    }
}
