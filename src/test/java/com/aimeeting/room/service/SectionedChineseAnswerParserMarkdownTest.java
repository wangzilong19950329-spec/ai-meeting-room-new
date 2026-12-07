package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SectionedChineseAnswerParserMarkdownTest {
    private static final Set<String> SYNTHETIC_VISIBLE = Set.of("F-1", "F-2", "L-1", "G-4");
    private static final List<String> OPTION_KEYS = List.of("A", "B", "C", "D", "E");
    private static final Pattern FIELD_LINE = Pattern.compile(
            "(?m)^(理由|依据|我的预测|什么情况说明我错了|对结果题的影响|重要性)：([ \\t]*)");

    static Stream<Arguments> realReplies() {
        return Stream.of(
                Arguments.of("reply-6.txt", "visible-304.json", 304L, new int[]{3, 23, 40, 29, 5}),
                Arguments.of("reply-7.txt", "visible-304.json", 304L, new int[]{3, 22, 38, 31, 6}),
                Arguments.of("reply-11.txt", "visible-305.json", 305L, new int[]{3, 19, 34, 38, 6}),
                Arguments.of("reply-12.txt", "visible-305.json", 305L, new int[]{3, 16, 33, 40, 8})
        );
    }

    static Stream<Arguments> syntheticVariants() {
        return Stream.of(
                Arguments.of("markdown headings",
                        (UnaryOperator<String>) SectionedChineseAnswerParserMarkdownTest::withMarkdownHeadings),
                Arguments.of("bold labels",
                        (UnaryOperator<String>) SectionedChineseAnswerParserMarkdownTest::withBoldLabels),
                Arguments.of("bold percentages",
                        (UnaryOperator<String>) SectionedChineseAnswerParserMarkdownTest::withBoldPercentages),
                Arguments.of("bullet bold labels",
                        (UnaryOperator<String>) SectionedChineseAnswerParserMarkdownTest::withBulletBoldLabels)
        );
    }

    @ParameterizedTest(name = "real reply validity: {0}")
    @MethodSource("realReplies")
    void realRepliesParseWithValidOutcomeAndDrivers(
            String replyFile, String visibleFile, long memberId, int[] ignoredStated) {
        SectionedChineseAnswerParser.Parsed parsed = parseReal(replyFile, visibleFile, memberId);

        assertNull(parsed.error, () -> replyFile + " failed with error: " + parsed.error);
        assertEquals(1, parsed.answers.size(), replyFile);
        JSONObject probabilities = parsed.answers.getJSONObject(0).getJSONObject("probabilities");
        assertNotNull(probabilities, replyFile);
        assertEquals(Set.copyOf(OPTION_KEYS), probabilities.keySet(), replyFile);
        double sum = 0;
        for (String key : OPTION_KEYS) {
            sum += probabilities.getDoubleValue(key);
        }
        assertEquals(1.0, sum, 1e-9, replyFile);

        int driverCount = parsed.drivers.size();
        assertTrue(driverCount >= 3 && driverCount <= 5,
                () -> replyFile + " expected 3–5 drivers, got " + driverCount);
        for (int i = 0; i < driverCount; i++) {
            JSONObject driver = parsed.drivers.getJSONObject(i);
            String prefix = replyFile + " driver " + (i + 1) + " ";
            for (String field : List.of("claim", "basis", "prediction", "falsifier", "outcomeImpact")) {
                String value = driver.getString(field);
                assertNotNull(value, prefix + field);
                assertFalse(value.isBlank(), prefix + field + " must not be blank");
            }
            JSONArray factIds = driver.getJSONArray("factIds");
            assertNotNull(factIds, prefix + "factIds");
            assertFalse(factIds.isEmpty(), prefix + "must cite at least one factId");
            int importance = driver.getIntValue("importance");
            assertTrue(importance >= 1 && importance <= 5,
                    () -> prefix + "importance must be 1–5, got " + importance);
        }
    }

    @ParameterizedTest(name = "real reply probabilities: {0}")
    @MethodSource("realReplies")
    void realRepliesMatchStatedNormalizedProbabilities(
            String replyFile, String visibleFile, long memberId, int[] stated) {
        SectionedChineseAnswerParser.Parsed parsed = parseReal(replyFile, visibleFile, memberId);

        assertNull(parsed.error, () -> replyFile + " failed with error: " + parsed.error);
        assertEquals(1, parsed.answers.size(), replyFile);
        JSONObject probabilities = parsed.answers.getJSONObject(0).getJSONObject("probabilities");
        double total = 0;
        for (int pct : stated) {
            total += pct;
        }
        for (int i = 0; i < OPTION_KEYS.size(); i++) {
            String key = OPTION_KEYS.get(i);
            assertEquals(stated[i] / total, probabilities.getDoubleValue(key), 1e-9,
                    replyFile + " option " + key);
        }
    }

    @ParameterizedTest(name = "real reply strips markdown: {0}")
    @MethodSource("realReplies")
    void realRepliesContainNoMarkdownEmphasisOrHeadingHashes(
            String replyFile, String visibleFile, long memberId, int[] ignoredStated) {
        SectionedChineseAnswerParser.Parsed parsed = parseReal(replyFile, visibleFile, memberId);

        assertNull(parsed.error, () -> replyFile + " failed with error: " + parsed.error);
        for (int i = 0; i < parsed.drivers.size(); i++) {
            JSONObject driver = parsed.drivers.getJSONObject(i);
            String prefix = replyFile + " driver " + (i + 1) + " ";
            String claim = driver.getString("claim");
            assertNotNull(claim, prefix + "claim");
            assertFalse(claim.startsWith("#"), () -> prefix + "claim starts with #: " + claim);
            for (String field : List.of("claim", "basis", "prediction", "falsifier", "outcomeImpact")) {
                String value = driver.getString(field);
                assertNotNull(value, prefix + field);
                assertFalse(value.contains("**"), () -> prefix + field + " contains **: " + value);
            }
        }
        JSONArray reasons = parsed.answers.getJSONObject(0).getJSONArray("reasons");
        assertNotNull(reasons, replyFile);
        assertFalse(reasons.isEmpty(), replyFile);
        for (int i = 0; i < reasons.size(); i++) {
            String text = reasons.getJSONObject(i).getString("text");
            assertNotNull(text, replyFile + " reason " + i);
            assertFalse(text.contains("**"), () -> replyFile + " reason contains **: " + text);
        }
    }

    @ParameterizedTest(name = "synthetic markdown matches plain: {0}")
    @MethodSource("syntheticVariants")
    void syntheticMarkdownVariantsMatchPlainParseResult(
            String variantName, UnaryOperator<String> transform) {
        String plain = CruxSlice2aTextFixture.reply("甲");
        SectionedChineseAnswerParser.Parsed expected = parseSynthetic(plain);
        assertNull(expected.error, () -> "plain baseline failed: " + expected.error);

        SectionedChineseAnswerParser.Parsed actual = parseSynthetic(transform.apply(plain));
        assertNull(actual.error, () -> variantName + " failed with error: " + actual.error);

        assertEquals(expected.answers.size(), actual.answers.size(), variantName);
        JSONObject expectedProbabilities = expected.answers.getJSONObject(0).getJSONObject("probabilities");
        JSONObject actualProbabilities = actual.answers.getJSONObject(0).getJSONObject("probabilities");
        assertEquals(expectedProbabilities.keySet(), actualProbabilities.keySet(), variantName);
        for (String key : OPTION_KEYS) {
            assertEquals(expectedProbabilities.getDoubleValue(key),
                    actualProbabilities.getDoubleValue(key), 1e-9, variantName + " option " + key);
        }

        assertEquals(expected.drivers.size(), actual.drivers.size(), variantName);
        for (int i = 0; i < expected.drivers.size(); i++) {
            JSONObject expectedDriver = expected.drivers.getJSONObject(i);
            JSONObject actualDriver = actual.drivers.getJSONObject(i);
            String prefix = variantName + " driver " + (i + 1) + " ";
            for (String field : List.of("claim", "basis", "prediction", "falsifier", "outcomeImpact")) {
                assertEquals(expectedDriver.getString(field), actualDriver.getString(field), prefix + field);
            }
            assertEquals(expectedDriver.getIntValue("importance"),
                    actualDriver.getIntValue("importance"), prefix + "importance");
            assertEquals(expectedDriver.getJSONArray("factIds").toJavaList(String.class),
                    actualDriver.getJSONArray("factIds").toJavaList(String.class), prefix + "factIds");
        }
    }

    @Test
    void boldReplyMissingDriver2BasisStillReportsMissingBasisError() {
        String bold = toBoldReply(CruxSlice2aTextFixture.reply("甲"));
        String driver2BasisLine = "**依据：** \t" + CruxSlice2aTextFixture.bases("甲").get(1) + " \t\n";
        assertTrue(bold.contains(driver2BasisLine));

        SectionedChineseAnswerParser.Parsed parsed = parseSynthetic(bold.replace(driver2BasisLine, ""));

        assertNotNull(parsed.error);
        assertTrue(parsed.error.contains("驱动 2 缺少依据"), parsed.error);
    }

    @Test
    void boldReplyWithPercentagesSummingTo90StillReportsSumError() {
        String bold = toBoldReply(CruxSlice2aTextFixture.reply("甲"))
                .replace("±10%以内：**38%**", "±10%以内：**28%**");

        SectionedChineseAnswerParser.Parsed parsed = parseSynthetic(bold);

        assertEquals("结果题五档概率之和必须为 100±1%", parsed.defects);
    }

    private static SectionedChineseAnswerParser.Parsed parseReal(
            String replyFile, String visibleFile, long memberId) {
        JSONObject outcome = JSON.parseObject(markdownResource("outcome.json"));
        Set<String> visibleFacts = new LinkedHashSet<>(
                JSON.parseArray(markdownResource(visibleFile)).toJavaList(String.class));
        return SectionedChineseAnswerParser.blind(markdownResource(replyFile), outcome, visibleFacts, memberId);
    }

    private static SectionedChineseAnswerParser.Parsed parseSynthetic(String reply) {
        return SectionedChineseAnswerParser.blind(
                reply, CruxSlice1Fixture.object("outcome.json"), SYNTHETIC_VISIBLE, 42L);
    }

    private static String toBoldReply(String plain) {
        return withBoldPercentages(withBoldLabels(withMarkdownHeadings(plain)));
    }

    private static String withMarkdownHeadings(String plain) {
        return plain.replaceAll("(?m)^【结果题】", "## 【结果题】")
                .replaceAll("(?m)^【驱动 ", "### 【驱动 ");
    }

    private static String withBoldLabels(String plain) {
        return FIELD_LINE.matcher(plain).replaceAll("**$1：**$2");
    }

    private static String withBoldPercentages(String plain) {
        Matcher line = Pattern.compile("(?m)^([^\\r\\n]*【结果题】[^\\r\\n]*)$").matcher(plain);
        StringBuilder out = new StringBuilder();
        while (line.find()) {
            String replaced = line.group(1).replaceAll("([：:])([+-]?\\d+(?:\\.\\d+)?%)", "$1**$2**");
            line.appendReplacement(out, Matcher.quoteReplacement(replaced));
        }
        line.appendTail(out);
        return out.toString();
    }

    private static String withBulletBoldLabels(String plain) {
        return FIELD_LINE.matcher(plain).replaceAll("- **$1：**$2");
    }

    private static String markdownResource(String name) {
        try (InputStream stream = SectionedChineseAnswerParserMarkdownTest.class
                .getResourceAsStream("/crux-markdown/" + name)) {
            assertNotNull(stream, "missing classpath fixture /crux-markdown/" + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }
}
