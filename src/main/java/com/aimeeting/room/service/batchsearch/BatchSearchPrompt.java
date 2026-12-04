package com.aimeeting.room.service.batchsearch;

import java.util.List;
import java.util.Objects;

/**
 * Builds the Chinese web-search prompt for a batch of research questions.
 */
public final class BatchSearchPrompt {

    private BatchSearchPrompt() {
    }

    public static String build(List<BatchQuestion> questions, String cutoff) {
        Objects.requireNonNull(questions, "questions");
        Objects.requireNonNull(cutoff, "cutoff");

        StringBuilder sb = new StringBuilder();
        sb.append("请使用网络检索逐一回答以下问题，每道题都要严格核对统计口径与发布时间。\n");
        sb.append("时间红线：只能使用在 ").append(cutoff).append(" 之前已经公开发布的资料，之后发布的一律不用。\n\n");

        for (int i = 0; i < questions.size(); i++) {
            BatchQuestion q = questions.get(i);
            sb.append("【问题 ").append(i + 1).append("｜编号 ").append(q.id()).append("】\n");
            sb.append(q.text()).append("\n\n");
        }

        sb.append("请严格按以下格式逐题作答（每题以对应的【问题 n｜编号 id】开头，再按行填写下列字段）：\n");
        sb.append("数值：\n");
        sb.append("单位：\n");
        sb.append("数据对应的时期（区间题写出两个端点的日期和各自的数值）：\n");
        sb.append("来源网址（原站直链，不要用搜索引擎跳转链接）：\n");
        sb.append("来源发布日期：\n");
        sb.append("原文引用（含该数字）：\n\n");
        sb.append("如果找不到符合口径或发布时间要求的可靠来源，请在“数值：”后填写“查不到”并说明原因。\n");
        return sb.toString();
    }
}
