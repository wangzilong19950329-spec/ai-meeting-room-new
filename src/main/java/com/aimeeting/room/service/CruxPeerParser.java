package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.aimeeting.room.service.SectionedChineseAnswerParser.*;

/** Validates the three peer stages without a model-based extraction pass. */
final class CruxPeerParser {
    private static final Set<String> PROBLEMS = Set.of("事实读错", "事实撑不住结论", "跳步或跨期限", "口径偷换", "有别的解释", "其他");
    private static final Set<String> RESPONSES = Set.of("承认", "部分承认", "坚持");
    private static final Pattern REVIEW_FIELDS = Pattern.compile("(?m)^[ \\t]*(结论|问题类型|说明)[：:][ \\t]*");
    private static final Pattern RESPONSE_FIELDS = Pattern.compile("(?m)^[ \\t]*(理由|保留)[：:][ \\t]*");
    private static final Pattern CHANGES = Pattern.compile("(?m)^[ \\t]*变化[：:][ \\t]*([^\\r\\n]*)");

    private CruxPeerParser() { }

    static Parsed review(String raw, List<String> targets) {
        List<String> errors = new ArrayList<>();
        Map<String, Section> blocks = blocks(raw, "审查 ", new LinkedHashSet<>(targets), errors);
        JSONArray items = new JSONArray();
        for (Map.Entry<String, Section> entry : blocks.entrySet()) {
            String target = entry.getKey();
            Section block = entry.getValue();
            Map<String, String> fields = fields(block.firstLine + "\n" + block.body, target, errors, REVIEW_FIELDS);
            String conclusion = fields.get("结论");
            if (!List.of("没问题", "有问题").contains(conclusion == null ? "" : conclusion)) errors.add(target + " 结论只能为没问题或有问题");
            String type = fields.get("问题类型");
            if (("有问题".equals(conclusion) || type != null) && !PROBLEMS.contains(type == null ? "" : type)) errors.add(target + " 问题类型不合格");
            if ("有问题".equals(conclusion)) require(fields, "说明", target, errors);
            JSONObject item = new JSONObject(true);
            item.put("targetId", target);
            item.put("conclusion", conclusion);
            item.put("problemType", type);
            item.put("explanation", fields.get("说明"));
            items.add(item);
        }
        return new Parsed("items", items, errors);
    }

    static Parsed response(String raw, JSONArray opinions, Set<String> visible) {
        List<String> errors = new ArrayList<>();
        Map<String, Section> blocks = blocks(raw, "回应 ", numbers(opinions), errors);
        JSONArray items = new JSONArray();
        for (Map.Entry<String, Section> entry : blocks.entrySet()) {
            Section block = entry.getValue();
            if (!RESPONSES.contains(block.firstLine)) errors.add("回应 " + entry.getKey() + " 必须为承认、部分承认或坚持");
            Map<String, String> fields = fields(block.body, "回应 " + entry.getKey(), errors, RESPONSE_FIELDS);
            require(fields, "理由", "回应 " + entry.getKey(), errors);
            checkReason(fields.get("理由"), visible, errors);
            if ("部分承认".equals(block.firstLine)) require(fields, "保留", "回应 " + entry.getKey(), errors);
            JSONObject item = new JSONObject(true);
            item.put("number", Integer.parseInt(entry.getKey()));
            item.put("response", block.firstLine);
            item.put("reason", fields.get("理由"));
            item.put("kept", fields.get("保留"));
            items.add(item);
        }
        return new Parsed("items", items, errors);
    }

    static Parsed estimate(String raw, JSONObject outcome, JSONArray responses, Set<String> visible) {
        List<String> errors = new ArrayList<>();
        Set<String> required = new LinkedHashSet<>();
        for (Object value : responses) {
            JSONObject response = (JSONObject) value;
            if (List.of("承认", "部分承认").contains(response.getString("response"))) required.add(response.getString("number"));
        }
        StringBuilder impactText = new StringBuilder();
        List<Section> outcomes = new ArrayList<>();
        for (Section section : sections(raw)) {
            if ("结果题".equals(section.heading)) outcomes.add(section);
            else impactText.append('【').append(section.heading).append('】').append(section.firstLine).append('\n').append(section.body);
        }
        if (outcomes.size() != 1) errors.add("结果题必须恰好出现一次，当前 " + outcomes.size() + " 次");
        JSONArray answers = new JSONArray();
        if (!outcomes.isEmpty()) {
            Section section = outcomes.get(0);
            Map<String, String> fields = fields(section.body, "结果题", errors, RESPONSE_FIELDS);
            require(fields, "理由", "结果题", errors);
            checkReason(fields.get("理由"), visible, errors);
            JSONObject answer = new JSONObject(true);
            answer.put("questionId", outcome.getString("id"));
            answer.put("probabilities", probabilities(section.firstLine, outcome, errors));
            answer.put("reasons", reasons(fields.get("理由"), factIds(fields.get("理由"))));
            answers.add(answer);
        }
        JSONArray influences = new JSONArray();
        for (Map.Entry<String, Section> entry : blocks(impactText.toString(), "影响 ", required, errors).entrySet()) {
            Section section = entry.getValue();
            String text = (section.firstLine + "\n" + section.body).trim();
            Matcher lines = CHANGES.matcher(text);
            String line = null;
            int count = 0;
            while (lines.find()) { line = lines.group(1); count++; }
            if (count != 1) errors.add("影响 " + entry.getKey() + " 变化行必须恰好一次");
            JSONObject changes = changes(line, outcome, entry.getKey(), errors);
            if (CHANGES.matcher(text).replaceAll("").isBlank()) errors.add("影响 " + entry.getKey() + " 缺少变化说明");
            JSONObject influence = new JSONObject(true);
            influence.put("number", Integer.parseInt(entry.getKey()));
            influence.put("changes", changes);
            influence.put("text", text);
            influences.add(influence);
        }
        Parsed parsed = new Parsed("answers", answers, errors);
        parsed.value.put("influences", influences);
        return parsed;
    }

    private static JSONObject changes(String line, JSONObject outcome, String number, List<String> errors) {
        StringBuilder regex = new StringBuilder("^[\\s　]*");
        boolean first = true;
        for (Object raw : outcome.getJSONArray("options")) {
            if (!first) regex.append("[\\s　]+");
            first = false;
            regex.append(Pattern.quote(((JSONObject) raw).getString("label"))).append("[\\s　]+([+-]?\\d+(?:\\.\\d+)?)");
        }
        regex.append("[\\s　]*$");
        Matcher matcher = Pattern.compile(regex.toString()).matcher(line == null ? "" : line);
        JSONObject changes = new JSONObject(true);
        if (!matcher.matches()) errors.add("影响 " + number + " 变化须按结果题顺序列出全部中文区间及有符号百分点");
        else for (int b = 0; b < outcome.getJSONArray("options").size(); b++) {
            double value = Double.parseDouble(matcher.group(b + 1));
            if (!Double.isFinite(value)) errors.add("影响 " + number + " 变化必须为有限数值");
            changes.put(outcome.getJSONArray("options").getJSONObject(b).getString("id"), value);
        }
        return changes;
    }

    private static void checkReason(String reason, Set<String> visible, List<String> errors) {
        List<String> ids = factIds(reason);
        if (ids.isEmpty()) errors.add("理由须引用完整事实编号");
        for (String id : ids) if (!visible.contains(id)) errors.add("事实 " + id + " 不存在或对你不可见");
    }

    private static Map<String, Section> blocks(String raw, String prefix, Set<String> required, List<String> errors) {
        Map<String, Section> result = new LinkedHashMap<>();
        for (Section section : sections(raw)) {
            String key = section.heading.startsWith(prefix) ? section.heading.substring(prefix.length()).trim() : "";
            if (!required.contains(key)) { errors.add("未知目标或编号【" + section.heading + "】"); continue; }
            if (result.putIfAbsent(key, section) != null) errors.add("重复【" + prefix + key + "】");
        }
        for (String key : required) if (!result.containsKey(key)) errors.add("缺少【" + prefix + key + "】");
        return result;
    }

    private static Set<String> numbers(JSONArray items) {
        Set<String> numbers = new LinkedHashSet<>();
        for (Object raw : items) numbers.add(((JSONObject) raw).getString("number"));
        return numbers;
    }

    static final class Parsed {
        final JSONObject value = new JSONObject(true);
        final String error;
        Parsed(String field, JSONArray items, List<String> errors) {
            value.put(field, items);
            error = errors.isEmpty() ? null : String.join("；", errors);
        }
    }
}
