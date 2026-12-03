package com.aimeeting.room.service;

import com.aimeeting.room.dao.AiMeetingV2RecordMapper;
import com.aimeeting.room.entity.AiMeetingV2Record;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GoldSinaOutcomeSourceTest extends GoldSinaHttpFixture {
    private void competingCalendars() {
        serve(SINA, sina(List.of(row("2022-12-23", "100"), row("2022-12-27", "101"), row("2022-12-28", "103"), row("2022-12-29", "104"))));
        serve(EASTMONEY, eastmoney(List.of(row("2022-12-23", "100"), row("2022-12-26", "90"), row("2022-12-27", "80"), row("2022-12-28", "70"))));
    }

    @Test
    void aSinaQuestionCountsOnlySinaTradingDaysEvenWhenEastmoneyIsHealthy() {
        competingCalendars();
        MeetingDomain.OutcomeObservation observed = gold("2022-12-30T09:00:00")
                .observeOutcome(card(), question(SINA, "2022-12-23", 2));
        assertAll(
                () -> assertEquals(MeetingDomain.OutcomeObservation.DUE, observed.status),
                () -> assertEquals("2022-12-28", observed.endDate),
                () -> assertEquals(0, new BigDecimal("103").compareTo(observed.endClose)),
                () -> assertEquals("新浪财经", observed.source),
                () -> assertEquals("新浪财经现货黄金 XAU/USD", observed.priceCaliber),
                () -> assertEquals(List.of(SINA), requestedSources));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {EASTMONEY, "explicit-null"})
    void explicitEastmoneyAndLegacyQuestionsKeepTheExistingCalendar(String source) {
        competingCalendars();
        JSONObject q = question(source, "2022-12-23", 2);
        if ("explicit-null".equals(source)) q.put("priceSource", null);
        MeetingDomain.OutcomeObservation observed = gold("2022-12-30T09:00:00").observeOutcome(card(), q);
        assertEquals(MeetingDomain.OutcomeObservation.DUE, observed.status);
        assertEquals("2022-12-27", observed.endDate);
        assertEquals(0, new BigDecimal("80").compareTo(observed.endClose));
        assertEquals("东方财富现货黄金 XAU/USD", observed.priceCaliber);
        assertEquals(List.of(EASTMONEY), requestedSources);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http", "connection", "empty", "malformed"})
    void aFailedPinnedSinaObservationNeverFallsBackToHealthyEastmoney(String failure) {
        competingCalendars();
        if (failure.equals("http")) failHttp(SINA, 401);
        else if (failure.equals("connection")) disconnect(SINA);
        else serve(SINA, failure.equals("empty") ? "var x=([]);" : "var x=([");

        MeetingDomain.OutcomeObservation observed = gold("2022-12-30T09:00:00")
                .observeOutcome(card(), question(SINA, "2022-12-23", 2));

        assertEquals(MeetingDomain.OutcomeObservation.UNAVAILABLE, observed.status);
        assertTrue(observed.reason.startsWith("SINA_XAU_UNAVAILABLE: "), observed.reason);
        if (failure.equals("http")) assertTrue(observed.reason.contains("401"));
        if (failure.equals("connection")) assertTrue(observed.reason.contains("fixture connection closed"));
        assertEquals(List.of(SINA), requestedSources);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = EASTMONEY)
    void aFailedPinnedOrLegacyEastmoneyObservationNeverUsesHealthySina(String source) {
        competingCalendars();
        serve(EASTMONEY, EMPTY_EASTMONEY);
        MeetingDomain.OutcomeObservation observed = gold("2022-12-30T09:00:00")
                .observeOutcome(card(), question(source, "2022-12-23", 2));
        assertEquals(MeetingDomain.OutcomeObservation.UNAVAILABLE, observed.status);
        assertEquals("EASTMONEY_XAU_UNAVAILABLE: empty_kline", observed.reason);
        assertEquals(List.of(EASTMONEY, EASTMONEY), requestedSources);
    }

    @Test
    void aMissingSinaBaseDateDoesNotBorrowOneFromEastmoney() {
        competingCalendars();
        MeetingDomain.OutcomeObservation observed = gold("2022-12-30T09:00:00")
                .observeOutcome(card(), question(SINA, "2022-12-26", 1));
        assertEquals(MeetingDomain.OutcomeObservation.UNAVAILABLE, observed.status);
        assertTrue(observed.reason.contains("2022-12-26") && observed.reason.contains("新浪财经"), observed.reason);
        assertEquals(List.of(SINA), requestedSources);
    }

    @Test
    void aPinnedSinaQuestionWaitsUntilItsExpiryBarIsSettled() {
        competingCalendars();
        JSONObject q = question(SINA, "2022-12-23", 2);
        MeetingDomain.OutcomeObservation early = gold("2022-12-29T06:59:00").observeOutcome(card(), q);
        MeetingDomain.OutcomeObservation due = gold("2022-12-29T07:00:00").observeOutcome(card(), q);
        assertEquals(MeetingDomain.OutcomeObservation.NOT_DUE, early.status);
        assertEquals(1, early.elapsedTradingDays);
        assertEquals("新浪财经", early.source);
        assertEquals(MeetingDomain.OutcomeObservation.DUE, due.status);
        assertEquals("2022-12-28", due.endDate);
        assertEquals(List.of(SINA, SINA), requestedSources);
    }

    @ParameterizedTest
    @ValueSource(strings = {"OTHER", "sina", ""})
    void anUnknownStoredSourceIsUnavailableInsteadOfSilentlyChangingCalendars(String source) {
        competingCalendars();
        MeetingDomain.OutcomeObservation observed = gold("2022-12-30T09:00:00")
                .observeOutcome(card(), question(source, "2022-12-23", 2));
        assertEquals(MeetingDomain.OutcomeObservation.UNAVAILABLE, observed.status);
        assertNotNull(observed.reason);
        assertFalse(observed.reason.isBlank());
        assertTrue(requests.isEmpty());
    }

    @Test
    void aSerializedSinaQuestionStaysOnSinaWhenEastmoneyRecovers() {
        serve(EASTMONEY, EMPTY_EASTMONEY);
        List<JSONObject> rows = weekdays(252, "2026-12-01");
        serve(SINA, sina(rows));
        JSONObject built = gold("2026-12-02T09:00:00").evidence(card()).outcomeQuestion;
        assertNotNull(built);
        JSONObject stored = JSON.parseObject(built.toJSONString());
        String storedBefore = stored.toJSONString();
        rows.add(row("2026-12-02", "103"));
        serve(SINA, sina(rows));
        serve(EASTMONEY, eastmoney(List.of(row("2026-12-01", "100"), row("2026-12-02", "50"))));

        MeetingDomain.OutcomeObservation observed = gold("2026-12-03T09:00:00").observeOutcome(card(), stored);

        assertEquals(MeetingDomain.OutcomeObservation.DUE, observed.status);
        assertEquals(0, new BigDecimal("103").compareTo(observed.endClose));
        assertEquals("新浪财经", observed.source);
        assertEquals(List.of(EASTMONEY, EASTMONEY, SINA, SINA), requestedSources);
        assertEquals(storedBefore, stored.toJSONString(), "judging must not rewrite the stored question");
    }

    @Test
    void theJudgeRetriesAnUnavailableSinaSourceWithoutStoringAWrongVerdict() {
        competingCalendars();
        failHttp(SINA, 401);
        AiMeetingV2RecordMapper mapper = mock(AiMeetingV2RecordMapper.class);
        Map<String, AiMeetingV2Record> saved = new HashMap<>();
        save(saved, RoundtableV2Service.ISSUE_CARD, card());
        JSONObject q = question(SINA, "2022-12-23", 2);
        q.put("id", "OUTCOME");
        q.put("options", JSON.parseArray("[{\"id\":\"A\",\"label\":\"下跌\",\"upperPct\":0},{\"id\":\"B\",\"label\":\"上涨\",\"lowerPct\":0}]"));
        save(saved, RoundtableV2Service.OUTCOME, q);
        save(saved, RoundtableV2Service.RESULT, JSON.parseObject("{\"outcome\":{\"options\":[{\"id\":\"A\",\"mean\":0.4},{\"id\":\"B\",\"mean\":0.6}]}}"));
        when(mapper.selectOne(eq(108L), anyString(), eq(0L))).thenAnswer(call -> saved.get(call.getArgument(1)));
        when(mapper.selectByMeetingId(108L)).thenAnswer(call -> new ArrayList<>(saved.values()));
        when(mapper.insert(any())).thenAnswer(call -> {
            AiMeetingV2Record row = call.getArgument(0);
            saved.put(row.getKind(), row);
            return 1;
        });
        RoundtableV2OutcomeJudge judge = new RoundtableV2OutcomeJudge(mapper, List.of(gold("2022-12-30T09:00:00")));

        JSONObject unavailable = judge.judge(108L);
        assertEquals("UNAVAILABLE", unavailable.getString("status"));
        assertTrue(unavailable.getString("reason").contains("SINA_XAU_UNAVAILABLE: http_401"));
        verify(mapper, never()).insert(any());

        serve(SINA, sina(List.of(row("2022-12-23", "100"), row("2022-12-27", "101"), row("2022-12-28", "103"))));
        JSONObject verdict = judge.judge(108L);
        assertEquals("JUDGED", verdict.getString("status"));
        assertEquals("2022-12-28", verdict.getString("endDate"));
        assertEquals("新浪财经", verdict.getString("source"));
        assertEquals("新浪财经现货黄金 XAU/USD", verdict.getString("priceCaliber"));
        assertEquals("B", verdict.getString("observedOptionId"));
        assertEquals(JSON.parseObject(verdict.toJSONString()), JSON.parseObject(judge.judge(108L).toJSONString()));
        assertEquals(List.of(SINA, SINA), requestedSources);
        verify(mapper, times(1)).insert(any());
    }

    private static void save(Map<String, AiMeetingV2Record> saved, String kind, JSONObject value) {
        AiMeetingV2Record row = new AiMeetingV2Record();
        row.setKind(kind);
        row.setPayload(value.toJSONString());
        saved.put(kind, row);
    }
}
