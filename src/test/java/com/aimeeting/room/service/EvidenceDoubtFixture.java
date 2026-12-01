package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.List;

import static com.aimeeting.room.service.EvidenceCaliberFixture.obj;

/** Synthetic pages keep the observed text independent of the model's declared figures. */
final class EvidenceDoubtFixture {
    static final String AS_OF = "2026-12-01";
    static final String CSV = "20/11/2026,9988,BABA-W,169333241,14113925637";
    static final String FED_JULY = "federal funds rate at 3-1/2 to 3-3/4 percent";
    static final String FED_OCTOBER = "federal funds rate at 3-3/4 to 4 percent";

    final String question;
    final JSONObject extraction;
    final String content;
    final List<String> hintPatterns;

    private EvidenceDoubtFixture(String question, JSONObject extraction, String content, String... hintPatterns) {
        this.question = question;
        this.extraction = extraction;
        this.content = content;
        this.hintPatterns = List.of(hintPatterns);
    }

    List<SourceQuoteCheck.Page> pages(String url) {
        return List.of(new SourceQuoteCheck.Page("P1", url, "2026-11-30", content));
    }

    static JSONObject direct(String value, String unit, String period, String quote) {
        return obj("answer", obj("value", value, "unit", unit, "period", period, "statement", "所报数值为" + value + unit),
                "quotes", List.of(obj("page", "P1", "text", quote)), "components", new JSONArray(), "operation", "none");
    }

    static JSONObject component(String value, String date, String page, String quote) {
        return obj("label", "收益率", "value", value, "date", date, "page", page, "quote", quote);
    }

    static JSONObject fed() {
        JSONObject answer = direct("25", "基点", "2026-07-29至2026-10-28", "");
        answer.put("quotes", new JSONArray());
        answer.put("operation", "difference_bp");
        answer.put("components", List.of(component("3-3/4", "2026-07-29", "P1", FED_JULY),
                component("4", "2026-10-28", "P2", FED_OCTOBER)));
        return answer;
    }

    static List<SourceQuoteCheck.Page> fedPages(String url) {
        return List.of(new SourceQuoteCheck.Page("P1", url + "/july", "2026-07-29", FED_JULY),
                new SourceQuoteCheck.Page("P2", url + "/october", "2026-10-28", FED_OCTOBER));
    }

    static EvidenceDoubtFixture doubt(String kind) {
        String question = "【当日】【市场】截至2026-11-30，收盘指数是多少点？";
        String quote = "2026-11-30，收盘指数为53点。";
        JSONObject answer = direct("53", "点", "2026-11-30", quote);
        switch (kind) {
            case "number":
                answer.getJSONObject("answer").put("value", "54");
                return new EvidenceDoubtFixture(question, answer, quote, "54", "引文|原文", "未|不|没有");
            case "directComponentNumber":
                answer.put("components", List.of(component("54", "2026-11-30", "P1", quote)));
                return new EvidenceDoubtFixture(question, answer, quote, "54", "引文|原文", "未|不|没有");
            case "latestAfterAsOf":
                answer.getJSONObject("answer").put("period", "2026-12-02");
                return new EvidenceDoubtFixture("【最新】【市场】截至2026-12-01，最新已公布指数是多少？", answer, quote,
                        "53", "2026-12-02", "2026-12-01", "晚|之后|超过");
            case "nearDate":
                answer.getJSONObject("answer").put("period", "2026-11-29");
                return new EvidenceDoubtFixture(question, answer, quote, "53", "2026-11-29", "2026-11-30");
            case "stale":
                quote = "2026年4月失业率为4.3%。";
                return new EvidenceDoubtFixture("【最新】【市场】截至2026-12-01，最新一期美国失业率是多少？",
                        direct("4.3", "%", "2026-04", quote), quote, "4\\.3", "2026-04", "周期|更新|旧|过期");
            case "caliber":
                quote = "2026年7—9月收入同比增长5.11%。";
                return new EvidenceDoubtFixture("【最新】【市场】截至2026-12-01，2026年9月当月收入同比增速是多少？",
                        direct("5.11", "%", "2026-07至2026-09", quote), quote,
                        "5\\.11", "月", "季", "期间|跨度|口径");
            case "volumeRatio":
                quote = "5日总量561412814，日均112282562.8；20日总量2307195383，日均115359769.15。";
                return new EvidenceDoubtFixture("【最新】【市场】截至2026-12-01，5日与20日日均成交量比是多少？",
                        direct("0.9733", "倍", "2026-11-30", quote), quote, "0\\.9733", "引文|原文", "未|不|没有");
            default:
                String first = "2026-08-31，收益率为4%。";
                String last = "2026-11-30，收益率为5%。";
                String operation = List.of("componentNumber", "componentNoNumber", "oneComponent", "latestComponentAfterAsOf")
                        .contains(kind) ? "difference" : kind;
                String value = "difference_bp".equals(kind) ? "200" : "percent_change".equals(kind) ? "50" : "2";
                if ("zeroDivisor".equals(kind)) {
                    operation = "percent_change";
                    first = "2026-08-31，收益率为0%。";
                    value = "50";
                }
                answer = direct(value, "difference_bp".equals(kind) ? "基点" : "%", "2026-08-31至2026-11-30", "");
                answer.put("quotes", new JSONArray());
                answer.put("operation", operation);
                answer.put("components", List.of(component("zeroDivisor".equals(kind) ? "0" : "componentNumber".equals(kind) ? "3" : "4",
                                "2026-08-31", "P1", first), component("5", "2026-11-30", "P1", last)));
                if ("componentNoNumber".equals(kind)) answer.getJSONArray("components").getJSONObject(0).put("value", "未知");
                if ("oneComponent".equals(kind)) {
                    answer.put("components", List.of(answer.getJSONArray("components").getJSONObject(0)));
                }
                if ("latestComponentAfterAsOf".equals(kind)) {
                    answer.getJSONObject("answer").put("value", "1");
                    answer.getJSONArray("components").getJSONObject(1).put("date", "2026-12-02");
                }
                question = "【区间】【市场】收益率变化多少？";
                String content = first + "\n" + last;
                switch (kind) {
                    case "componentNumber": return new EvidenceDoubtFixture(question, answer, content,
                            "3", "引文|原文", "未|不|没有");
                    case "difference": return new EvidenceDoubtFixture(question, answer, content,
                            "2", "计算|重算|算出", "(?<![\\d.])1(?:\\.0+)?(?![\\d.])");
                    case "difference_bp": return new EvidenceDoubtFixture(question, answer, content,
                            "200", "计算|重算|算出", "100");
                    case "percent_change": return new EvidenceDoubtFixture(question, answer, content,
                            "50", "计算|重算|算出", "25");
                    case "zeroDivisor": return new EvidenceDoubtFixture(question, answer, content,
                            "50", "零|0", "分母|除数|无法计算|未定义");
                    case "ratio": return new EvidenceDoubtFixture(question, answer, content,
                            "2", "ratio", "不支持|未知|未支持|未核算|未校验");
                    case "componentNoNumber": return new EvidenceDoubtFixture(question, answer, content,
                            "组件|component|端点|收益率", "数值|数字", "无|未|缺");
                    case "oneComponent": return new EvidenceDoubtFixture(question, answer, content,
                            "组件|component|端点", "不足|缺|需要");
                    case "latestComponentAfterAsOf": return new EvidenceDoubtFixture(
                            "【最新】【市场】截至2026-12-01，最新已公布的收益率变化是多少？", answer, content,
                            "1", "2026-12-02", "2026-12-01", "晚|之后|超过");
                    default: throw new AssertionError(kind);
                }
        }
    }
}
