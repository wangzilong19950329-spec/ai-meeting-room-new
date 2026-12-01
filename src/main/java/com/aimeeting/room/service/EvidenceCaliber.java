package com.aimeeting.room.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Carries source caliber to the models and converts units for advisory numeric comparisons. */
final class EvidenceCaliber {
    private static final String MARKER = "\n【口径】";
    static final String QUESTION_FORMAT = "{\"question\":\"取证题\",\"caliber\":{\"metric\":\"指标定义\","
            + "\"unit\":\"单位\",\"currency\":\"币种\",\"scope\":\"实体或分部范围\","
            + "\"period\":\"数据日期或起止日期\",\"sameSeries\":false,\"series\":\"序列\",\"instrument\":\"工具\"}}";
    static final String QUESTION_HINT = "每道取证题用 question 和 caliber 对象保存口径：metric 指标定义、unit 单位、currency 币种、"
            + "scope 实体或分部、period 数据日期或起止日期。比较两日变化时 sameSeries=true，固定同一 series 序列或 instrument 工具；"
            + "不要混用恒定期限序列和单只债券。定性问题不需要的字段写空或不适用，不要编造数值口径。\n";
    static final String SOURCE_HINT = "逐个说明每个数字的实际口径和它自己的原文引文（components.caliber 和 components.quote），直接引用的数字也要列出。"
            + "按来源原文说明指标、单位、币种、范围、期间、序列或工具，不要为了与问题标签一致而改写来源的实际口径。"
            + "区间变化的端点写各自日期和原始单位；来源未说明的字段写空或不适用，不要猜测。\n";

    private EvidenceCaliber() { }

    static String request(Object value) {
        if (value instanceof JSONObject) {
            JSONObject question = (JSONObject) value;
            String text = question.getString("question");
            JSONObject caliber = question.getJSONObject("caliber");
            return text == null ? "" : text + (caliber == null ? "" : MARKER + caliber.toJSONString());
        }
        return value instanceof String ? (String) value : "";
    }

    static JSONObject questionCaliber(String request) {
        int marker = request == null ? -1 : request.lastIndexOf(MARKER);
        if (marker < 0) return null;
        try { return JSON.parseObject(request.substring(marker + MARKER.length())); }
        catch (RuntimeException invalid) { return null; }
    }

    static String questionText(String request) {
        return questionCaliber(request) == null ? request : request.substring(0, request.lastIndexOf(MARKER));
    }

    static void putQuestion(JSONObject record, String request) {
        record.put("question", questionText(request));
        JSONObject caliber = questionCaliber(request);
        if (caliber != null) record.put("caliber", caliber);
    }

    static String normalize(String text) {
        return unicode(text).replaceAll("[\\p{P}\\p{Z}\\s]+", "");
    }

    private static String unicode(String text) {
        return Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).trim();
    }

    private static boolean specified(String text) {
        return !unicode(text).isBlank() && !List.of("不适用", "na", "不涉及").contains(normalize(text));
    }

    private static String currency(String text) {
        if (!specified(text)) return "";
        String value = normalize(text);
        if (List.of("usd", "美元", "美金", "us$", "$us").contains(value)) return "USD";
        if (List.of("cny", "rmb", "人民币", "人民币元", "元", "¥", "￥").contains(value)) return "CNY";
        if (List.of("hkd", "港元", "港币", "hk$").contains(value)) return "HKD";
        if (List.of("eur", "欧元", "€").contains(value)) return "EUR";
        return value;
    }

    private static final class Unit {
        final String dimension;
        final double scale;

        Unit(String dimension, double scale) { this.dimension = dimension; this.scale = scale; }
    }

    private static Unit unit(String text) {
        String value = unicode(text).replaceAll("[\\p{Z}\\s]+", "").replace("每", "/");
        String[] ratio = value.split("/", -1);
        if (ratio.length == 2 && !ratio[0].isEmpty() && !ratio[1].isEmpty()) {
            Unit numerator = unit(ratio[0]), denominator = unit(ratio[1]);
            return new Unit(numerator.dimension + "/" + denominator.dimension, numerator.scale / denominator.scale);
        }
        if (List.of("%", "百分比", "百分数", "百分点", "percent", "percentagepoints").contains(value)) return new Unit("rate", .01);
        if (List.of("基点", "bp", "bps", "basispoints").contains(value)) return new Unit("rate", .0001);
        if (List.of("吨", "tonne", "tonnes", "t").contains(value)) return new Unit("mass", 1000);
        if (List.of("公斤", "千克", "kg").contains(value)) return new Unit("mass", 1);
        value = normalize(value);
        String dimension = "";
        String[][] currencies = {{"USD", "美元", "美金", "usd", "us$"}, {"HKD", "港元", "港币", "hkd", "hk$"},
                {"EUR", "欧元", "eur", "€"}, {"CNY", "人民币", "cny", "rmb", "元"}};
        for (String[] names : currencies) {
            for (int i = 1; i < names.length; i++) {
                if (value.contains(names[i])) {
                    dimension = names[0];
                    value = value.replace(names[i], "");
                }
            }
            if (!dimension.isEmpty()) break;
        }
        if ("CNY".equals(dimension)) value = value.replace("元", "");
        if (dimension.isEmpty() && value.endsWith("股")) {
            dimension = "shares";
            value = value.substring(0, value.length() - 1);
        }
        double scale;
        switch (value) {
            case "": scale = 1; break;
            case "千": case "thousand": scale = 1e3; break;
            case "万": scale = 1e4; break;
            case "百万": case "million": case "millions": scale = 1e6; break;
            case "千万": scale = 1e7; break;
            case "亿": scale = 1e8; break;
            case "十亿": case "billion": case "billions": scale = 1e9; break;
            case "万亿": case "trillion": scale = 1e12; break;
            default: return new Unit(normalize(text), 1);
        }
        return new Unit(dimension.isEmpty() ? normalize(text) : dimension, scale);
    }

    static List<Double> convert(List<Double> values, String from, String to) {
        Unit source = unit(from), target = unit(to);
        if (values == null || !source.dimension.equals(target.dimension)) return null;
        List<Double> result = new ArrayList<>();
        for (double value : values) result.add(value * source.scale / target.scale);
        return result;
    }

    /** A currency supplied separately still distinguishes amounts with units such as 百万. */
    static String numericUnit(JSONObject answer) {
        String declared = answer.getString("unit");
        JSONObject caliber = answer.getJSONObject("caliber");
        String currency = caliber == null ? "" : currency(caliber.getString("currency"));
        if (currency.isEmpty() || !unit(declared).dimension.equals(normalize(declared))) return declared;
        return (declared == null ? "" : declared) + currency;
    }

    static String unitHint(String declared, String source) {
        if (!specified(declared) || !specified(source)) return null;
        Unit first = unit(declared), second = unit(source);
        return first.dimension.equals(second.dimension) && first.scale == second.scale ? null
                : "单位或数量级疑点：声明为「" + declared + "」，原始单位为「" + source + "」，请结合原文核实";
    }
}
