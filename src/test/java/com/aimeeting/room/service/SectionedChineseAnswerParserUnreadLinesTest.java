package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A failing blind answer's error names every non-blank line the parser did not read, so one rewrite can fix all of
 * them. Meeting 110 seat 乙 (calls 84 and 85) wrote its own Markdown headings; the first error only said that
 * 结果题 was missing, the member fixed that line alone, and the 理由 under "## 理由" was then reported only after the
 * last rewrite (2026-12-06 experiment 1: 0/7 passed on one rewrite with the old error, 7/7 with the unread lines).
 */
class SectionedChineseAnswerParserUnreadLinesTest {
    private static final JSONObject OUTCOME = JSON.parseObject(resource("outcome.json"));
    private static final Set<String> VISIBLE =
            new LinkedHashSet<>(Arrays.asList(resource("visible-311.txt").strip().split("\\R")));

    @Test
    void firstReplyOfMeeting110ListsTheMarkdownOutcomeAndReasonLines() {
        String reply = resource("blind-311-call84.txt");
        String error = parse(reply).error;
        assertNotNull(error);
        assertTrue(error.startsWith("结果题必须恰好出现一次，当前 0 次"), error);
        assertListedExactly(nonBlankLinesBefore(reply, "【驱动 1】"), listed(error));
    }

    @Test
    void rewriteOfMeeting110ListsTheReasonItWroteUnderAMarkdownHeading() {
        String reply = resource("blind-311-call85.txt");
        String error = parse(reply).error;
        assertNotNull(error);
        assertTrue(error.contains("结果题 缺少理由"), error);
        List<String> expected = nonBlankLinesBefore(reply, "【驱动 1】");
        assertTrue(expected.remove(0).startsWith("【结果题】"), "the outcome line is read and never listed");
        assertListedExactly(expected, listed(error));
    }

    @Test
    void aFieldTheSectionDoesNotUseAndAClaimPastItsHeadingLineAreListed() {
        String reply = CruxSlice1Fixture.resource("part1b/blind-M1-attempt1.txt");
        String claim = reply.substring(reply.indexOf("【驱动 1】"), reply.indexOf('\n', reply.indexOf("【驱动 1】")));
        String invalid = reply.replaceFirst("(?m)^理由：", "依据：")
                .replace(claim, claim + "\n主张的第二行写在了标题行下面");
        String error = SectionedChineseAnswerParser.blind(invalid, CruxSlice1Fixture.object("outcome.json"),
                fixtureFacts(), 7L).error;
        assertNotNull(error);
        List<String> listed = listed(error);
        assertEquals(2, listed.size(), error);
        assertTrue(listed.get(0).startsWith("依据：我的独立判断"), error);
        assertEquals("主张的第二行写在了标题行下面", listed.get(1));
    }

    @Test
    void aValidReplyWithAPreambleHasNoError() {
        String reply = "以下是我的独立判断。\n\n" + CruxSlice1Fixture.resource("part1b/blind-M1-attempt1.txt");
        assertNull(SectionedChineseAnswerParser.blind(reply, CruxSlice1Fixture.object("outcome.json"),
                fixtureFacts(), 7L).error);
    }

    /** Each listed line is the start of the raw line, so the member can find it in its previous answer. */
    private static void assertListedExactly(List<String> expected, List<String> listed) {
        assertEquals(expected.size(), listed.size(), "listed: " + listed);
        for (int i = 0; i < expected.size(); i++) {
            assertTrue(expected.get(i).startsWith(listed.get(i)), listed.get(i));
            assertEquals(Math.min(120, expected.get(i).length()), listed.get(i).length(), listed.get(i));
        }
    }

    private static List<String> nonBlankLinesBefore(String reply, String marker) {
        List<String> lines = new ArrayList<>();
        for (String line : reply.substring(0, reply.indexOf(marker)).split("\\R")) {
            if (!line.isBlank()) lines.add(line.strip());
        }
        return lines;
    }

    static List<String> listed(String error) {
        int start = error.indexOf(SectionedChineseAnswerParser.UNREAD_INTRO);
        if (start < 0) return List.of();
        List<String> lines = new ArrayList<>();
        for (String line : error.substring(start + SectionedChineseAnswerParser.UNREAD_INTRO.length()).split("\n")) {
            if (!line.isBlank()) lines.add(line.strip());
        }
        return lines;
    }

    private static Set<String> fixtureFacts() {
        Set<String> ids = new LinkedHashSet<>();
        for (Object raw : JSON.parseArray(CruxSlice1Fixture.resource("visible-facts.json"))) {
            ids.add(((JSONObject) raw).getString("id"));
        }
        return ids;
    }

    private static SectionedChineseAnswerParser.Parsed parse(String reply) {
        return SectionedChineseAnswerParser.blind(reply, OUTCOME, VISIBLE, 311L);
    }

    private static String resource(String path) {
        try (InputStream stream = SectionedChineseAnswerParserUnreadLinesTest.class
                .getResourceAsStream("/crux-110/" + path)) {
            assertNotNull(stream, path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
