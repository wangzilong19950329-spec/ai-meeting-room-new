package com.aimeeting.room.service.batchsearch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchSearchPromptTest {

    @Test
    void buildsPromptWithNumberedBlocksCutoffRuleAndAnswerFormatLabels() {
        String cutoff = "2026-12-02 18:00 纽约时间";
        String prompt = BatchSearchPrompt.build(
                List.of(
                        new BatchQuestion("a", "第一题：10年期实际收益率是多少？"),
                        new BatchQuestion("b", "第二题：最新失业率是多少？")
                ),
                cutoff
        );

        assertTrue(prompt.contains("只能使用在 " + cutoff + " 之前已经公开发布的资料，之后发布的一律不用"));
        assertTrue(prompt.contains("【问题 1｜编号 a】"));
        assertTrue(prompt.contains("第一题：10年期实际收益率是多少？"));
        assertTrue(prompt.contains("【问题 2｜编号 b】"));
        assertTrue(prompt.contains("第二题：最新失业率是多少？"));
        assertTrue(prompt.contains("数值："));
        assertTrue(prompt.contains("单位："));
        assertTrue(prompt.contains("数据对应的时期（区间题写出两个端点的日期和各自的数值）："));
        assertTrue(prompt.contains("来源网址（原站直链，不要用搜索引擎跳转链接）："));
        assertTrue(prompt.contains("来源发布日期："));
        assertTrue(prompt.contains("原文引用（含该数字）："));
        assertTrue(prompt.contains("查不到"));
    }
}
