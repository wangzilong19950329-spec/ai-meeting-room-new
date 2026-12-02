package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Amounts are compared after unit conversion; a value off by a power of ten is the error models keep missing. */
class SourceNumberCheckTest {

    @ParameterizedTest
    @CsvSource({"3.75, 3\u20113/4", "3\u20113/4, 3.75"})
    void aUnicodeMixedFractionAndADecimalDescribeTheSamePercentage(String claimed, String quoted) {
        String claim = "联邦基金利率上限为" + claimed + "%";
        String quote = "联邦基金利率上限为" + quoted + "%";

        SourceNumberCheck.Result result = SourceNumberCheck.check(claim, quote, quote);

        assertAll(
                () -> assertTrue(result.absent.isEmpty(), result.absent.toString()),
                () -> assertTrue(result.mismatches.isEmpty(), result.mismatches.toString()));
    }

    @Test
    void aTotalTenTimesSmallerThanTheSourceIsAMismatch() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("以每股112.70港元配售7.1亿股新股，总额约80亿港元",
                "按配售價112.70港元每股配售股份認購710,000,000股新股份。……預計配售所得款項總額將為800億港元",
                "按配售價112.70港元每股配售股份認購710,000,000股新股份。預計配售所得款項總額將為800億港元");

        assertEquals(1, result.mismatches.size(), result.mismatches.toString());
        assertTrue(result.absent.isEmpty(), result.absent.toString());
    }

    @Test
    void unitsAreConvertedBeforeComparing() {
        assertTrue(SourceNumberCheck.check("资本开支676.78亿元，同比增长75%",
                "Capital expenditures were RMB67,678 million, an increase of 75% year-over-year",
                "Capital expenditures were RMB67,678 million, an increase of 75% year-over-year").mismatches.isEmpty());
        assertTrue(SourceNumberCheck.check("回购计划增加250亿美元", "boosted its share repurchase program by an additional $25 billion",
                "boosted its share repurchase program by an additional $25 billion").mismatches.isEmpty());
        assertEquals(1, SourceNumberCheck.check("资本开支67.68亿元，同比增长75%",
                "Capital expenditures were RMB67,678 million, an increase of 75% year-over-year",
                "Capital expenditures were RMB67,678 million, an increase of 75% year-over-year").mismatches.size());
    }

    @Test
    void aSalesFigureTenTimesTooSmallIsAMismatch() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("比亚迪2026年9月新能源汽车销量约为46,356辆",
                "新能源汽车 本月销量 463,561 辆", "新能源汽车 本月销量 463,561 辆");

        assertEquals(1, result.mismatches.size(), result.mismatches.toString());
    }

    @Test
    void datesAreNotAmounts() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("截至2026-06-30的季度，即时零售收入532.95亿元，2026年9月22日公布",
                "本季度即时零售收入为532.95亿元", "本季度即时零售收入为532.95亿元");

        assertTrue(result.mismatches.isEmpty(), result.mismatches.toString());
        assertTrue(result.absent.isEmpty(), result.absent.toString());
    }

    // NFKC turns a Chinese comma into ",", so "5，6亿元" must not read as 56亿.
    @Test
    void aCommaIsAThousandsSeparatorOnlyBeforeExactlyThreeDigits() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("Q2、Q3收入分别为5，6亿元", "Q2收入5亿元，Q3收入6亿元", "Q2收入5亿元，Q3收入6亿元");

        assertTrue(result.mismatches.isEmpty(), result.mismatches.toString());
        assertTrue(result.absent.isEmpty(), result.absent.toString());
        assertTrue(SourceNumberCheck.check("新增5 thousand名用户", "新增5 thousand名用户", "新增5 thousand名用户").mismatches.isEmpty());
    }

    @Test
    void aPriceUnderOneHundredThatCarriesACurrencyIsComparedToo() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("配售前一交易日美国存托股收盘价11.934美元",
                "from US$119.34 per ADS as quoted on NYSE on August 21, 2026", "from US$119.34 per ADS as quoted on NYSE on August 21, 2026");

        assertEquals(1, result.mismatches.size(), result.mismatches.toString());
        assertTrue(result.mismatches.get(0).contains("数量级"), result.mismatches.toString());
    }

    @Test
    void theSameAmountInAnotherCurrencyIsAMismatch() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("配售所得款项总额约800亿美元",
                "預計配售所得款項總額將為800億港元", "預計配售所得款項總額將為800億港元");

        assertEquals(1, result.mismatches.size(), result.mismatches.toString());
        assertTrue(result.mismatches.get(0).contains("币种"), result.mismatches.toString());
    }

    // A power-of-ten match is looked for around the quote, not anywhere in a long filing, where some other
    // figure is bound to be a power of ten away.
    @Test
    void aPowerOfTenMatchBesideTheQuoteCountsButOneFarAwayInTheFilingDoesNot() {
        String filler = "本公司业务稳步发展。".repeat(300);
        String near = "订单情况如下。订单总额约800亿元，较上年增长。";
        SourceNumberCheck.Result nearby = SourceNumberCheck.check("订单总额约80亿元", "订单情况如下", filler + near + filler);
        assertEquals(1, nearby.mismatches.size(), nearby.mismatches.toString());

        String quote = "Customer management revenue decreased by 7% year-over-year.";
        SourceNumberCheck.Result far = SourceNumberCheck.check("客户管理收入825.47亿元，同比增长7%", quote,
                quote + filler + "Other income was RMB830,000,000 in the period.");
        assertTrue(far.mismatches.isEmpty(), far.mismatches.toString());
        assertEquals(1, far.absent.size(), far.absent.toString());
    }

    @Test
    void amountsAndPercentagesTheWholeSourceLacksAreReported() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("营收2689.53亿元，同比增长8.60%",
                "本季度营收稳步增长", "本季度营收稳步增长，客户数持续提升");

        assertTrue(result.mismatches.isEmpty(), result.mismatches.toString());
        assertEquals(2, result.absent.size(), result.absent.toString());
    }
}
