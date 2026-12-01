package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.util.List;

import static com.aimeeting.room.service.EvidenceCaliberFixture.*;
import static org.junit.jupiter.api.Assertions.*;

/** C3: mechanical checks gate review; the other model decides what the sources mean. */
class ApiEvidenceSearchReviewTest {
    private static final String QUESTION = "【当日】【市场】截至2026-11-30，收盘指数是多少点？";
    private static final String QUOTE = "2026-11-30，收盘指数为53点。";
    private static final String CLOUD_QUOTE = "截至2026年9月30日止三个月，云智能集团收入同比增长53%。";
    private static final String CLOUD_PERIOD = "截至2026-11-30已披露的最新财务季度";
    private EvidenceCaliberFixture api;

    @BeforeEach void setUp() throws IOException { api = new EvidenceCaliberFixture(); }
    @AfterEach void close() { api.close(); }

    @ParameterizedTest(name = "different pages: {0}")
    @ValueSource(strings = {"CONFIRM", "UNSURE", "CONTRADICT"})
    void agreeingDifferentPagesAlwaysAskBToReviewA(String verdict) {
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        String reason = "CONFIRM".equals(verdict) ? "原文支持同一天的收盘数值"
                : "UNSURE".equals(verdict) ? "页面未说明是否为最终收盘" : "页面实际为盘中报价，不能当作收盘";
        api.review(review(verdict, reason, "CONFIRM".equals(verdict) ? answer : null));

        JSONObject packet = replay(QUESTION, answer, answer, QUOTE);

        assertAll(
                () -> assertReviewed(packet, verdict),
                () -> assertTrue(api.prompt("b", "review").contains(api.pageUrl("a")), "B must read A's source"),
                () -> {
                    if ("CONFIRM".equals(verdict)) assertFact(packet, "53");
                    else assertLead(packet, reason);
                });
        if (!"CONFIRM".equals(verdict)) {
            assertFalse(packet.getJSONArray("provisionalClaims").toJSONString().contains("同一页面"),
                    "different sources must not be described as a shared page");
        }
    }

    @ParameterizedTest(name = "meeting 104 cloud growth: {0}")
    @ValueSource(strings = {"市场", "公司"})
    void cloudGrowthWithCopiedQuestionPeriodReachesReview(String category) {
        ReflectionTestUtils.setField(api.search, "holdCompany", true);
        JSONObject question = cloudQuestion(category);
        JSONObject answer = cloudAnswer();
        api.confirm(answer);

        JSONObject packet = replay(request(question), answer, answer, CLOUD_QUOTE);

        assertAll(
                () -> assertReviewed(packet, "CONFIRM"),
                () -> assertTrue(api.prompt("b", "review").contains(PERIOD)
                        && api.prompt("b", "review").contains(CLOUD_PERIOD)),
                () -> {
                    if ("市场".equals(category)) assertFact(packet, "53");
                    else {
                        assertLead(packet, "验证期");
                        assertEquals("TWO_MODEL_HELD", packet.getJSONArray("provisionalClaims")
                                .getJSONObject(0).getString("reviewMethod"));
                    }
                });
    }

    @ParameterizedTest(name = "unbacked date: {0}")
    @ValueSource(strings = {"answer", "component"})
    void datesWithoutQuoteOrPageDateSupportAreReviewHints(String location) {
        String content = "收盘指数为53点。\n期初指数为10点。\n期末指数为20点。";
        JSONObject answer = "answer".equals(location)
                ? direct("53", "点", "2026-11-30", "收盘指数为53点。")
                : computed("10", "点", "difference", "10", "20", "期初指数为10点。", "期末指数为20点。");
        api.confirm(answer);

        JSONObject packet = replay(QUESTION, answer, answer, "2026-11-29", content, 10_000);

        assertAll(
                () -> assertReviewed(packet, "CONFIRM"),
                () -> assertFact(packet, "answer".equals(location) ? "53" : "10"),
                () -> assertHint(packet, "(?is).*(not backed|日期.{0,40}(缺少|未|无法|没有)|"
                        + "(缺少|未|无法|没有).{0,40}日期).*", "2026-11-30"));
    }

    @Test
    void unsupportedRatioOperationIsReviewedWithAnAuditHint() {
        String first = "2026-08-31，收入为10亿美元。";
        String last = "2026-11-30，收入为20亿美元。";
        JSONObject answer = computed("2", "倍", "ratio", "10", "20", first, last);
        api.confirm(answer);

        JSONObject packet = replay("【区间】【市场】收入期末相对期初的倍数是多少？", answer, answer, first + "\n" + last);

        assertAll(
                () -> assertReviewed(packet, "CONFIRM"),
                () -> assertFact(packet, "2"),
                () -> assertHint(packet, "(?is).*(unknown operation.{0,20}ratio|不支持.{0,40}ratio|"
                        + "ratio.{0,40}(不支持|无法|未校验|未核算)).*", "ratio"));
    }

    @ParameterizedTest(name = "unit doubt: {0}")
    @ValueSource(strings = {"magnitude", "conversion"})
    void unitAndMagnitudeDoubtsReachReviewWithHints(String doubt) {
        JSONObject answer;
        String content;
        String question;
        if ("magnitude".equals(doubt)) {
            content = quote("buyback");
            answer = amount("221", "百万美元", "股份回购", GROUP, PERIOD, content);
            answer.getJSONObject("answer").put("unit", "亿美元");
            question = request(buybackQuestion());
        } else {
            answer = yieldAnswer(false, false);
            answer.getJSONArray("components").getJSONObject(1).getJSONObject("caliber").put("unit", "收益指数");
            content = quote("usStart") + "\n" + quote("usCmtEnd");
            question = request(yieldQuestion(false));
        }
        String reason = "原始单位与声明单位不符，数量级不能这样换算";
        api.review(review("CONTRADICT", reason, null));

        JSONObject packet = replay(question, answer, answer, content);

        assertAll(
                () -> assertReviewed(packet, "CONTRADICT"),
                () -> assertLead(packet, reason),
                () -> assertHint(packet, "(?is).*(单位.{0,50}(不符|不一致|疑|无法|不同)|"
                        + "量级.{0,40}(不符|疑|不一致)|unit.{0,40}(mismatch|convert|doubt)).*", "单位"));
    }

    @ParameterizedTest(name = "veto: {0}")
    @ValueSource(strings = {"quote", "pageAfterAsOf", "latestAfterAsOf", "number", "componentNumber",
            "difference", "difference_bp", "percent_change"})
    void mechanicalVetoesDiscardBothAnswersEvenIfTheReviewerWouldConfirm(String veto) {
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        String question = QUESTION;
        String date = "2026-11-30";
        String content = QUOTE;
        String problem;
        switch (veto) {
            case "quote":
                answer.getJSONArray("quotes").getJSONObject(0).put("text", "2026-11-30，收盘指数为54点。");
                answer.getJSONObject("answer").put("value", "54");
                problem = "verbatim";
                break;
            case "pageAfterAsOf": date = "2026-12-02"; problem = "after asOf"; break;
            case "latestAfterAsOf":
                question = "【最新】【市场】截至2026-12-01，最新已公布的指数是多少？";
                answer.getJSONObject("answer").put("period", "2026-12-02");
                problem = "latest published figure";
                break;
            case "number": answer.getJSONObject("answer").put("value", "54"); problem = "not in quotes"; break;
            default:
                String first = "2026-08-31，收益率为4%。";
                String last = "2026-11-30，收益率为5%。";
                content = first + "\n" + last;
                question = "【区间】【市场】收益率变化多少？";
                String operation = "componentNumber".equals(veto) ? "difference" : veto;
                answer = computed("difference_bp".equals(veto) ? "200" : "percent_change".equals(veto) ? "50" : "2",
                        "difference_bp".equals(veto) ? "基点" : "%", operation, "4", "5", first, last);
                if ("componentNumber".equals(veto)) {
                    answer.getJSONArray("components").getJSONObject(0).put("value", "3");
                    problem = "not in its quote";
                } else problem = "computed";
        }
        api.confirm(answer);

        JSONObject packet = replay(question, answer, answer, date, content, 10_000);

        assertDiscarded(packet, problem);
    }

    @ParameterizedTest(name = "discard audit: {0}")
    @ValueSource(strings = {"direct", "computed", "forgedQuote", "latePage"})
    void discardedAnswerAuditRetainsValuesQuoteTextUrlsAndReasons(String kind) {
        String first = "2026-08-31，收益率为4%。";
        String last = "2026-11-30，收益率为5%。";
        boolean computed = "computed".equals(kind);
        String cited = "forgedQuote".equals(kind) ? "2026-11-30，收盘指数为54点。" : QUOTE;
        JSONObject answer = computed ? computed("200", "基点", "difference_bp", "4", "5", first, last)
                : direct("latePage".equals(kind) ? "53" : "54", "点", "2026-11-30", cited);
        String question = computed ? "【区间】【市场】收益率变化多少基点？" : QUESTION;
        api.confirm(answer);

        JSONObject packet = replay(question, answer, answer, "latePage".equals(kind) ? "2026-12-02" : "2026-11-30",
                QUOTE + "\n" + first + "\n" + last, 10_000);

        assertDiscarded(packet, computed ? "computed" : "forgedQuote".equals(kind) ? "verbatim"
                : "latePage".equals(kind) ? "after asOf" : "not in quotes");
        for (String side : List.of("A", "B")) {
            JSONObject audit = side(packet, side);
            assertEquals(List.of(computed ? 200.0 : "latePage".equals(kind) ? 53.0 : 54.0), audit.getJSONArray("values"));
            JSONArray quotes = audit.getJSONArray("quotes");
            assertNotNull(quotes, "discarded answers must keep their original quotes in audit: " + audit);
            assertEquals(computed ? 2 : 1, quotes.size());
            assertEquals(computed ? first : cited, quotes.getJSONObject(0).getString("text"));
            if (computed) assertEquals(last, quotes.getJSONObject(1).getString("text"));
            for (Object raw : quotes) assertEquals(api.pageUrl(side.toLowerCase()), ((JSONObject) raw).getString("url"));
        }
    }

    @ParameterizedTest(name = "uncheckable answer: {0}")
    @ValueSource(strings = {"noNumber", "noQuote", "unknownPage", "componentNoNumber", "oneComponent", "zeroDivisor"})
    void structurallyUncheckableAnswersStillCannotReachReview(String defect) {
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        String content = QUOTE;
        String question = QUESTION;
        if ("noNumber".equals(defect)) answer.getJSONObject("answer").put("value", "未知");
        else if ("noQuote".equals(defect)) answer.put("quotes", new JSONArray());
        else if ("unknownPage".equals(defect)) answer.getJSONArray("quotes").getJSONObject(0).put("page", "P99");
        else {
            String first = "2026-08-31，指数为0点。";
            String last = "2026-11-30，指数为20点。";
            content = first + "\n" + last;
            question = "【区间】【市场】指数变化多少？";
            answer = computed("20", "点", "zeroDivisor".equals(defect) ? "percent_change" : "difference",
                    "0", "20", first, last);
            if ("componentNoNumber".equals(defect)) answer.getJSONArray("components").getJSONObject(0).put("value", "未知");
            if ("oneComponent".equals(defect)) answer.put("components", List.of(answer.getJSONArray("components").getJSONObject(0)));
        }
        api.confirm(answer);

        JSONObject packet = replay(question, answer, answer, content);

        assertDiscarded(packet, "");
    }

    @ParameterizedTest(name = "reviewer's own answer: {0}")
    @ValueSource(strings = {"badQuote", "differentNumber", "differentCurrency", "noAnswer"})
    void confirmNeedsTheReviewersOwnCheckedNumericallyAgreeingAnswer(String defect) {
        JSONObject answer = direct("53", "美元", "2026-11-30", "2026-11-30，金额为53美元。");
        JSONObject reviewed = JSON.parseObject(answer.toJSONString());
        String content = "2026-11-30，金额为53美元。\n2026-11-30，金额为54美元。\n2026-11-30，金额为53人民币元。";
        if ("badQuote".equals(defect)) reviewed.getJSONArray("quotes").getJSONObject(0).put("text", "金额肯定为53美元。");
        if ("differentNumber".equals(defect)) reviewed = direct("54", "美元", "2026-11-30", "2026-11-30，金额为54美元。");
        if ("differentCurrency".equals(defect)) reviewed = direct("53", "人民币元", "2026-11-30", "2026-11-30，金额为53人民币元。");
        api.review(review("CONFIRM", "复核称一致", "noAnswer".equals(defect) ? null : reviewed));

        JSONObject packet = replay(QUESTION, answer, answer, content);

        assertAll(() -> assertReviewed(packet, "CONFIRM"), () -> assertLead(packet, "复核"));
    }

    @ParameterizedTest(name = "failed agreeing review: {0}")
    @ValueSource(strings = {"http400", "notJson", "missingVerdict"})
    void failedOrUnparsableLegacyReviewOfAgreeingAnswersLeavesAChineseLead(String failure) throws IOException {
        api.close();
        api = new EvidenceCaliberFixture("deepseek");
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        if ("http400".equals(failure)) api.reviewStatus(400);
        else api.reviewText("notJson".equals(failure) ? "这不是JSON" : answer.toJSONString());

        JSONObject packet = replay(QUESTION, answer, answer, QUOTE);

        assertAll(() -> assertTrue(api.reviews() >= 1, "the agreeing claim must be sent for review"),
                () -> assertLead(packet, "复核"));
    }

    @ParameterizedTest(name = "GPT unknown review: {0}")
    @ValueSource(strings = {"http400", "notJson"})
    void failedGptReviewKeepsTheUnknownOutcomePause(String failure) {
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        if ("http400".equals(failure)) api.reviewStatus(400);
        else api.reviewText("这不是JSON");

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class, () -> replay(QUESTION, answer, answer, QUOTE));

        assertEquals("API_OUTCOME_UNKNOWN", rejected.getMessage());
        assertEquals(2, api.reviews(), "keep the existing two-attempt rule");
    }

    @Test
    void noTimeForReviewCannotTurnAgreementIntoAFact() throws IOException {
        api.close();
        api = new EvidenceCaliberFixture("deepseek");
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        api.confirm(answer);

        JSONObject packet = replay(QUESTION, answer, answer, "2026-11-30", QUOTE, 0);

        assertLead(packet, "复核");
        assertTrue(api.calls.isEmpty(), "an expired deadline must not dispatch review work");
    }

    @Test
    void balanceExhaustedDuringAnAgreeingReviewStillStopsTheQuestion() throws IOException {
        api.close();
        api = new EvidenceCaliberFixture("deepseek");
        JSONObject answer = direct("53", "点", "2026-11-30", QUOTE);
        api.reviewStatus(402);

        MeetingReviewedEvidenceService.EvidenceRejected rejected = assertThrows(
                MeetingReviewedEvidenceService.EvidenceRejected.class, () -> replay(QUESTION, answer, answer, QUOTE));

        assertEquals(MeetingReviewedEvidenceService.API_BALANCE_EXHAUSTED, rejected.getMessage());
        assertEquals(1, api.reviews(), "an empty balance is not retried");
    }

    @ParameterizedTest(name = "numeric agreement ignores {0} labels")
    @ValueSource(strings = {"metric", "scope", "period", "series", "instrument"})
    void numericAgreementDoesNotCompareOtherCaliberText(String field) {
        JSONObject first = amount("221", "百万美元", "股份回购", GROUP, PERIOD, quote("buyback"));
        JSONObject second = amount("2.21", "亿美元", "股份回购", GROUP, PERIOD, quote("buyback"));
        // Label differences reach the reviewer; numeric agreement only compares quantities and currencies.
        if ("series".equals(field) || "instrument".equals(field)) {
            first.getJSONObject("answer").getJSONObject("caliber").put(field, "原始披露标签");
        }
        second.getJSONObject("answer").getJSONObject("caliber").put(field, "来源中的另一种表述");
        api.confirm(second);

        JSONObject packet = replay("【最新】【市场】公开披露的股份回购金额是多少？", first, second, quote("buyback"));

        assertAll(() -> assertReviewed(packet, "CONFIRM"), () -> assertFact(packet, "221"));
    }

    @ParameterizedTest(name = "currency must still distinguish amounts: {0}")
    @ValueSource(strings = {"unit", "caliber"})
    void usdAndCnyNeverBecomeNumericAgreement(String location) {
        String quote = "2026-11-30，美元金额221百万美元，人民币金额221百万元人民币。";
        String unitA = "unit".equals(location) ? "百万美元" : "百万";
        String unitB = "unit".equals(location) ? "百万元人民币" : "百万";
        JSONObject a = amount("221", unitA, "金额", GROUP, "2026-11-30", quote);
        JSONObject b = amount("221", unitB, "金额", GROUP, "2026-11-30", quote);
        b.getJSONObject("answer").getJSONObject("caliber").put("currency", "CNY");
        api.confirm(a);

        JSONObject packet = replay("【当日】【市场】截至2026-11-30，金额是多少？", a, b, quote);

        assertLead(packet, "不一致");
        assertEquals(2, packet.getJSONArray("provisionalClaims").size());
        assertEquals(0, api.reviews(), "different currencies remain disputed even if a reviewer would confirm");
    }

    @ParameterizedTest(name = "optional labels: {0}")
    @ValueSource(strings = {"answerCaliber", "components"})
    void checkableDirectQuotesDoNotRequireC2CaliberLabels(String missing) {
        JSONObject answer = amount("2.21", "亿美元", "股份回购", GROUP, PERIOD, quote("buyback"));
        if ("answerCaliber".equals(missing)) answer.getJSONObject("answer").remove("caliber");
        else answer.put("components", new JSONArray());
        api.confirm(answer);

        JSONObject packet = replay(request(buybackQuestion()), answer, answer, quote("buyback"));

        assertAll(() -> assertReviewed(packet, "CONFIRM"), () -> assertFact(packet, "2.21"));
    }

    @Test
    void extractionAndReviewRequireSourceNumbersAndUnitsWithoutConvertingQuotedFigures() {
        JSONObject answer = amount("221", "百万美元", "股份回购", GROUP, PERIOD, quote("buyback"));
        api.answers(answer, answer);
        api.confirm(answer);

        api.packet(buybackQuestion());

        String instruction = "直接从原文取数时，直接答案和每个 component 都必须保留引文中的原始数字和单位，不要换算；"
                + "difference、difference_bp、percent_change 的计算结果仍按上述运算规则填写。";
        assertAll(
                () -> assertTrue(api.prompt("a", "extract").contains(instruction),
                        "A extraction must preserve quoted numbers and units, with computed results exempt"),
                () -> assertTrue(api.prompt("b", "extract").contains(instruction),
                        "B extraction must preserve quoted numbers and units, with computed results exempt"),
                () -> assertTrue(api.prompt("b", "review").contains(instruction),
                        "review must preserve quoted numbers and units, with computed results exempt"));
    }

    @Test
    void reviewerChecklistUsesPageMeaningAndIncludesEveryExperimentAndExistingCheck() {
        JSONObject answer = yieldAnswer(false, false);
        api.answers(answer, obj("answer", null, "reason", "未找到数据"));
        api.confirm(answer);
        JSONObject packet = api.packet(yieldQuestion(false));
        assertFact(packet, "18");
        String prompt = api.prompt("b", "review");
        ApiEvidenceSearchCaliberTest.assertQuestionCaliber(prompt, yieldQuestion(false).getJSONObject("caliber"));
        int start = prompt.indexOf("逐项检查");
        int end = prompt.indexOf("verdict 写", start);
        assertTrue(start >= 0 && end > start, "keep the existing review envelope and checklist");
        String checklist = prompt.substring(start, end);
        assertAll(
                () -> assertMatches(checklist, "(引文|引用).*(页面|原文).*(逐字|出现|找到|存在)", "quote on page"),
                () -> assertMatches(checklist, "(发布|页面).*日期.*(截至|截止)|as.of", "page date vs as-of"),
                () -> assertMatches(checklist, "算术|算式|计算|运算", "arithmetic"),
                () -> assertMatches(checklist, "单位", "units"),
                () -> assertMatches(checklist, "币种|货币", "currency"),
                () -> assertMatches(checklist, "数量级|量级", "magnitude"),
                () -> assertMatches(checklist, "指标", "metric"),
                () -> assertMatches(checklist, "范围|实体|分部", "scope"),
                () -> assertMatches(checklist, "(两端|端点).*(同一|相同).*(序列|工具)", "same series at both ends"),
                () -> assertMatches(checklist, "期间", "data period"),
                () -> assertMatches(checklist, "最新.*(原文|页面|证据)|(原文|页面|证据).*最新", "latest supported by pages"),
                () -> assertMatches(checklist, "更新.*一期", "newer release"),
                () -> assertMatches(checklist, "收盘.*盘中", "close vs intraday"),
                () -> assertMatches(checklist, "数据.*日期.*发布", "data date vs publication date"),
                () -> assertMatches(prompt, "(原文|页面).*(含义|语义)", "judge the meaning of the source"),
                () -> assertMatches(prompt, "(标签|字符串).*(相同|一致)|(相同|一致).*(标签|字符串)", "labels are not proof"),
                () -> assertMatches(prompt, "UNSURE.*(不足|缺少|缺失)|(不足|缺少|缺失).*UNSURE", "missing information stays unsure"));
    }

    private JSONObject replay(String question, JSONObject a, JSONObject b, String content) {
        return replay(question, a, b, "2026-11-30", content, 10_000);
    }

    private JSONObject replay(String question, JSONObject a, JSONObject b, String date, String content, long timeout) {
        return api.search.replay("meeting-c3", question, AS_OF, a,
                List.of(new SourceQuoteCheck.Page("P1", api.pageUrl("a"), date, content)), b,
                List.of(new SourceQuoteCheck.Page("P1", api.pageUrl("b"), date, content)), timeout);
    }

    private static JSONObject direct(String value, String unit, String period, String quote) {
        return obj("answer", obj("value", value, "unit", unit, "period", period, "statement", "所报数值为" + value + unit),
                "quotes", List.of(obj("page", "P1", "text", quote)), "components", new JSONArray(), "operation", "none");
    }

    private static JSONObject computed(String value, String unit, String operation, String first, String last,
                                       String firstQuote, String lastQuote) {
        JSONObject result = direct(value, unit, WINDOW, "");
        result.put("quotes", new JSONArray());
        result.put("operation", operation);
        result.put("components", List.of(
                obj("value", first, "date", "2026-08-31", "page", "P1", "quote", firstQuote),
                obj("value", last, "date", "2026-11-30", "page", "P1", "quote", lastQuote)));
        return result;
    }

    static JSONObject cloudQuestion(String category) {
        return question("【最新】【" + category + "】截至2026-11-30，云智能集团最新财务季度收入同比增速是多少？",
                caliber("云业务收入同比增速", "%", "不适用", "云智能集团", CLOUD_PERIOD));
    }

    static JSONObject cloudAnswer() {
        JSONObject caliber = cloudQuestion("市场").getJSONObject("caliber");
        JSONObject answer = extraction("53", "%", "云智能集团最新财务季度收入同比增长53%", caliber, "none",
                number("云业务收入同比增速", "53", JSON.parseObject(caliber.toJSONString()), CLOUD_QUOTE));
        answer.getJSONObject("answer").put("period", PERIOD);
        return answer;
    }

    private static JSONObject review(String verdict, String reason, JSONObject answer) {
        JSONObject result = answer == null ? obj("answer", null) : JSON.parseObject(answer.toJSONString());
        result.put("verdict", verdict);
        result.put("reason", reason);
        return result;
    }

    private static JSONObject side(JSONObject packet, String name) {
        return packet.getJSONObject("audit").getJSONObject("sides").getJSONObject(name);
    }

    private void assertReviewed(JSONObject packet, String verdict) {
        assertAll(
                () -> assertEquals("VERIFIED", side(packet, "A").getString("status"), packet.toJSONString()),
                () -> assertEquals("VERIFIED", side(packet, "B").getString("status"), packet.toJSONString()),
                () -> assertEquals(1, api.reviews(), "both agreeing answers require the other model's review"),
                () -> {
                    JSONObject review = side(packet, "B").getJSONObject("review");
                    assertNotNull(review, "persist B's review in the audit");
                    assertEquals(verdict, review.getString("verdict"));
                });
    }

    private static void assertFact(JSONObject packet, String value) {
        assertEquals("CROSS_CHECKED", packet.getString("status"), packet.toJSONString());
        assertEquals(1, packet.getJSONArray("claims").size());
        assertEquals(value, packet.getJSONArray("claims").getJSONObject(0).getString("value"));
        assertTrue(packet.getJSONArray("provisionalClaims").isEmpty());
        JSONObject fact = packet.getJSONArray("claims").getJSONObject(0);
        assertEquals(MeetingReviewedEvidenceService.API_TWO_MODELS, fact.getString("reviewMethod"));
        assertFalse(fact.getJSONArray("sourceUrls").isEmpty());
        assertFalse(fact.getJSONArray("reviewLinks").isEmpty());
        assertTrue(fact.getJSONArray("quotes").size() >= 2, "keep both the claim and review quotes");
    }

    private static void assertLead(JSONObject packet, String reason) {
        assertEquals("UNVERIFIED", packet.getString("status"), packet.toJSONString());
        assertTrue(packet.getJSONArray("claims").isEmpty());
        JSONArray leads = packet.getJSONArray("provisionalClaims");
        assertFalse(leads.isEmpty(), packet.toJSONString());
        String limitation = leads.getJSONObject(0).getString("limitation");
        assertNotNull(limitation);
        assertTrue(limitation.contains(reason), limitation);
        assertTrue(limitation.matches("(?s).*[\\u4e00-\\u9fff].*"), "the reason must be Chinese: " + limitation);
    }

    private void assertDiscarded(JSONObject packet, String problem) {
        assertEquals("UNVERIFIED", packet.getString("status"));
        assertTrue(packet.getJSONArray("claims").isEmpty());
        assertTrue(packet.getJSONArray("provisionalClaims").isEmpty(), "a mechanical veto discards the answer");
        assertEquals(0, api.reviews(), "a ready CONFIRM cannot rescue mechanically invalid answers");
        for (String name : List.of("A", "B")) {
            JSONObject checked = side(packet, name);
            assertEquals("FAILED", checked.getString("status"), checked.toJSONString());
            assertFalse(checked.getJSONArray("problems").isEmpty());
            assertTrue(checked.getJSONArray("problems").toJSONString().contains(problem), checked.toJSONString());
        }
    }

    private void assertHint(JSONObject packet, String pattern, String detail) {
        String prompt = api.prompt("b", "review");
        String audit = packet.getJSONObject("audit").toJSONString();
        assertAll(() -> assertTrue(prompt.matches(pattern), "missing review hint: " + prompt),
                () -> assertTrue(audit.matches(pattern), "missing audit hint: " + audit),
                () -> assertTrue(prompt.contains(detail) && audit.contains(detail), "retain the diagnostic detail"));
    }

    private static void assertMatches(String text, String pattern, String check) {
        assertTrue(text.matches("(?is).*(?:" + pattern + ").*"), "missing " + check + ": " + text);
    }
}
