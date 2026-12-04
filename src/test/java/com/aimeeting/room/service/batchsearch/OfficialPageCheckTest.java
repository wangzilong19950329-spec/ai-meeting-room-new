package com.aimeeting.room.service.batchsearch;

import com.aimeeting.room.service.batchsearch.PageCheck.Result;
import com.aimeeting.room.service.batchsearch.PageCheckFixtures.PageCase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfficialPageCheckTest {

    @Test
    void matchesExpectedResultsForAllFixtureCases() {
        List<PageCase> cases = PageCheckFixtures.loadCases();
        for (PageCase c : cases) {
            PageCheck check = OfficialPageCheck.check(c.toAnswer(), c.pageText());
            Result expected = Result.valueOf(c.expected());
            assertEquals(expected, check.result(),
                    () -> "Case " + c.id() + " failed (reason: " + check.reason() + ")");
        }
    }

    @Test
    void failsWhenShortNumberAppearsWithoutAnchor() {
        BatchAnswer answer = answer("4.1", "", "");
        PageCheck check = OfficialPageCheck.check(answer, "The median projection is 4.1 percent.");
        assertEquals(Result.FAIL, check.result());
    }

    @Test
    void passesWhenAnchorIsWithin120CharsAndFailsAt200Chars() {
        BatchAnswer answer = answer("-22", "84.1", "");

        String nearPage = "84.1 " + "x".repeat(55) + " -22";
        PageCheck near = OfficialPageCheck.check(answer, nearPage);
        assertEquals(Result.PASS, near.result(), near.reason());

        String farPage = "84.1 " + "x".repeat(200) + " -22";
        PageCheck far = OfficialPageCheck.check(answer, farPage);
        assertEquals(Result.FAIL, far.result(), far.reason());
    }

    @Test
    void skipsDateValue() {
        BatchAnswer answer = answer("2026-12-09", "", "");
        PageCheck check = OfficialPageCheck.check(answer, "Scheduled release on 2026-12-09.");
        assertEquals(Result.SKIP, check.result());
    }

    @Test
    void passesByRuleBFor30CharQuoteFragmentWithoutAnchorsAndFailsFor20CharFragment() {
        String fragment30 = "the rate increased 3.3 percent";
        assertEquals(30, fragment30.length());
        BatchAnswer passAnswer = answer("3.3", "", "\"" + fragment30 + "\"");
        PageCheck pass = OfficialPageCheck.check(
                passAnswer, "Official release: " + fragment30 + " from one year ago.");
        assertEquals(Result.PASS, pass.result(), pass.reason());
        assertTrue(pass.reason().contains("B"), () -> "Expected Rule B reason, got: " + pass.reason());

        String fragment20 = "rate rose 3.3 points";
        assertEquals(20, fragment20.length());
        BatchAnswer failAnswer = answer("3.3", "", "\"" + fragment20 + "\"");
        PageCheck fail = OfficialPageCheck.check(
                failAnswer, "Summary note: " + fragment20 + " overall.");
        assertEquals(Result.FAIL, fail.result(), fail.reason());
    }

    private static BatchAnswer answer(String value, String period, String quote) {
        return new BatchAnswer("syn", value, "%", period, "https://www.gold.org/test", "2026-11-03", quote, false, "");
    }
}
