package com.aimeeting.room.service;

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
