package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** GET exposes the persisted mode even before there are mode-specific answers. */
class RoundtableV2DiscussionModeViewIntegrationTest extends CruxSlice1Fixture {
    @ParameterizedTest(name = "CRUX before a card, room status {0}")
    @ValueSource(ints = {0, 1, 5, 2})
    void cruxModeIsVisibleBeforeTheCardInEveryRoomStatus(int status) throws Exception {
        long id = create("CRUX");
        rooms.updateStatus(id, status);

        JSONObject view = apiView(id);

        assertAll(
                () -> assertEquals("CRUX", view.getString("discussionMode")),
                () -> assertNull(view.get("issueCard")),
                () -> assertTrue(view.getJSONArray("answers").isEmpty()),
                () -> assertNull(view.get("result")),
                () -> assertTrue(calls.isEmpty()),
                () -> assertTrue(jobs.isEmpty()));
    }

    @Test
    void pendingCardGateExposesCruxBeforeEvidenceOrAnswers() throws Exception {
        long id = create("CRUX");
        store(id, "ISSUE_CARD", 0L, card);
        store(id, "CARD_GATE", 0L, JSON.parseObject("{\"enabled\":true}"));
        rooms.updateStatus(id, 5);

        JSONObject view = apiView(id);

        assertAll(
                () -> assertEquals("CRUX", view.getString("discussionMode")),
                () -> assertEquals(card, view.getJSONObject("issueCard")),
                () -> assertTrue(view.getJSONObject("cardGate").getBooleanValue("pending")),
                () -> assertTrue(view.getJSONArray("facts").isEmpty()),
                () -> assertTrue(view.getJSONArray("answers").isEmpty()),
                () -> assertTrue(calls.isEmpty()));
    }

    @Test
    void pausedPriceGapKeepsCruxModeAndPendingRedTeamOnEveryRead() throws Exception {
        JSONObject fixture = pausedFixture();
        long id = create(null);
        for (Object raw : fixture.getJSONArray("records")) {
            JSONObject row = (JSONObject) raw;
            store(id, row.getString("kind"), row.getLongValue("memberId"), row.get("payload"));
        }
        rooms.updateStatus(id, fixture.getJSONObject("meeting").getIntValue("status"));

        for (int read = 0; read < 2; read++) {
            JSONObject view = apiView(id);
            assertAll(
                    () -> assertEquals("CRUX", view.getString("discussionMode")),
                    () -> assertEquals("G-1", view.getJSONArray("facts").getJSONObject(0).getString("id")),
                    () -> assertEquals("G", view.getJSONArray("facts").getJSONObject(0).getString("tier")),
                    () -> assertFalse(view.getJSONObject("cardGate").getBooleanValue("pending")),
                    () -> assertEquals(fixture.getJSONObject("pendingRedTeam"), view.getJSONObject("redTeam")),
                    () -> assertTrue(view.getJSONArray("research").isEmpty()),
                    () -> assertTrue(view.getJSONArray("answers").isEmpty()),
                    () -> assertNull(view.get("outcomeQuestion")),
                    () -> assertNull(view.get("result")));
        }
        assertTrue(calls.isEmpty(), "viewing a paused meeting must not run a model");
        assertTrue(jobs.isEmpty());
    }

    @ParameterizedTest(name = "create default CARD: {0}")
    @NullSource
    @ValueSource(strings = "CARD")
    void omittedAndExplicitCardRequestsExposeCardWithoutAnOptInRecord(String mode) throws Exception {
        long id = create(mode);

        JSONObject view = apiView(id);

        assertEquals("CARD", view.getString("discussionMode"));
        assertTrue(view.getJSONArray("answers").isEmpty());
        assertTrue(calls.isEmpty());
    }

    @ParameterizedTest(name = "saved non-CRUX mode: {0}")
    @NullSource
    @ValueSource(strings = {"CARD", "crux", "UNKNOWN", ""})
    void anyStoredModeOtherThanExactCruxExposesCard(String mode) throws Exception {
        long id = create(null);
        JSONObject payload = new JSONObject();
        payload.put("discussionMode", mode);
        store(id, MODE, 0L, payload);

        assertEquals("CARD", apiView(id).getString("discussionMode"));
        assertTrue(calls.isEmpty());
    }

    @Test
    void savedModeWinsOverLegacyCruxShapedResults() throws Exception {
        long id = create(null);
        JSONObject old = object("completed-view.json");
        store(id, "ISSUE_CARD", 0L, old.getJSONObject("issueCard"));
        store(id, "RESULT", 0L, old.getJSONObject("result"));
        rooms.updateStatus(id, 2);

        JSONObject cardView = apiView(id);
        store(id, MODE, 0L, JSON.parseObject("{\"discussionMode\":\"CRUX\"}"));
        JSONObject cruxView = apiView(id);

        assertAll(
                () -> assertEquals("CARD", cardView.getString("discussionMode")),
                () -> assertEquals("CRUX", cruxView.getString("discussionMode")),
                () -> assertEquals(cardView.getJSONObject("result"), cruxView.getJSONObject("result")),
                () -> assertTrue(calls.isEmpty()));
    }

    private static JSONObject pausedFixture() throws Exception {
        try (InputStream stream = RoundtableV2DiscussionModeViewIntegrationTest.class
                .getResourceAsStream("/crux-slice3b/paused-research.json")) {
            assertNotNull(stream);
            return JSON.parseObject(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
