package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The trial of company figures is a sequential test fixed by the 2026-10-26 roundtable: an error rate of 3% is
 * acceptable, 12% is not, with 10% risk each way. Its lines come out at 0 wrong in 23, 1 in 38 or 2 in 54 to accept,
 * and 2 wrong within 7 or 3 within 23 to stop; any wrong figure that turned a conclusion stops it at once.
 */
class FactCheckTrialTest {
    private static String decide(int checked, int wrong) {
        return RoundtableV2Service.trialDecision(checked, wrong, false, 0).getString("decision");
    }

    @Test
    void theSequentialLinesAcceptStopOrAskForMore() {
        assertEquals("CONTINUE", decide(22, 0));
        assertEquals("ACCEPT", decide(23, 0));
        assertEquals("CONTINUE", decide(37, 1));
        assertEquals("ACCEPT", decide(38, 1));
        assertEquals("CONTINUE", decide(53, 2));
        assertEquals("ACCEPT", decide(54, 2));
        assertEquals("STOP", decide(7, 2));
        assertEquals("CONTINUE", decide(9, 2));
        assertEquals("STOP", decide(23, 3));
        assertEquals("CONTINUE", decide(0, 0));
    }

    @Test
    void aWrongFigureThatTurnedAConclusionStopsAtOnceAndTheCapsEndTheTrialAsLeads() {
        assertEquals("STOP", RoundtableV2Service.trialDecision(1, 1, true, 0).getString("decision"));
        assertEquals("CAPPED", RoundtableV2Service.trialDecision(60, 3, false, 10).getString("decision"));
        assertEquals("CAPPED", RoundtableV2Service.trialDecision(12, 1, false, 30).getString("decision"));
    }
}
