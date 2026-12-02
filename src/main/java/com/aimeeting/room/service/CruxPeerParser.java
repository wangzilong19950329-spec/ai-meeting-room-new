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

/** Validates peer stages without a model-based extraction pass. */
final class CruxPeerParser {
    private static final Set<String> PROBLEMS = Set.of("事实读错", "事实撑不住结论", "跳步或跨期限", "口径偷换", "有别的解释", "其他");
    private static final Set<String> RESPONSES = Set.of("承认", "部分承认", "坚持");
    private static final Pattern REVIEW_FIELDS = Pattern.compile("(?m)^[ \\t]*(结论|问题类型|说明)[：:][ \\t]*");
    private static final Pattern RED_FIELDS = Pattern.compile("(?m)(?:^[ \\t]*|[ \\t　]+)(结论|问题类型|说明|涉及)[：:][ \\t]*");
    private static final Pattern RESPONSE_FIELDS = Pattern.compile("(?m)^[ \\t]*(理由|保留)[：:][ \\t]*");
    private static final Pattern REPLY_FIELDS = Pattern.compile("(?m)^[ \\t]*(理由|分歧类型|可观察量|我的预测|判定数据)[：:][ \\t]*");
    private static final Set<String> DISPUTES = Set.of("事实口径", "推理", "预测");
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

    static Parsed redTeam(String raw, JSONArray answers, Set<String> visible) {
        List<String> errors = new ArrayList<>();
        Map<String, Long> owners = new LinkedHashMap<>();
        List<String> outcomes = new ArrayList<>();
        for (Object value : answers) {
            JSONObject answer = (JSONObject) value;
            if (answer.getBooleanValue("skipped")) continue;
            List<String> targets = CruxPeerDiscussion.targets(answer);
            outcomes.add(targets.get(0));
            for (String target : targets) owners.put(target, answer.getLong("memberId"));
        }
        Map<String, Section> sections = new LinkedHashMap<>();
        List<String> required = List.of("结果题-偏离", "结果题-居中");
        for (Section section : sections(raw)) {
            String name = section.heading.startsWith("红队 ") ? section.heading.substring(3).trim() : "";
            if (!required.contains(name) && !name.matches("共同判断 [1-9]\\d*")) {
                errors.add("未知红队块【" + section.heading + "】");
                continue;
            }
            if (sections.putIfAbsent(name, section) != null) errors.add("重复【红队 " + name + "】");
        }
        for (String name : required) if (!sections.containsKey(name)) errors.add("缺少【红队 " + name + "】");
        JSONArray blocks = new JSONArray();
        for (Map.Entry<String, Section> entry : sections.entrySet()) {
            String name = entry.getKey();
            Section section = entry.getValue();
            Map<String, String> fields = fields(section.firstLine + "\n" + section.body, name, errors, RED_FIELDS);
            boolean shared = !required.contains(name);
            String conclusion = fields.get("结论"), type = fields.get("问题类型");
            if (!shared && !List.of("没问题", "有问题").contains(conclusion == null ? "" : conclusion))
                errors.add(name + " 结论“" + conclusion + "”只能为没问题或有问题");
            if ((shared || "有问题".equals(conclusion) || type != null) && !PROBLEMS.contains(type == null ? "" : type))
                errors.add(name + " 问题类型“" + type + "”不合格");
            if (shared || "有问题".equals(conclusion)) {
                require(fields, "说明", name, errors);
                List<String> reasonErrors = new ArrayList<>();
                checkReason(fields.get("说明"), visible, reasonErrors);
                for (String error : reasonErrors) errors.add(name + " " + error);
            }
            Set<String> targets = new LinkedHashSet<>();
            if (shared) {
                require(fields, "涉及", name, errors);
                Set<Long> members = new LinkedHashSet<>();
                String involved = fields.getOrDefault("涉及", "").trim();
                for (String target : involved.split("[、，,；;\\s　]+")) {
                    if (target.isEmpty()) continue;
                    if (!targets.add(target)) errors.add(name + " 重复目标 " + target);
                    if (!owners.containsKey(target)) errors.add(name + " 未知目标 " + target);
                    else members.add(owners.get(target));
                }
                if (members.size() < 2) errors.add(name + " 必须涉及至少两位不同议员的已有目标");
            } else targets.addAll(outcomes);
            JSONObject block = new JSONObject(true);
            block.put("name", name);
            if (!shared) block.put("conclusion", conclusion);
            block.put("problemType", type);
            block.put("explanation", fields.get("说明"));
            block.put("targetIds", new JSONArray(new ArrayList<>(targets)));
            blocks.add(block);
        }
        // An invalid group never contributes partially accepted critiques.
        return new Parsed("blocks", errors.isEmpty() ? blocks : new JSONArray(), errors);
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

    static Parsed reply(String raw, JSONArray opinions, Set<String> visible) {
        List<String> errors = new ArrayList<>();
        Map<String, Section> blocks = blocks(raw, "答复 ", numbers(opinions), errors);
        JSONArray items = new JSONArray();
        for (Map.Entry<String, Section> entry : blocks.entrySet()) {
            Section block = entry.getValue();
            String subject = "答复 " + entry.getKey();
            if (!List.of("撤回", "仍坚持").contains(block.firstLine))
                errors.add(subject + " 的“" + block.firstLine + "”不合格，只能为撤回或仍坚持");
            Map<String, String> fields = fields(block.body, subject, errors, REPLY_FIELDS);
            require(fields, "理由", subject, errors);
            List<String> reasonErrors = new ArrayList<>();
            checkReason(fields.get("理由"), visible, reasonErrors);
            for (String error : reasonErrors) errors.add(subject + " " + error);
            String type = fields.get("分歧类型");
            if ("仍坚持".equals(block.firstLine)) {
                if (!DISPUTES.contains(type == null ? "" : type)) errors.add(subject + " 分歧类型只能为事实口径、推理或预测");
                if ("预测".equals(type)) {
                    for (String name : List.of("可观察量", "我的预测", "判定数据")) require(fields, name, subject, errors);
                    resolvingData(fields.get("判定数据"), subject, errors);
                }
            }
            JSONObject item = new JSONObject(true);
            int number = Integer.parseInt(entry.getKey());
            JSONObject opinion = CruxPeerDiscussion.byNumber(opinions, number);
            item.put("number", number);
            item.put("opinionNumber", opinion.get("opinionNumber"));
            item.put("targetId", opinion.get("targetId"));
            item.put("reply", block.firstLine);
            item.put("replyReason", fields.get("理由"));
            if ("仍坚持".equals(block.firstLine)) {
                item.put("disputeType", type);
                if ("预测".equals(type)) {
                    item.put("observable", fields.get("可观察量"));
                    item.put("reviewerPrediction", fields.get("我的预测"));
                    item.put("resolvingData", fields.get("判定数据"));
                }
            }
            items.add(item);
        }
        return new Parsed("items", items, errors);
    }

    private static void resolvingData(String data, String subject, List<String> errors) {
        if (data == null || data.isBlank()) return;
        // Keep a human-readable line while requiring its three named components.
        Matcher publisher = Pattern.compile("发布方[：:]\\s*([^；;。\\r\\n]+)").matcher(data);
        Matcher date = Pattern.compile("可判定日期[：:]\\s*(\\d{4})[-年/](\\d{1,2})[-月/](\\d{1,2})日?").matcher(data);
        if (!publisher.find()) errors.add(subject + " 判定数据缺少发布方");
        else if (data.substring(0, publisher.start()).replaceAll("[；;\\s　]", "").isBlank()) errors.add(subject + " 判定数据缺少数据名称");
        if (!date.find()) errors.add(subject + " 判定数据缺少可判定日期");
        else try {
            java.time.LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)), Integer.parseInt(date.group(3)));
        } catch (java.time.DateTimeException invalid) { errors.add(subject + " 判定数据的可判定日期无效"); }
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
