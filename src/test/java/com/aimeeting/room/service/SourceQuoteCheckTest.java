package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Cases come from the 2026-10-25 trial run on meeting 100's questions; the page text is quoted as fetched. */
class SourceQuoteCheckTest {
    private static final String ASOF = "2026-10-25";

    private static SourceQuoteCheck.Page page(String id, String date, String content) {
        return new SourceQuoteCheck.Page(id, "https://example.org/" + id, date, content);
    }

    private static JSONObject direct(String value, String unit, String period, String pageId, String quote) {
        JSONObject extraction = JSON.parseObject("{\"operation\":\"none\",\"components\":[]}");
        JSONObject answer = new JSONObject(true);
        answer.put("value", value);
        answer.put("unit", unit);
        answer.put("period", period);
        answer.put("statement", "结论");
        extraction.put("answer", answer);
        extraction.put("quotes", List.of(quoteOf(pageId, quote)));
        return extraction;
    }

    private static JSONObject change(String value, String unit, String operation, JSONObject... components) {
        JSONObject extraction = new JSONObject(true);
        JSONObject answer = new JSONObject(true);
        answer.put("value", value);
        answer.put("unit", unit);
        answer.put("period", "区间");
        answer.put("statement", "结论");
        extraction.put("answer", answer);
        extraction.put("operation", operation);
        extraction.put("components", List.of(components));
        return extraction;
    }

    private static JSONObject component(String value, String date, String pageId, String quote) {
        JSONObject component = new JSONObject(true);
        component.put("label", date + " 收盘");
        component.put("value", value);
        component.put("date", date);
        component.put("page", pageId);
        component.put("quote", quote);
        return component;
    }

    private static JSONObject quoteOf(String pageId, String text) {
        JSONObject quote = new JSONObject(true);
        quote.put("page", pageId);
        quote.put("text", text);
        return quote;
    }

    @Test
    void quotesMatchThroughMarkdownEscapesAndNumbersReadDecimalCommasAndFractions() {
        SourceQuoteCheck.Page imf = page("P1", "2026-07-24",
                "周四（7月23日），美国方面，10年期美国国债收益率较前一交易日上行3\\.9BP，收于4\\.693\\%；");
        SourceQuoteCheck.Result result = SourceQuoteCheck.verify("截至2026-07-23，美国10年期国债收益率是多少？", ASOF,
                direct("4.693", "%", "2026-07-23", "P1", "10年期美国国债收益率较前一交易日上行3.9BP，收于4.693%"), List.of(imf));
        assertEquals(SourceQuoteCheck.VERIFIED, result.status, result.problems.toString());

        assertEquals(List.of(2.21, 19.45), SourceQuoteCheck.numbers("Indeks VIX rośnie o 2,21 proc., do 19,45 pkt."));
        assertEquals(List.of(6212.0, 1234.5), SourceQuoteCheck.numbers("6,212 rows, 1,234.5 tonnes"));
        assertTrue(SourceQuoteCheck.numbers("a target range of 3-3/4 to 4 percent").containsAll(List.of(3.75, 4.0)));
    }

    @Test
    void aTableRowIsDatedByItsOwnRowAndAnUndatedRowIsNotTakenForTheAskedDay() {
        SourceQuoteCheck.Page treasury = page("P1", "2026-10-23",
                "| Date | 5 YR | 7 YR | 10 YR |\n| 01/05/2026 | 1\\.46 | 1\\.69 | 1\\.94 |\n| 10/23/2026 | 2\\.34 | 2\\.49 | 2\\.66 |");
        assertFalse(SourceQuoteCheck.dateBacked("2026-10-23", "1.46 | 1.69 | 1.94", treasury),
                "the row's own date is January, not the page's publication day");
        assertTrue(SourceQuoteCheck.dateBacked("2026-10-23", "2.34 | 2.49 | 2.66", treasury));
        assertFalse(SourceQuoteCheck.dateBacked("2026-10-23", "2.34 | 2.49 | 2.66",
                page("P2", "2026-10-23", "| 2\\.34 | 2\\.49 | 2\\.66 |")), "an undated table row never borrows the page date");
    }

    @Test
    void aFigureIsDatedByItsQuoteTheNearestEarlierDateInItsParagraphOrAProsePagePublishedThatDay() {
        SourceQuoteCheck.Page icbc = page("P1", "2026-07-24", "（中国工商银行金融市场部 2026\\-07\\-24）    周四（7月23日），"
                + "公布的隔夜SOFR利率较前一交易日上行1BP，报3\\.62\\%。美国方面，10年期美国国债收益率较前一交易日上行3\\.9BP，收于4\\.693\\%；");
        String quote = "10年期美国国债收益率较前一交易日上行3.9BP，收于4.693%";
        assertTrue(SourceQuoteCheck.dateBacked("2026-07-23", quote, icbc));
        assertFalse(SourceQuoteCheck.dateBacked("2026-07-24", quote, icbc), "the publication day is not the data day");

        SourceQuoteCheck.Page dowJones = page("P2", "2026-10-23", "The 10-year yield declined 0\\.110 percentage point to 4\\.987% this week.");
        assertTrue(SourceQuoteCheck.dateBacked("2026-10-23", "The 10-year yield declined 0.110 percentage point to 4.987% this week.", dowJones));
        assertFalse(SourceQuoteCheck.dateBacked("2026-10-23", "The 10-year yield declined 0.110 percentage point to 4.987% this week.",
                page("P3", "2026-10-24", "The 10-year yield declined 0\\.110 percentage point to 4\\.987% this week.")));

        assertTrue(SourceQuoteCheck.dateBacked("2026-07-23", "美元指数23日上涨", page("P4", "2026-07-24", "美元指数23日上涨")));
        assertTrue(SourceQuoteCheck.dateBacked("2026-10-23", "as of 3 p.m. Eastern Time on the 23rd", page("P5", "2026-10-24", "")));
        assertTrue(SourceQuoteCheck.dateBacked("2026-10-23", "盈亏平衡通胀：10年在10-23-2026达2.340%", page("P6", "2026-10-01", "")));
        assertTrue(SourceQuoteCheck.dateBacked("2026-10-23", "On October 23, 2026, 30-day implied volatility was 21.8%",
                page("P7", "2026-10-18", "")), "a written year wins over the publication date");
        assertFalse(SourceQuoteCheck.dateBacked("2026-10-23", "10月23日收于4.9%", page("P8", "2025-10-24", "")),
                "a month and day without a year belong to the year of a page from 2025");
    }

    @Test
    void aComponentIsDatedByItsDateFieldAndAChangeIsRecomputed() {
        SourceQuoteCheck.Page fred = page("P1", "1990-01-02", "2026\\-07\\-22 | 16\\.64\n2026\\-10\\-22 | 19\\.03");
        JSONObject latestAvailable = change("2.39", "点", "difference",
                component("16.64", "2026-07-22", "P1", "2026-07-22 | 16.64"),
                component("19.03", "2026-10-22", "P1", "2026-10-22 | 19.03"));
        latestAvailable.getJSONArray("components").getJSONObject(1).put("label", "截至2026-10-23可得的最新收盘（2026-10-22）");
        SourceQuoteCheck.Result near = SourceQuoteCheck.verify("截至2026-10-23，VIX较三个月前变化多少点？", ASOF,
                latestAvailable, List.of(fred));
        assertVerifiedHint(near, "2\\.39", "2026-10-22", "2026-10-23");

        SourceQuoteCheck.Page tips = page("P2", "2026-10-23", "2026\\-07\\-23 | 2\\.43\n2026\\-10\\-23 | 2\\.66");
        JSONObject right = change("23", "基点", "difference_bp",
                component("2.43", "2026-07-23", "P2", "2026-07-23 | 2.43"),
                component("2.66", "2026-10-23", "P2", "2026-10-23 | 2.66"));
        assertEquals(SourceQuoteCheck.VERIFIED, SourceQuoteCheck.verify("截至2026-10-23，10年期TIPS较三个月前变化多少基点？",
                ASOF, right, List.of(tips)).status);
        right.getJSONObject("answer").put("value", "30");
        SourceQuoteCheck.Result wrongSum = SourceQuoteCheck.verify("截至2026-10-23，10年期TIPS较三个月前变化多少基点？",
                ASOF, right, List.of(tips));
        assertVerifiedHint(wrongSum, "30", "23", "计算|重算|算出");
    }

    @Test
    void theQuestionsTypeDecidesDateHintsWithoutRefusingTheAnswer() {
        SourceQuoteCheck.Page wgc = page("P1", "2026-09-06", "8月，全球投资者加大对黄金ETF的配置力度，净买入180亿美元。");
        JSONObject august = direct("180", "亿美元", "2026-08", "P1", "8月，全球投资者加大对黄金ETF的配置力度，净买入180亿美元。");
        assertEquals(SourceQuoteCheck.VERIFIED, SourceQuoteCheck.verify(
                "【最新】截至2026-10-23已公布的最新月度全球黄金ETF净流量是多少？", ASOF, august, List.of(wgc)).status,
                "the latest published figure is for an earlier month");
        assertVerifiedHint(SourceQuoteCheck.verify(
                "截至2026-10-23已公布的最新月度全球黄金ETF净流量是多少？", ASOF, august, List.of(wgc)),
                "180", "2026-10-23", "日期|期间");

        SourceQuoteCheck.Page sep = page("P2", "2026-09-16", "Federal funds rate 4.1 4.1 3.9 3.6 3.2");
        JSONObject projection = direct("4.1", "%", "2027-12-31", "P2", "Federal funds rate 4.1 4.1 3.9 3.6 3.2");
        assertEquals(SourceQuoteCheck.VERIFIED, SourceQuoteCheck.verify(
                "【预测】截至2026-10-25，美联储最近一期经济预测对2027年底联邦基金利率中位数的预测是多少？", ASOF,
                projection, List.of(sep)).status);

        SourceQuoteCheck.Page fred = page("P3", "1990-01-02", "2026\\-10\\-22 | 19\\.03");
        assertVerifiedHint(SourceQuoteCheck.verify("【当日】截至2026-10-23收盘，VIX是多少点？", ASOF,
                direct("19.03", "点", "2026-10-22", "P3", "2026-10-22 | 19.03"), List.of(fred)),
                "19\\.03", "2026-10-22", "2026-10-23");
        assertVerifiedHint(SourceQuoteCheck.verify("【最新】截至2026-10-23已公布的最新VIX收盘是多少点？", ASOF,
                direct("19.03", "点", "2026-10-27", "P3", "2026-10-22 | 19.03"), List.of(fred)),
                "19\\.03", "2026-10-27", ASOF);
    }

    private static SourceQuoteCheck.Result answered(String question, String value, String unit, String period, String statement) {
        String quote = "数据为" + value + unit;
        JSONObject extraction = direct(value, unit, period, "P1", quote);
        extraction.getJSONObject("answer").put("statement", statement);
        return SourceQuoteCheck.verify(question, ASOF, extraction, List.of(page("P1", "2026-10-20", quote)));
    }

    // The 2026-10-25/26 validation rounds: a figure for another span, or an older release, passed every other check.
    @Test
    void aFigureForAnotherSpanThanTheQuestionAsksIsVerifiedWithAHint() {
        SourceQuoteCheck.Result quarterForMonth = answered(
                "【最新】截至2026-10-25已公布的最新一期（2026年9月）中国游戏市场实际销售收入同比增速是多少？",
                "5.11", "%", "2026-07至2026-09", "2026年7—9月中国游戏市场实际销售收入同比增长5.11%");
        assertVerifiedHint(quarterForMonth, "5\\.11", "月", "季");

        assertEquals(SourceQuoteCheck.VERIFIED, answered(
                "【最新】截至2026-10-25已公布的最新一期（2026年9月）中国游戏市场实际销售收入同比增速是多少？",
                "4.2", "%", "2026-09-01至2026-09-30", "2026年9月中国游戏市场实际销售收入同比增长4.2%").status);
        assertEquals(SourceQuoteCheck.VERIFIED, answered(
                "【最新】截至2026-10-25，腾讯控股最新一期财报（2026年第二季度）的资本开支是多少？",
                "527.84", "亿元", "2026-04-01至2026-06-30", "腾讯2026年第二季度资本开支527.84亿元").status);
        SourceQuoteCheck.Result halfForQuarter = answered(
                "【最新】截至2026-10-25，腾讯控股最新一期财报（2026年第二季度）的营销服务收入同比增速是多少？",
                "20.9", "%", "2026-06-30", "截至2026年6月30日止六个月营销服务收入增长20.9%");
        assertVerifiedHint(halfForQuarter, "20\\.9", "半年|六个月", "季");
        assertEquals(SourceQuoteCheck.VERIFIED, answered(
                "【最新】截至2026-10-25已公布的最新一期中国固定资产投资累计同比增速是多少？",
                "-7.2", "%", "2026-01至2026-09", "1—9月份全国固定资产投资同比下降7.2%").status,
                "a cumulative figure is not held to a span");
    }

    @Test
    void anOlderLatestFigureCarriesAReleaseCycleHint() {
        SourceQuoteCheck.Result fiscalYear = answered("【最新】截至2026-10-25，阿里巴巴最近一期财报披露的自由现金流为多少？",
                "-466", "亿元", "2026-03-31", "截至2026年3月31日的2026财年财报显示，阿里巴巴自由现金流为-466亿元。");
        assertVerifiedHint(fiscalYear, "466", "2026-03-31", "周期|更新|旧|过期");
        assertEquals(SourceQuoteCheck.VERIFIED, answered("【最新】截至2026-10-25，阿里巴巴最近一期财报披露的自由现金流为多少？",
                "-446.7", "亿元", "2026-04-01至2026-06-30", "截至2026年6月30日止季度自由现金流流出446.7亿元").status);
        assertVerifiedHint(answered("【最新】截至2026-10-25已公布的最新一期美国失业率是多少？",
                "4.3", "%", "2026-04", "美国4月失业率持平4.3%"), "4\\.3", "2026-04", "周期|更新|旧|过期");
        assertEquals(SourceQuoteCheck.VERIFIED, answered("【最新】截至2026-10-25已公布的最新一期中国居民消费价格指数（CPI）同比涨幅是多少？",
                "0.9", "%", "2026-09", "2026年9月份全国居民消费价格同比上涨0.9%").status);
        assertEquals(SourceQuoteCheck.VERIFIED, answered("【最新】截至2026-10-25，阿里巴巴最近一期财报披露的年度股息总额或每股股息为多少？",
                "1.05", "美元/ADS", "2025-04-01至2026-03-31", "2026财年年度股息每股ADS 1.05美元").status,
                "an annual dividend is only released once a year");
        assertEquals(SourceQuoteCheck.VERIFIED, answered("【预测】美联储2026年9月经济预测摘要中，对2028年底联邦基金利率中位数的预测是多少？",
                "3.9", "%", "2028-12-31", "2028年底联邦基金利率中位数预测3.9%").status);
    }

    @Test
    void cumulativeAndPointInTimeReleaseCyclesAreHints() {
        assertVerifiedHint(answered("【最新】截至2026-10-25，中国社会消费品零售总额中实物商品网上零售额最近一期累计同比增速为多少？",
                "5.2", "%", "2025-12", "2025年全年实物商品网上零售额增长5.2%"), "5\\.2", "2025-12", "周期|更新|旧|过期");
        assertEquals(SourceQuoteCheck.VERIFIED, answered("【最新】截至2026-10-25，中国社会消费品零售总额中实物商品网上零售额最近一期累计同比增速为多少？",
                "3.8", "%", "2026-01至2026-09", "1—9月份网上商品零售额增长3.8%").status);
        assertVerifiedHint(answered("【最新】截至2026-10-25，阿里巴巴董事会授权下剩余股份回购额度为多少？",
                "19.1", "十亿美元", "2025-09-30", "截至2025年9月30日，剩余回购额度为191亿美元"), "19\\.1", "2025-09-30", "周期|更新|旧|过期");
        assertEquals(SourceQuoteCheck.VERIFIED, answered("【最新】截至2026-10-25，阿里巴巴董事会授权下剩余股份回购额度为多少？",
                "16.2", "十亿美元", "2026-06-30", "截至2026年6月30日，剩余回购额度为162亿美元").status);
    }

    @Test
    void theSameAmountInCurrencySpelledDifferentlyOrARangeAroundItAgrees() {
        assertTrue(SourceQuoteCheck.agree(List.of(-138.0), "亿元", List.of(-138.0), "人民币亿元"));
        assertTrue(SourceQuoteCheck.agree(List.of(-10.44), "%", List.of(-10.45, -10.44), "%"));
        assertFalse(SourceQuoteCheck.agree(List.of(-9.8), "%", List.of(-10.45, -10.44), "%"));
        assertFalse(SourceQuoteCheck.agree(List.of(-138.0), "亿元", List.of(-138.0), "亿港元"));
    }

    @Test
    void aPageFromAfterTheAsOfDateOrAQuoteNotInThePageFails() {
        SourceQuoteCheck.Page late = page("P1", "2026-10-26", "10月23日，VIX收于19.45点");
        assertEquals(SourceQuoteCheck.FAILED, SourceQuoteCheck.verify("截至2026-10-23收盘，VIX是多少点？", ASOF,
                direct("19.45", "点", "2026-10-23", "P1", "10月23日，VIX收于19.45点"), List.of(late)).status);
        SourceQuoteCheck.Page page = page("P1", "2026-10-23", "10月23日，VIX收于19.45点");
        SourceQuoteCheck.Result made = SourceQuoteCheck.verify("截至2026-10-23收盘，VIX是多少点？", ASOF,
                direct("19.45", "点", "2026-10-23", "P1", "10月23日，VIX指数收于19.45点"), List.of(page));
        assertEquals(SourceQuoteCheck.FAILED, made.status);
        assertTrue(made.problems.toString().contains("verbatim"), made.problems.toString());
        JSONObject none = JSON.parseObject("{\"answer\":null,\"reason\":\"原文里没有10月23日的数据\"}");
        assertEquals(SourceQuoteCheck.NO_ANSWER, SourceQuoteCheck.verify("截至2026-10-23收盘，VIX是多少点？", ASOF,
                none, List.of(page)).status);
    }

    @Test
    void twoValuesAgreeWithinTheUnitsToleranceAfterConvertingPercentagePointsToBasisPoints() {
        assertTrue(SourceQuoteCheck.agree(List.of(28.7), "基点", List.of(30.15), "基点"));
        assertTrue(SourceQuoteCheck.agree(List.of(23.0), "bp", List.of(0.23), "个百分点"));
        assertFalse(SourceQuoteCheck.agree(List.of(3.0), "%", List.of(3.3), "%"));
        assertTrue(SourceQuoteCheck.agree(List.of(3.75, 4.0), "%", List.of(3.75, 4.0), "%"));
        assertFalse(SourceQuoteCheck.agree(List.of(-11.763), "吨", List.of(-10.056), "吨"));
    }

    @Test
    void csvCommasKeepTheShortPositionShareCountIntact() {
        assertTrue(SourceQuoteCheck.numbers(EvidenceDoubtFixture.CSV).contains(169333241.0),
                "CSV field separators must not swallow the share-count column");
    }

    @ParameterizedTest
    @CsvSource({"3-3/4, 3.75", "3-1/2, 3.5", "3 3/4, 3.75", "2-1/4, 2.25",
            "3\u20103/4, 3.75", "3\u20113/4, 3.75", "3\u20123/4, 3.75", "3\u20133/4, 3.75",
            "3\u20143/4, 3.75", "3\u20153/4, 3.75", "3\u22123/4, 3.75", "3\u20111/2, 3.5", "2\u20111/4, 2.25"})
    void aMixedFractionIsOneValueRatherThanARange(String text, double expected) {
        assertEquals(List.of(expected), SourceQuoteCheck.values(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-", "\u2010", "\u2011", "\u2012", "\u2013", "\u2014", "\u2015", "\u2212"})
    void aQuotedMixedFractionSupportsTheDecimalClaim(String separator) {
        String quote = "target range for the federal funds rate at 3" + separator + "1/2 to 3" + separator + "3/4 percent";
        List<Double> numbers = SourceQuoteCheck.numbers(quote);
        SourceQuoteCheck.Result result = SourceQuoteCheck.verify("【当日】【市场】截至2026-07-29，联邦基金利率上限是多少？", ASOF,
                direct("3.75", "%", "2026-07-29", "P1", quote), List.of(page("P1", "2026-07-29", quote)));

        assertAll(
                () -> assertTrue(numbers.containsAll(List.of(3.5, 3.75)), numbers.toString()),
                () -> assertEquals(SourceQuoteCheck.VERIFIED, result.status, result.problems.toString()),
                () -> assertTrue(result.hints.isEmpty(), result.hints.toString()));
    }

    @ParameterizedTest
    @CsvSource({"3.5-4, 3.5, 4.0", "3\u20134, 3.0, 4.0", "3\u20114, 3.0, 4.0"})
    void plainNumberRangesKeepBothEndpoints(String text, double first, double last) {
        assertEquals(List.of(first, last), SourceQuoteCheck.values(text));
    }

    @Test
    void aUnicodeMinusKeepsItsCurrentUnsignedReading() {
        assertAll(
                () -> assertEquals(List.of(3.5), SourceQuoteCheck.values("\u22123.5")),
                () -> assertEquals(List.of(3.5), SourceQuoteCheck.numbers("\u22123.5")));
    }

    @Test
    void standaloneFractionsAfterSpacesAndDecimalsKeepTheirCurrentReading() {
        assertAll(
                () -> assertEquals(List.of(3.0, 4.0), SourceQuoteCheck.values(" 3/4")),
                () -> assertEquals(List.of(0.5, 3.0, 4.0), SourceQuoteCheck.values("0.5 3/4")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"3-1/2 to 3-3/4", "3 1/2 to 3 3/4", "3\u20111/2 to 3\u20113/4"})
    void mixedFractionSlashesDoNotNameAMonthAndDay(String range) {
        String quote = "target range for the federal funds rate at " + range + " percent";
        assertAll(
                () -> assertEquals(List.of(), SourceQuoteCheck.findDates(quote, "2026-07-29")),
                () -> assertEquals(List.of("2026-07-29"),
                        SourceQuoteCheck.findDates("July 29, 2026: " + quote, "2026-07-29")),
                () -> assertTrue(SourceQuoteCheck.dateBacked("2026-07-29", quote, page("P1", "2026-07-29", quote))));
    }

    @Test
    void ordinaryRangesNegativeValuesAndThousandsKeepTheirMeaning() {
        assertAll(
                () -> assertEquals(List.of(3.75, 4.0), SourceQuoteCheck.values("3.75-4.00")),
                () -> assertEquals(List.of(-10.45, -10.44), SourceQuoteCheck.values("-10.45至-10.44")),
                () -> assertEquals(List.of(6212.0), SourceQuoteCheck.values("6,212")),
                () -> assertEquals(List.of(30.0), SourceQuoteCheck.values("约30")));
    }

    @ParameterizedTest(name = "program doubt: {0}")
    @ValueSource(strings = {"number", "directComponentNumber", "componentNumber", "difference", "difference_bp",
            "percent_change", "zeroDivisor", "ratio", "latestAfterAsOf", "latestComponentAfterAsOf", "nearDate", "stale", "caliber",
            "volumeRatio", "componentNoNumber", "oneComponent"})
    void programObservationsAreChineseHintsInsteadOfRefusals(String kind) {
        EvidenceDoubtFixture fixture = EvidenceDoubtFixture.doubt(kind);
        SourceQuoteCheck.Result result = SourceQuoteCheck.verify(fixture.question, EvidenceDoubtFixture.AS_OF,
                fixture.extraction, fixture.pages("https://example.org/doubt"));

        assertVerifiedHint(result, fixture.hintPatterns.toArray(new String[0]));
    }

    @Test
    void meeting105FedUpperBoundChangeIsTwentyFiveBasisPoints() {
        SourceQuoteCheck.Result result = SourceQuoteCheck.verify("【区间】【市场】两次决议利率上限变化多少基点？",
                EvidenceDoubtFixture.AS_OF, EvidenceDoubtFixture.fed(), EvidenceDoubtFixture.fedPages("https://example.org/fed"));

        assertEquals(SourceQuoteCheck.VERIFIED, result.status, result.problems.toString());
        assertEquals(List.of(25.0), result.values);
        assertTrue(result.problems.isEmpty());
        assertTrue(result.hints.isEmpty(), "correct mixed-fraction arithmetic must not produce a misleading doubt: " + result.hints);
    }

    @Test
    void meeting105CsvShortPositionIsVerified() {
        SourceQuoteCheck.Result result = SourceQuoteCheck.verify("【最新】【市场】截至2026-12-01，淡仓股数是多少？",
                EvidenceDoubtFixture.AS_OF, EvidenceDoubtFixture.direct("169333241", "股", "2026-11-20", EvidenceDoubtFixture.CSV),
                List.of(page("P1", "2026-11-20", EvidenceDoubtFixture.CSV)));

        assertEquals(SourceQuoteCheck.VERIFIED, result.status, result.problems.toString());
        assertEquals(List.of(169333241.0), result.values);
        assertTrue(result.hints.isEmpty(), "the quoted CSV value must not generate a false missing-number doubt");
    }

    @ParameterizedTest(name = "{0} citation still refuses {1}")
    @CsvSource({"direct, quote", "direct, unknownPage", "direct, latePage",
            "computed, quote", "computed, unknownPage", "computed, latePage"})
    void componentQuoteRefusalsSurviveOtherNumericalDoubts(String kind, String refusal) {
        String first = "2026-08-31，收益率为4%。";
        String last = "2026-11-30，收益率为5%。";
        JSONObject component = component("99", "2026-11-30", "P2", last);
        if ("quote".equals(refusal)) component.put("quote", "2026-11-30，收益率肯定为5%。");
        if ("unknownPage".equals(refusal)) component.put("page", "P99");
        JSONObject answer = "computed".equals(kind)
                ? change("2", "%", "difference", component("4", "2026-08-31", "P1", first), component)
                : direct("4", "%", "2026-08-31", "P1", first);
        if ("direct".equals(kind)) answer.put("components", List.of(component));

        SourceQuoteCheck.Result result = SourceQuoteCheck.verify("【区间】【市场】收益率变化多少？", EvidenceDoubtFixture.AS_OF,
                answer, List.of(page("P1", "2026-08-31", first),
                        page("P2", "latePage".equals(refusal) ? "2026-12-02" : "2026-11-30", last)));

        assertEquals(SourceQuoteCheck.FAILED, result.status);
        assertTrue(result.problems.toString().contains("quote".equals(refusal) ? "verbatim"
                : "unknownPage".equals(refusal) ? "unknown page" : "after asOf"), result.problems.toString());
    }

    static void assertVerifiedHint(SourceQuoteCheck.Result result, String... patterns) {
        assertAll(() -> assertEquals(SourceQuoteCheck.VERIFIED, result.status, result.problems.toString()),
                () -> assertTrue(result.problems.isEmpty(), result.problems.toString()),
                () -> assertChineseHint(result.hints, patterns));
    }

    static void assertChineseHint(List<String> hints, String... patterns) {
        assertTrue(hints.stream().anyMatch(hint -> hint.matches("(?s).*[\u4e00-\u9fff].*")
                        && java.util.Arrays.stream(patterns).allMatch(pattern -> hint.matches("(?is).*(?:" + pattern + ").*"))),
                "one Chinese hint must name the figure and observation " + List.of(patterns) + ": " + hints);
    }
}
