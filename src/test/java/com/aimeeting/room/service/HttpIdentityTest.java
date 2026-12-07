package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * User decision 2026-12-07: the program names itself in every request instead of passing as a browser. The
 * StockWatch* files are the user's own work in progress and were left out of that change on purpose.
 */
class HttpIdentityTest {
    @Test
    void theIdentityNamesThisProgram() {
        assertTrue(HttpIdentity.USER_AGENT.startsWith("ai-meeting-room/"), HttpIdentity.USER_AGENT);
        assertFalse(HttpIdentity.USER_AGENT.contains("Mozilla"));
    }

    @Test
    void noMainSourceSendsABrowserUserAgentOutsideTheStockWatchFiles() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                if (file.getFileName().toString().startsWith("StockWatch")) continue;
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).contains("\"Mozilla/")) offenders.add(file + ":" + (i + 1));
                }
            }
        }
        assertEquals(List.of(), offenders);
    }

    /** User decision 2026-12-07: no request claims to come from a page it did not (a Referer of Eastmoney's site). */
    @Test
    void noMainSourceClaimsAReferringPageOutsideTheStockWatchFiles() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                if (file.getFileName().toString().startsWith("StockWatch")) continue;
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).contains("header(\"Referer\"")) offenders.add(file + ":" + (i + 1));
                }
            }
        }
        assertEquals(List.of(), offenders);
    }
}
