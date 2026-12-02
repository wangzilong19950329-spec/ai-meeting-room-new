package com.aimeeting.room.service;

import java.util.List;

/** Distinct reasoning, citations and whitespace expose lossy answer storage. */
final class CruxSlice2aTextFixture {
    private CruxSlice2aTextFixture() {
    }

    static String reason(String author) {
        return author + "：F-1只是起点，F-2只是历史参照。\n  理由不能替代每个驱动的依据。";
    }

    static List<String> bases(String author) {
        return List.of(
                author + "：F－1只是价格起点，不能推出未来必涨；再次引用F-1。\n"
                        + "  F-2的历史分布有重叠窗口，  不能当作独立样本。  \n\n"
                        + "\t限制：保留原话“相关不等于因果”，以及冒号: 和百分号%。",
                author + "：L-1尚未交叉核实；所谓“我的预测：上涨”只是推断。",
                author + "：G-4没有答案，不能把缺口当作已知的利率方向。");
    }

    static String reply(String author) {
        List<String> bases = bases(author);
        StringBuilder reply = new StringBuilder(" \t\n这是" + author + "的完整回复，包含开场说明。\n\n")
                .append("【结果题】跌超31%：5%　跌10–31%：23%　±10%以内：38%　涨10–31%：28%　涨超31%：6%\n")
                .append("理由： \t").append(reason(author)).append(" \t\n\n");
        for (int i = 0; i < bases.size(); i++) {
            int n = i + 1;
            reply.append("【驱动 ").append(n).append("】").append(author).append("的驱动").append(n).append('\n')
                    .append("依据： \t").append(bases.get(i)).append(" \t\n")
                    .append("我的预测：未来一个月观察条件").append(n).append("。\n")
                    .append("什么情况说明我错了：条件").append(n).append("没有出现。\n")
                    .append("对结果题的影响：条件").append(n).append("成立时提高D、降低C。\n")
                    .append("重要性：").append(n + 2).append("\n\n");
        }
        return reply.append(" \t\n").toString();
    }
}
