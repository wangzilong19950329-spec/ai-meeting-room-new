package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;

import static com.aimeeting.room.service.EvidenceCaliberFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiEvidenceSearchCaliberTest {
    private EvidenceCaliberFixture api;

    @BeforeEach void setUp() throws IOException { api = new EvidenceCaliberFixture(); }
    @AfterEach void close() { api.close(); }

    @Test
    void l5DifferentBondsReachReviewAndItsContradictionKeepsTheChangeAsALead() {
        JSONObject answer = yieldAnswer(true, true);
        api.answers(answer, answer);

        String reason = "26附息国债10与26附息国债16是两只债券，不能拼成同一工具的变化";
        api.review(obj("verdict", "CONTRADICT", "answer", null, "reason", reason));
        assertReviewedLead(api.packet(yieldQuestion(true)), reason);
    }

    @Test
    void l6CmtAndOtcReachReviewAndItsContradictionKeepsTheChangeAsALead() {
        JSONObject answer = yieldAnswer(false, true);
        api.answers(answer, answer);

        String reason = "Treasury CMT与OTC场外报价不是同一序列";
        api.review(obj("verdict", "CONTRADICT", "answer", null, "reason", reason));
        assertReviewedLead(api.packet(yieldQuestion(false)), reason);
    }

    @Test
    void l6BothCmtEndpointsVerifyTheEighteenBasisPointChange() {
        JSONObject answer = yieldAnswer(false, false);
        api.answers(answer, answer);
        api.confirm(answer);

        JSONObject packet = api.packet(yieldQuestion(false));

        assertVerified(packet);
        assertEquals("18", packet.getJSONArray("claims").getJSONObject(0).getString("value"));
    }

    @Test
    void l3CashFlowRmbReachesReviewWithoutProgramPartialRetention() {
        api.answers(buyback(true), buyback(true));
        String reason = "现金流18.36亿元对应2.74亿美元，不能充当回购2.21亿美元的人民币金额";
        api.review(obj("verdict", "CONTRADICT", "answer", null, "reason", reason));

        JSONObject packet = api.packet(buybackQuestion());
        assertReviewedLead(packet, reason);
        JSONObject lead = packet.getJSONArray("provisionalClaims").getJSONObject(0);
        assertEquals(buyback(true).getJSONObject("answer").getString("statement"), lead.getString("statement"));
        assertEquals(buyback(true).getJSONArray("components"), lead.getJSONArray("components"));
        assertFalse(lead.containsKey("rejectedComponents"), "the program must not retain only its preferred meanings");
        assertTrue(api.prompt("b", "review").contains(quote("cashFlow")), "review the disputed number too");
    }

    @Test
    void l3ShareCountAndDollarBuybackWithoutCashFlowRmbAreAccepted() {
        api.answers(buyback(false), buyback(false));
        api.confirm(buyback(false));

        JSONObject packet = api.packet(buybackQuestion());

        assertVerified(packet);
        String statement = packet.getJSONArray("claims").getJSONObject(0).getString("statement");
        assertAll(() -> assertTrue(statement.contains("1,795"), statement),
                () -> assertTrue(statement.contains("2.21"), statement),
                () -> assertFalse(statement.contains("18.36"), statement));
    }

    @ParameterizedTest(name = "equivalent amount: {0}")
    @ValueSource(strings = {"USD", "CNY"})
    void equivalentAmountsInDifferentUnitsAreOneVerifiedFact(String currency) {
        boolean usd = "USD".equals(currency);
        String metric = usd ? "股份回购" : "现金及现金等价物";
        String period = usd ? PERIOD : "2026-09-30";
        String firstUnit = usd ? "百万美元" : "百万元人民币";
        String secondUnit = usd ? "亿美元" : "亿元人民币";
        String quote = quote(usd ? "buyback" : "cashBalance");
        JSONObject first = amount(usd ? "221" : "192143", firstUnit, metric, GROUP, period, quote);
        JSONObject second = amount(usd ? "2.21" : "1921.43", secondUnit, metric, GROUP, period, quote);
        first.getJSONObject("answer").getJSONObject("caliber").put("currency", currency);
        second.getJSONObject("answer").getJSONObject("caliber").put("currency", currency);
        api.answers(first, second);
        api.confirm(first);
        JSONObject question = question("【最新】【公司】截至2026-11-30，" + metric + "是多少？",
                caliber(metric, secondUnit, currency, GROUP, period));

        JSONObject packet = api.packet(question);

        assertVerified(packet);
        assertEquals(1, packet.getJSONArray("claims").size());
        assertTrue(packet.getJSONArray("provisionalClaims").isEmpty(), "equal units must not create disputed leads");
    }

    @Test
    void unequalBuybackAmountsReachReviewAndItsUncertaintyKeepsALead() {
        api.answers(amount("2.21", "亿美元", "股份回购", GROUP, PERIOD, quote("buyback")),
                amount("2.74", "亿美元", "股份回购", GROUP, PERIOD, quote("differentBuyback")));

        JSONObject packet = api.packet(buybackQuestion());

        assertReviewedLead(packet, "原文不足以确认");
        String prompt = api.prompt("b", "review");
        assertTrue(prompt.contains("2.21") && prompt.contains("2.74"), "review must receive both conflicting quantities");
        JSONObject sides = packet.getJSONObject("audit").getJSONObject("sides");
        assertEquals("2.21", sides.getJSONObject("A").getString("value"));
        assertEquals("2.74", sides.getJSONObject("B").getString("value"));
        assertEquals(Boolean.FALSE, packet.getJSONObject("audit").getBoolean("numericAgreement"));
    }

    @ParameterizedTest(name = "question mismatch: {0}")
    @ValueSource(strings = {"metric", "scope", "period", "currency", "unit"})
    void questionCaliberDifferencesAreJudgedByTheReviewer(String field) {
        JSONObject answer = amount("2.21", "亿美元", "股份回购", GROUP, PERIOD, quote("buyback"));
        JSONObject question = buybackQuestion();
        String expected = differentCaliber(field);
        question.getJSONObject("caliber").put(field, expected);
        api.answers(answer, answer);
        String reason = "原文口径为" + answer.getJSONObject("answer").getJSONObject("caliber").getString(field)
                + "，不能回答题目要求的" + expected;
        api.review(obj("verdict", "CONTRADICT", "answer", null, "reason", reason));

        assertReviewedLead(api.packet(question), reason);
    }

    @Test
    void equalAmountsWithDifferentScopeLabelsStillRequireReview() {
        JSONObject group = amount("2.21", "亿美元", "股份回购", GROUP, PERIOD, quote("buyback"));
        JSONObject segment = amount("2.21", "亿美元", "股份回购", "中国电商分部", PERIOD,
                quote("segmentBuyback"));
        api.answers(group, segment);
        api.confirm(group);

        JSONObject packet = api.packet(buybackQuestion());
        assertVerified(packet);
        JSONObject sides = packet.getJSONObject("audit").getJSONObject("sides");
        assertEquals("VERIFIED", sides.getJSONObject("A").getString("status"));
        assertEquals("VERIFIED", sides.getJSONObject("B").getString("status"),
                "scope labels must not discard B before its review of A");
        assertEquals(1, api.reviews(), "B must review A's group claim even though B originally reported a segment");
        assertTrue(api.prompt("b", "review").contains(quote("buyback")));
        assertEquals(GROUP, packet.getJSONArray("claims").getJSONObject(0).getJSONObject("caliber").getString("scope"));
    }

    @Test
    void aNumbersScopeMismatchReachesReviewInsteadOfAStringComparison() {
        JSONObject answer = amount("2.21", "亿美元", "股份回购", GROUP, PERIOD,
                quote("segmentBuyback"));
        // Keep the fact's group scope while the number declares its actual segment scope.
        JSONObject numberCaliber = JSON.parseObject(answer.getJSONObject("answer").getJSONObject("caliber").toJSONString());
        numberCaliber.put("scope", "中国电商分部");
        answer.getJSONArray("components").getJSONObject(0).put("caliber", numberCaliber);
        api.answers(answer, answer);
        String reason = "数字属于中国电商分部，不能当作阿里巴巴集团整体回购";
        api.review(obj("verdict", "CONTRADICT", "answer", null, "reason", reason));

        assertReviewedLead(api.packet(buybackQuestion()), reason);
    }

    @Test
    void bothSidesAreAskedForEachNumbersCaliberAndItsOwnQuote() {
        api.answers(yieldAnswer(false, false), yieldAnswer(false, false));
        api.packet(yieldQuestion(false));

        for (String side : List.of("a", "b")) {
            String prompt = api.prompt(side, "extract");
            assertQuestionCaliber(prompt, yieldQuestion(false).getJSONObject("caliber"));
            assertTrue(prompt.matches("(?s).*(每个|每一|逐个|逐项|各个).*(数字|数值|数).*口径.*"),
                    "the answer contract must request caliber for every number: " + prompt);
            assertTrue(prompt.contains("components") && prompt.contains("caliber") && prompt.contains("quote"), prompt);
            assertTrue(prompt.matches("(?s).*components.*caliber.*"),
                    "the per-number answer template must carry caliber, not only the question header");
            assertFalse(prompt.contains("逐字复制问题") || prompt.contains("照抄问题"),
                    "source caliber must not be manufactured by copying the question: " + prompt);
            assertTrue(prompt.matches("(?s).*(原文|来源|页面).*(实际口径|实际.*口径|口径.*实际).*"),
                    "request the actual caliber stated by the source: " + prompt);
        }
    }

    @Test
    void reviewerSeesTheQuestionAndEveryNumbersCaliberAndMustCompareThem() {
        JSONObject answer = yieldAnswer(false, false);
        // B's missing answer forces directed review; it does not bypass the quote checker.
        JSONObject absent = JSON.parseObject(answer.toJSONString());
        absent.put("answer", null);
        absent.put("reason", "尚未找到数值");
        api.answers(answer, absent);
        JSONObject confirmed = JSON.parseObject(answer.toJSONString());
        confirmed.put("verdict", "CONFIRM");
        confirmed.put("reason", "两端均为财政部CMT十年期收益率");
        api.review(confirmed);

        JSONObject packet = api.packet(yieldQuestion(false));

        assertVerified(packet);
        String prompt = api.prompt("b", "review");
        assertQuestionCaliber(prompt, yieldQuestion(false).getJSONObject("caliber"));
        assertAll(
                () -> assertTrue(prompt.contains("4.75") && prompt.contains("4.93"), prompt),
                () -> assertTrue(prompt.matches("(?s).*\"value\"\\s*:\\s*\"4\\.75\".*"),
                        "review must receive the first number, not only an empty components template"),
                () -> assertTrue(prompt.matches("(?s).*\"value\"\\s*:\\s*\"4\\.93\".*"),
                        "review must receive the second number, not only an empty components template"),
                () -> assertTrue(prompt.matches("(?s).*(每个|每一|逐个|各个).*(数字|数值|数).*口径.*"), prompt),
                () -> assertTrue(prompt.matches("(?s).*(问题|题目).*口径.*(核对|检查|一致|匹配|对照).*"), prompt));
    }

    @Test
    void verifiedFactRetainsTheNumberCalibersAndQuoteBindings() {
        JSONObject answer = yieldAnswer(false, false);
        api.answers(answer, answer);
        api.confirm(answer);

        JSONObject packet = api.packet(yieldQuestion(false));

        assertVerified(packet);
        JSONObject claim = packet.getJSONArray("claims").getJSONObject(0);
        assertEquals(answer.getJSONObject("answer").getJSONObject("caliber"), claim.getJSONObject("caliber"));
        assertEquals(answer.getJSONArray("components"), claim.getJSONArray("components"),
                "merging must retain the caliber and quote attached to each number");
    }

    static void assertVerified(JSONObject packet) {
        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        assertFalse(packet.getJSONArray("claims").isEmpty(), packet.toJSONString());
        JSONObject review = packet.getJSONObject("audit").getJSONObject("sides").getJSONObject("B").getJSONObject("review");
        assertNotNull(review, "every fact needs the other side's review");
        assertEquals("CONFIRM", review.getString("verdict"));
        assertEquals("VERIFIED", review.getString("status"));
    }

    private void assertReviewedLead(JSONObject packet, String reason) {
        JSONObject sides = packet.getJSONObject("audit").getJSONObject("sides");
        assertAll(
                () -> assertEquals("VERIFIED", sides.getJSONObject("A").getString("status"), sides.toJSONString()),
                () -> assertEquals("VERIFIED", sides.getJSONObject("B").getString("status"), sides.toJSONString()),
                () -> assertEquals(1, api.reviews(), "meaning errors must reach the reviewer"),
                () -> assertTrue(api.prompt("b", "review").contains("components")),
                () -> assertNotEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString()),
                () -> assertTrue(packet.getJSONArray("claims").isEmpty(), packet.toJSONString()),
                () -> {
                    assertFalse(packet.getJSONArray("provisionalClaims").isEmpty(), "retain the reviewed claim as a lead");
                    assertTrue(packet.getJSONArray("provisionalClaims").getJSONObject(0).getString("limitation").contains(reason),
                            "the lead must carry the reviewer's reason: " + packet);
                    assertEquals(reason, sides.getJSONObject("B").getJSONObject("review").getString("reason"));
                });
    }

    static void assertQuestionCaliber(String prompt, JSONObject caliber) {
        for (String field : List.of("metric", "unit", "currency", "scope", "period", "series", "instrument")) {
            if (caliber.containsKey(field)) assertTrue(prompt.contains(caliber.getString(field)), "missing " + field + " in prompt: " + prompt);
        }
        if (caliber.getBooleanValue("sameSeries")) assertTrue(prompt.contains("sameSeries") || prompt.contains("同一序列"), prompt);
    }

    private static String differentCaliber(String field) {
        switch (field) {
            case "metric": return "经营现金流";
            case "scope": return "中国电商分部";
            case "period": return "2026-01-01至2026-09-30";
            case "currency": return "CNY";
            case "unit": return "吨";
            default: throw new AssertionError(field);
        }
    }
}
