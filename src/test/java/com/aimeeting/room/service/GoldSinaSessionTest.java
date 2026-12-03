package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GoldSinaSessionTest extends GoldSinaHttpFixture {
    @ParameterizedTest
    @CsvSource({
            "2026-12-03T06:59:00,2026-12-03,2026-12-01",
            "2026-12-03T07:00:00,2026-12-03,2026-12-02",
            "2026-12-03T09:00:00,2026-12-03,2026-12-02",
            "2026-12-05T06:59:00,2026-12-04,2026-12-03",
            "2026-12-05T07:00:00,2026-12-04,2026-12-04",
            "2026-12-07T00:30:00,2026-12-04,2026-12-04"
    })
    void sinaUsesTheSameSevenAmSessionBoundaryIncludingWeekends(String now, String lastListed, String expectedBase) {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, sina(weekdays(400, lastListed)));

        MeetingDomain.DomainEvidence evidence = gold(now).evidence(card());

        assertNotNull(evidence.outcomeQuestion, evidence.facts.toString());
        assertEquals(expectedBase, evidence.outcomeQuestion.getString("baseDate"));
        assertEquals(expectedBase, closeFact(evidence).getString("period"));
        assertEquals(expectedBase, evidence.outcomeQuestion.getString("historyEndDate"));
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA), requestedSources);
    }

    @Test
    void theRunningBarIsRemovedBeforeTakingTheLast1300SettledBars() {
        List<JSONObject> rows = weekdays(1320, "2026-12-03");
        rows.get(rows.size() - 1).put("close", "99999");
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, sina(rows));

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        JSONObject q = evidence.outcomeQuestion;
        assertNotNull(q, evidence.facts.toString());
        assertEquals("2021-12-09", q.getString("historyStartDate"));
        assertEquals("2026-12-02", q.getString("historyEndDate"));
        assertEquals(1299, q.getIntValue("historySampleCount"));
        assertEquals(0, new BigDecimal("100").compareTo(q.getBigDecimal("baseClose")));
        assertEquals(1.0, q.getJSONObject("historyBins").getDoubleValue("C"), 1e-12);
        assertTrue(reference(evidence).getString("statement").contains("共1300个交易日"));
        assertFalse(reference(evidence).getString("statement").contains("99999"));
    }

    @Test
    void historyBinsAndReferencePercentilesComeFromTheSelectedSinaSample() {
        List<JSONObject> rows = weekdays(252, "2026-12-01");
        rows.set(251, row("2026-12-01", "103"));
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, sina(rows));

        MeetingDomain.DomainEvidence evidence = gold("2026-12-03T09:00:00").evidence(card());

        JSONObject q = evidence.outcomeQuestion;
        assertNotNull(q, evidence.facts.toString());
        assertEquals("2025-12-15", q.getString("historyStartDate"));
        assertEquals("2026-12-01", q.getString("historyEndDate"));
        assertEquals(251, q.getIntValue("historySampleCount"));
        assertEquals(0, new BigDecimal("0.19").compareTo(q.getBigDecimal("sigmaPct")));
        JSONObject bins = q.getJSONObject("historyBins");
        for (String id : List.of("A", "B", "D")) assertEquals(0.0, bins.getDoubleValue(id), 1e-12);
        assertEquals(250.0 / 251, bins.getDoubleValue("C"), 1e-12);
        assertEquals(1.0 / 251, bins.getDoubleValue("E"), 1e-12);
        assertEquals(1.0, bins.values().stream().mapToDouble(v -> ((Number) v).doubleValue()).sum(), 1e-12);
        String text = reference(evidence).getString("statement");
        assertTrue(text.contains("P50 0.00%") && text.contains("上涨占比 0.40%") && text.contains("+3.00%"), text);
    }

    @Test
    void theDocumentedJsonpGuardAndDecimalCloseAreReadWithoutExecutingJavascript() throws Exception {
        serve(SINA, resource("sina-xau-daily.txt"));
        serve(EASTMONEY, eastmoney(List.of(row("2026-11-30", "3600"), row("2026-12-01", "3606.570"))));

        MeetingDomain.OutcomeObservation observed = gold("2026-12-03T06:59:00")
                .observeOutcome(card(), question(SINA, "2026-11-30", 1));

        assertEquals(MeetingDomain.OutcomeObservation.DUE, observed.status);
        assertEquals("2026-12-01", observed.endDate);
        assertEquals(0, new BigDecimal("3606.410").compareTo(observed.endClose));
        assertEquals("新浪财经现货黄金 XAU/USD", observed.priceCaliber);
        assertEquals(List.of(SINA), requestedSources);
    }

    @Test
    void anEntirelyUnsettledSeriesIsUnavailableRatherThanAnEmptyHistory() {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        serve(SINA, sina(List.of(row("2026-12-03", "100"))));

        String reason = gapReason(gold("2026-12-03T09:00:00").evidence(card()));

        assertTrue(reason.contains("SINA_XAU_UNAVAILABLE: "), reason);
        assertFalse(reason.contains("HISTORY_TOO_SHORT"), reason);
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA), requestedSources);
    }
}
