package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spot gold (Eastmoney 122.XAU): a gold topic gets the same program-built outcome question as a stock. The daily
 * bar dated D runs until the small hours of D+1 Beijing time, so it counts only from 07:00 on D+1.
 */
class GoldMeetingDomainTest {
    private static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");
    private static final JSONObject CARD = JSON.parseObject(
            "{\"asOf\":\"2026-11-09\",\"horizonTradingDays\":60,\"priceSeries\":\"XAU\"}");
    /** A Monday. */
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 9);
    private static final LocalDate FRIDAY = LocalDate.of(2026, 11, 6);

    // ---- the issue card ----

    @Test
    void onlyTheWhitelistedSeriesIsKeptFromTheModeratorsCard() {
        GoldMeetingDomain domain = domainAt(MONDAY, 10, 0, List.of());

        assertEquals("XAU", normalized(domain, "{\"priceSeries\":\"XAU\"}").getString("priceSeries"));
        assertEquals("XAU", normalized(domain, "{\"priceSeries\":\" xau \"}").getString("priceSeries"));
        for (String dropped : List.of("{\"priceSeries\":\"XAG\"}", "{\"priceSeries\":\"WTI\"}", "{\"priceSeries\":null}", "{}")) {
            assertFalse(normalized(domain, dropped).containsKey("priceSeries"), dropped);
        }
    }

    @Test
    void itAppliesToAGoldCardAndAStockNamedOnTheCardWins() {
        GoldMeetingDomain domain = domainAt(MONDAY, 10, 0, List.of());

        assertTrue(domain.appliesTo(CARD));
        assertFalse(domain.appliesTo(null));
        assertFalse(domain.appliesTo(JSON.parseObject("{\"horizonTradingDays\":60}")));
        JSONObject both = JSON.parseObject("{\"priceSeries\":\"XAU\",\"stock\":{\"symbol\":\"601899\",\"market\":\"sh\"}}");
        assertFalse(domain.appliesTo(both));
        assertNull(domain.observeOutcome(both, JSON.parseObject("{\"baseDate\":\"2026-10-16\",\"horizonTradingDays\":60}")));
    }

    @Test
    void theModeratorIsToldWhenToWriteTheSeriesAndTheTemplateCarriesTheField() {
        GoldMeetingDomain domain = domainAt(MONDAY, 10, 0, List.of());

        assertEquals("\"priceSeries\":null", domain.issueCardField());
        String hint = domain.issueCardHint();
        assertTrue(hint.contains("priceSeries") && hint.contains("XAU") && hint.contains("现货黄金"), hint);
        assertTrue(hint.contains("不要再问"), hint);
    }

    // ---- the outcome question ----

    /** 250 returns alternating ±1%: σ = 1% × √(250/249) = 1.002% a day, × √60 = 7.76%, so the cuts are ±4 and ±12. */
    @Test
    void theOutcomeQuestionHasFiveBinsCutFromTheLastYearAndSaysItIsSpotGoldInDollars() {
        List<Map<String, Object>> bars = alternating(1300, FRIDAY);

        JSONObject question = domainAt(MONDAY, 10, 0, bars).evidence(CARD).outcomeQuestion;

        assertNotNull(question);
        assertEquals("OUTCOME", question.getString("id"));
        assertEquals("PROBABILITY", question.getString("kind"));
        assertEquals(60, question.getIntValue("horizonTradingDays"));
        assertEquals(FRIDAY.toString(), question.getString("baseDate"));
        assertEquals(0, ((BigDecimal) bars.get(bars.size() - 1).get("close")).compareTo(question.getBigDecimal("baseClose")));
        assertEquals(0, new BigDecimal("7.76").compareTo(question.getBigDecimal("sigmaPct")), question.toJSONString());
        JSONArray options = question.getJSONArray("options");
        assertEquals(List.of("A", "B", "C", "D", "E"), options.stream()
                .map(option -> ((JSONObject) option).getString("id")).collect(java.util.stream.Collectors.toList()));
        assertBounds(options.getJSONObject(0), null, -12);
        assertBounds(options.getJSONObject(1), -12, -4);
        assertBounds(options.getJSONObject(2), -4, 4);
        assertBounds(options.getJSONObject(3), 4, 12);
        assertBounds(options.getJSONObject(4), 12, null);
        String title = question.getString("title");
        assertTrue(title.contains("现货黄金") && title.contains("美元") && title.contains("以2026-11-06收盘价为起点"), title);
        assertFalse(title.contains("复权"), title);
    }

    // ---- the fact base ----

    @Test
    void theFactBaseHasTheLatestClose() {
        JSONObject close = factStartingWith(domainAt(MONDAY, 10, 0, alternating(1300, FRIDAY)).evidence(CARD), "现货黄金收盘价");

        assertEquals("F", close.getString("tier"));
        assertEquals(FRIDAY.toString(), close.getString("period"));
        assertEquals("美元/盎司", close.getString("unit"));
        assertEquals("东方财富", close.getString("source"));
        assertTrue(close.getBooleanValue("singleSource"));
        assertTrue(close.getString("statement").contains(close.getString("value") + "美元/盎司"), close.toJSONString());
    }

    /** A five-year gold sample is a bull run, so the percentiles must not be read without its span and total move. */
    @Test
    void theReferenceFactStatesItsSampleDatesAndCumulativeChange() {
        List<Map<String, Object>> bars = rising(1300, FRIDAY, 2000, 4000);

        JSONObject reference = factStartingWith(domainAt(MONDAY, 10, 0, bars).evidence(CARD), "历史参照");

        assertTrue(reference.getBooleanValue("referenceClass"));
        assertEquals("F", reference.getString("tier"));
        String statement = reference.getString("statement");
        assertTrue(statement.contains(String.valueOf(bars.get(0).get("date"))), statement);
        assertTrue(statement.contains(FRIDAY.toString()), statement);
        assertTrue(statement.contains("累计") && statement.contains("+100.00%"), statement);
        assertTrue(statement.contains("P50") && statement.contains("上涨占比"), statement);
    }

    /** Eastmoney returns the whole series since 1992 however few bars are asked for; the sample stays five years. */
    @Test
    void aLongerSeriesIsCutToTheLastFiveYearsForTheReferenceClass() {
        List<Map<String, Object>> bars = rising(3000, FRIDAY, 500, 4000);

        String statement = factStartingWith(domainAt(MONDAY, 10, 0, bars).evidence(CARD), "历史参照").getString("statement");

        assertTrue(statement.contains(bars.get(1700).get("date") + " 至 " + FRIDAY), statement);
        assertTrue(statement.contains("共1300个交易日"), statement);
    }

    @Test
    void aBarStillMovingDoesNotShortenTheFiveYearSample() {
        List<Map<String, Object>> bars = rising(3000, MONDAY, 500, 4000);

        String statement = factStartingWith(domainAt(MONDAY, 10, 0, bars).evidence(CARD), "历史参照").getString("statement");

        assertTrue(statement.contains(bars.get(1699).get("date") + " 至 " + FRIDAY), statement);
        assertTrue(statement.contains("共1300个交易日"), statement);
    }

    // ---- when a bar counts ----

    @Test
    void aBarCountsOnlyFromSevenTheNextMorning() {
        List<Map<String, Object>> throughMonday = alternating(400, MONDAY);
        List<Map<String, Object>> throughFriday = alternating(400, FRIDAY);
        LocalDate tuesday = MONDAY.plusDays(1);
        LocalDate saturday = FRIDAY.plusDays(1);

        assertEquals("2026-11-06", baseDateAt(MONDAY, 7, 16, throughMonday), "Monday's bar has just opened");
        assertEquals("2026-11-06", baseDateAt(tuesday, 3, 0, throughMonday), "Monday's bar is still moving at 03:00 on Tuesday");
        assertEquals("2026-11-06", baseDateAt(tuesday, 6, 59, throughMonday));
        assertEquals("2026-11-09", baseDateAt(tuesday, 7, 0, throughMonday));
        assertEquals("2026-11-05", baseDateAt(saturday, 6, 0, throughFriday), "Friday's bar runs into Saturday morning");
        assertEquals("2026-11-06", baseDateAt(saturday, 7, 0, throughFriday));
        assertEquals("2026-11-06", baseDateAt(MONDAY, 0, 30, throughFriday), "nothing trades over the weekend");
        assertEquals("2026-11-06", baseDateAt(tuesday, 6, 30, alternating(400, tuesday)),
                "a new bar listed before 07:00 does not make the one before it final");
    }

    @Test
    void theOutcomeIsNotJudgedOnABarThatIsStillMoving() {
        List<Map<String, Object>> bars = alternating(400, MONDAY);
        JSONObject question = questionAt(bars, 339, 60);
        LocalDate tuesday = MONDAY.plusDays(1);

        MeetingDomain.OutcomeObservation early = domainAt(tuesday, 6, 59, bars).observeOutcome(CARD, question);
        MeetingDomain.OutcomeObservation settled = domainAt(tuesday, 7, 0, bars).observeOutcome(CARD, question);

        assertEquals(MeetingDomain.OutcomeObservation.NOT_DUE, early.status);
        assertEquals(59, early.elapsedTradingDays);
        assertEquals(MeetingDomain.OutcomeObservation.DUE, settled.status);
        assertEquals(MONDAY.toString(), settled.endDate);
    }

    // ---- at expiry ----

    @Test
    void theEndIsTheNthBarAfterTheBaseEvenWhenLaterBarsExist() {
        List<Map<String, Object>> bars = alternating(400, FRIDAY);
        JSONObject question = questionAt(bars, 300, 60);
        Map<String, Object> end = bars.get(360);

        MeetingDomain.OutcomeObservation observed = domainAt(MONDAY, 10, 0, bars).observeOutcome(CARD, question);

        assertEquals(MeetingDomain.OutcomeObservation.DUE, observed.status);
        assertEquals(end.get("date"), observed.endDate);
        assertEquals(0, ((BigDecimal) end.get("close")).compareTo(observed.endClose));
        assertEquals(question.getString("baseDate"), observed.baseDate);
        assertEquals(0, question.getBigDecimal("baseClose").compareTo(observed.baseClose));
        assertEquals("东方财富", observed.source);
        assertEquals("东方财富现货黄金 XAU/USD", observed.priceCaliber);
    }

    @Test
    void beforeExpiryItReportsHowFarAlongItIsAndTheLatestClose() {
        List<Map<String, Object>> bars = alternating(400, FRIDAY);
        JSONObject question = questionAt(bars, 389, 60);

        MeetingDomain.OutcomeObservation observed = domainAt(MONDAY, 10, 0, bars).observeOutcome(CARD, question);

        assertEquals(MeetingDomain.OutcomeObservation.NOT_DUE, observed.status);
        assertEquals(10, observed.elapsedTradingDays);
        assertEquals(FRIDAY.toString(), observed.endDate);
    }

    @Test
    void aFailedFetchAtExpiryIsUnavailableSoNoWrongVerdictIsStored() {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchSpotGoldDailyHistory(anyInt())).thenThrow(new IllegalStateException("closed"));

        MeetingDomain.OutcomeObservation observed = new GoldMeetingDomain(eastmoney, at(MONDAY, 10, 0))
                .observeOutcome(CARD, JSON.parseObject("{\"baseDate\":\"2026-08-14\",\"horizonTradingDays\":60}"));

        assertEquals(MeetingDomain.OutcomeObservation.UNAVAILABLE, observed.status);
        assertTrue(observed.reason.contains("closed"), observed.reason);
        verify(eastmoney, times(2)).fetchSpotGoldDailyHistory(anyInt());
    }

    @Test
    void aBaseDateMissingFromTheSeriesIsUnavailable() {
        MeetingDomain.OutcomeObservation observed = domainAt(MONDAY, 10, 0, alternating(400, FRIDAY))
                .observeOutcome(CARD, JSON.parseObject("{\"baseDate\":\"1999-01-01\",\"horizonTradingDays\":60}"));

        assertEquals(MeetingDomain.OutcomeObservation.UNAVAILABLE, observed.status);
        assertTrue(observed.reason.contains("1999-01-01"), observed.reason);
    }

    @Test
    void aCardOfAnotherDomainIsNotJudgedHere() {
        assertNull(domainAt(MONDAY, 10, 0, alternating(400, FRIDAY)).observeOutcome(
                JSON.parseObject("{\"stock\":{\"symbol\":\"300750\",\"market\":\"sz\"}}"),
                JSON.parseObject("{\"baseDate\":\"2026-10-16\",\"horizonTradingDays\":60}")));
    }

    // ---- when the data is not there ----

    @Test
    void aFailedFetchIsRetriedOnce() {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchSpotGoldDailyHistory(anyInt()))
                .thenThrow(new IllegalStateException("unexpected end of stream"))
                .thenReturn(alternating(1300, FRIDAY));

        MeetingDomain.DomainEvidence evidence = new GoldMeetingDomain(eastmoney, at(MONDAY, 10, 0)).evidence(CARD);

        assertNotNull(evidence.outcomeQuestion);
        verify(eastmoney, times(2)).fetchSpotGoldDailyHistory(anyInt());
    }

    @Test
    void twoFailedFetchesLeaveAGapAndNoOutcomeSoTheMeetingCarriesOn() {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchSpotGoldDailyHistory(anyInt())).thenThrow(new IllegalStateException("closed"));

        MeetingDomain.DomainEvidence evidence = new GoldMeetingDomain(eastmoney, at(MONDAY, 10, 0)).evidence(CARD);

        assertNull(evidence.outcomeQuestion);
        assertEquals(1, evidence.facts.size(), evidence.facts.toString());
        assertEquals("G", evidence.facts.get(0).getString("tier"));
        assertTrue(evidence.facts.get(0).getString("reason").contains("closed"), evidence.facts.toString());
    }

    @Test
    void tooShortAHistoryLeavesAGapAndNoOutcome() {
        MeetingDomain.DomainEvidence evidence = domainAt(MONDAY, 10, 0, alternating(100, FRIDAY)).evidence(CARD);

        assertNull(evidence.outcomeQuestion);
        JSONObject gap = evidence.facts.stream().filter(fact -> "G".equals(fact.getString("tier"))).findFirst().orElseThrow();
        assertTrue(gap.getString("reason").contains("HISTORY_TOO_SHORT"), gap.toJSONString());
    }

    // ---- a review keeps the parent's expiry ----

    @Test
    void aReviewForecastsFromTheLatestCloseOverTheDaysLeft() {
        List<Map<String, Object>> bars = alternating(1300, FRIDAY);
        JSONObject card = reviewCard(String.valueOf(bars.get(bars.size() - 16).get("date")), 60);

        JSONObject question = domainAt(MONDAY, 10, 0, bars).evidence(card).outcomeQuestion;

        assertEquals(45, question.getIntValue("horizonTradingDays"));
        assertEquals(FRIDAY.toString(), question.getString("baseDate"));
    }

    @Test
    void aReviewWhoseBaseIsGoneOrWhoseHorizonHasPassedHasNoOutcome() {
        List<Map<String, Object>> bars = alternating(1300, FRIDAY);

        MeetingDomain.DomainEvidence missing = domainAt(MONDAY, 10, 0, bars).evidence(reviewCard("1999-01-01", 60));
        MeetingDomain.DomainEvidence passed = domainAt(MONDAY, 10, 0, bars)
                .evidence(reviewCard(String.valueOf(bars.get(bars.size() - 61).get("date")), 60));

        assertNull(missing.outcomeQuestion);
        assertTrue(missing.facts.toString().contains("REVIEW_BASE_DATE_MISSING"), missing.facts.toString());
        assertNull(passed.outcomeQuestion);
        assertTrue(passed.facts.toString().contains("REVIEW_HORIZON_PASSED"), passed.facts.toString());
    }

    // ---- helpers ----

    private static JSONObject normalized(GoldMeetingDomain domain, String raw) {
        JSONObject normalized = new JSONObject(true);
        domain.normalizeIssueCard(JSON.parseObject(raw), normalized);
        return normalized;
    }

    private static void assertBounds(JSONObject option, Integer lower, Integer upper) {
        assertEquals(lower, option.getInteger("lowerPct"), option.toJSONString());
        assertEquals(upper, option.getInteger("upperPct"), option.toJSONString());
    }

    private static JSONObject factStartingWith(MeetingDomain.DomainEvidence evidence, String prefix) {
        for (JSONObject fact : evidence.facts) {
            if (fact.getString("question") != null && fact.getString("question").startsWith(prefix)) return fact;
        }
        throw new AssertionError("no fact starting with " + prefix + ": " + evidence.facts);
    }

    private static String baseDateAt(LocalDate day, int hour, int minute, List<Map<String, Object>> bars) {
        return domainAt(day, hour, minute, bars).evidence(CARD).outcomeQuestion.getString("baseDate");
    }

    private static JSONObject questionAt(List<Map<String, Object>> bars, int base, int horizon) {
        JSONObject question = new JSONObject(true);
        question.put("baseDate", bars.get(base).get("date"));
        question.put("baseClose", bars.get(base).get("close"));
        question.put("horizonTradingDays", horizon);
        return question;
    }

    private static JSONObject reviewCard(String baseDate, int horizon) {
        JSONObject reviewOf = new JSONObject(true);
        reviewOf.put("meetingId", 7);
        reviewOf.put("baseDate", baseDate);
        reviewOf.put("horizonTradingDays", horizon);
        JSONObject card = JSON.parseObject(CARD.toJSONString());
        card.put("reviewOf", reviewOf);
        return card;
    }

    // 2026-12-06: the program-computed research path reads the same settled gold series the facts use.
    @Test
    void theResearchPlanPathReadsTheSettledGoldSeries() {
        GoldMeetingDomain domain = domainAt(MONDAY, 10, 0, alternating(300, MONDAY));

        com.aimeeting.room.service.batchsearch.DailySeries series = domain.planSeries(CARD).load();

        assertTrue(series instanceof com.aimeeting.room.service.batchsearch.GoldSeries, series.getClass().getName());
        assertEquals(FRIDAY.toString(), series.lastDate(), "Monday's bar runs until 07:00 on Tuesday");
        assertEquals(java.util.Set.of("close"), series.fieldNames());
    }

    private static GoldMeetingDomain domainAt(LocalDate day, int hour, int minute, List<Map<String, Object>> bars) {
        EastmoneyMarketDataService eastmoney = mock(EastmoneyMarketDataService.class);
        when(eastmoney.fetchSpotGoldDailyHistory(anyInt())).thenReturn(bars);
        return new GoldMeetingDomain(eastmoney, at(day, hour, minute));
    }

    private static Clock at(LocalDate day, int hour, int minute) {
        return Clock.fixed(ZonedDateTime.of(day.atTime(hour, minute), MARKET).toInstant(), MARKET);
    }

    /** Weekday bars ending on {@code last}; each close is 1% above or below the one before, strictly alternating. */
    private static List<Map<String, Object>> alternating(int count, LocalDate last) {
        List<LocalDate> days = weekdays(count, last);
        List<Map<String, Object>> bars = new ArrayList<>();
        double close = 3000;
        for (int i = 0; i < days.size(); i++) {
            if (i > 0) close *= i % 2 == 1 ? 1.01 : 0.99;
            bars.add(bar(days.get(i).toString(), BigDecimal.valueOf(close)));
        }
        return bars;
    }

    /** Weekday bars rising in a straight line from {@code first} to {@code end}. */
    private static List<Map<String, Object>> rising(int count, LocalDate last, double first, double end) {
        List<LocalDate> days = weekdays(count, last);
        List<Map<String, Object>> bars = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            bars.add(bar(days.get(i).toString(), BigDecimal.valueOf(first + (end - first) * i / (days.size() - 1))));
        }
        return bars;
    }

    private static List<LocalDate> weekdays(int count, LocalDate last) {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate day = last; days.size() < count; day = day.minusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) days.add(day);
        }
        Collections.reverse(days);
        return days;
    }

    private static Map<String, Object> bar(String date, BigDecimal close) {
        Map<String, Object> bar = new LinkedHashMap<>();
        bar.put("date", date);
        bar.put("close", close);
        return bar;
    }
}
