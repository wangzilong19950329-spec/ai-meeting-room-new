package com.aimeeting.room.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Amounts are compared after unit conversion; a value off by a power of ten is the error models keep missing. */
class SourceNumberCheckTest {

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

    @Test
    void amountsAndPercentagesTheWholeSourceLacksAreReported() {
        SourceNumberCheck.Result result = SourceNumberCheck.check("营收2689.53亿元，同比增长8.60%",
                "本季度营收稳步增长", "本季度营收稳步增长，客户数持续提升");

        assertTrue(result.mismatches.isEmpty(), result.mismatches.toString());
        assertEquals(2, result.absent.size(), result.absent.toString());
    }
}
