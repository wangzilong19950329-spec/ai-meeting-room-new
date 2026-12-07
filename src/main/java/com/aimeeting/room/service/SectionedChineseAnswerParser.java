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

/** Parses member prose without an extraction model; reports all defects for a single rewrite. */
final class SectionedChineseAnswerParser {
    private static final Pattern HEADING = Pattern.compile("(?m)^[ \\t]*【([^】]+)】([^\\r\\n]*)");
    private static final Pattern MD_HEADING = Pattern.compile("^[ \\t]*#{1,6}[ \\t]+");
    private static final Pattern BULLET_FIELD = Pattern.compile(
            "^[ \\t]*[-*+][ \\t]+(?=(?:理由|依据|我的预测|什么情况说明我错了|对结果题的影响|重要性)[：:])");
    private static final Pattern DRIVER = Pattern.compile("驱动\\s*(\\d+)");
    private static final Pattern FIELD = Pattern.compile(
            "(?m)^[ \\t]*(理由|依据|我的预测|什么情况说明我错了|对结果题的影响|重要性)[：:][ \\t]*");
    private static final Pattern FACT = Pattern.compile("(?<![A-Za-z0-9])([FLG])[-－](\\d+)(?!\\d)");
    private static final Pattern PERCENT = Pattern.compile("([^\\s　：:]+)[：:][ \\t]*([+-]?\\d+(?:\\.\\d+)?)%");
    private static final List<String> DRIVER_FIELDS = List.of("依据", "我的预测", "什么情况说明我错了", "对结果题的影响", "重要性");
    /** Introduces the lines a failing blind answer wrote where the program does not read. */
    static final String UNREAD_INTRO =
            "以下文字程序没有读到（程序只读【结果题】【驱动 N】标题行，以及标题下要求的“字段名：”之后的内容）：";
    /** Each unread line is shown by its start, the length the 2026-12-06 experiment 1 tested (7/7 on one rewrite). */
    private static final int UNREAD_LINE_CHARS = 120;

    private SectionedChineseAnswerParser() {
    }

    /**
     * When the answer fails, the error also lists every non-blank line the parser did not read, so the member's
     * one rewrite can see all of them instead of only the first defect: a missing 【结果题】 hides the check of its
     * 理由, and meeting 110 seat 乙 fixed the reported heading but kept its 理由 under "## 理由".
     */
    static Parsed blind(String reply, JSONObject outcome, Set<String> visibleFacts, Long memberId) {
        List<String> errors = new ArrayList<>();
        List<Line> lines = markdownLines(reply);
        List<Section> sections = sections(normalized(lines));
        List<Section> outcomes = new ArrayList<>();
        List<Section> driverSections = new ArrayList<>();
        for (Section section : sections) {
            if ("结果题".equals(section.heading)) outcomes.add(section);
            else if (DRIVER.matcher(section.heading).matches()) driverSections.add(section);
            else errors.add("不认识的标题【" + section.heading + "】");
        }
        if (outcomes.size() != 1) errors.add("结果题必须恰好出现一次，当前 " + outcomes.size() + " 次");
        if (driverSections.size() < 3 || driverSections.size() > 5) errors.add("驱动必须为 3–5 个");
        for (String id : factIds(reply)) {
            if (!visibleFacts.contains(id)) errors.add("事实 " + id + " 不存在或对你不可见");
        }
        JSONArray drivers = new JSONArray();
        Set<String> numbers = new LinkedHashSet<>();
        List<String> falsifiers = new ArrayList<>();
        for (int i = 0; i < driverSections.size(); i++) {
            Section section = driverSections.get(i);
            Matcher number = DRIVER.matcher(section.heading);
            number.matches();
            String n = number.group(1);
            String subject = "驱动 " + n;
            if (!numbers.add(n) || !String.valueOf(i + 1).equals(n)) errors.add(subject + " 编号须从 1 连续且不重复");
            if (section.firstLine.isBlank()) errors.add(subject + " 缺少主张");
            Map<String, String> fields = fields(section.body, subject, errors);
            for (String field : DRIVER_FIELDS) require(fields, field, subject, errors);
            List<String> ids = factIds(fields.get("依据"));
            if (ids.isEmpty()) errors.add(subject + " 依据缺少事实编号");
            String importance = fields.getOrDefault("重要性", "");
            if (!importance.matches("[1-5]")) errors.add(subject + " 重要性必须为 1–5 的整数");
            JSONObject driver = new JSONObject(true);
            driver.put("id", memberId + "-D" + n);
            driver.put("claim", section.firstLine.trim());
            driver.put("factIds", ids);
            driver.put("basis", fields.get("依据"));
            driver.put("prediction", fields.get("我的预测"));
            driver.put("falsifier", fields.get("什么情况说明我错了"));
            driver.put("outcomeImpact", fields.get("对结果题的影响"));
            if (importance.matches("[1-5]")) driver.put("importance", Integer.parseInt(importance));
            drivers.add(driver);
            if (fields.containsKey("什么情况说明我错了")) falsifiers.add(fields.get("什么情况说明我错了"));
        }
        JSONArray answers = new JSONArray();
        if (!outcomes.isEmpty()) {
            Section section = outcomes.get(0);
            Map<String, String> fields = fields(section.body, "结果题", errors);
            require(fields, "理由", "结果题", errors);
            String reason = fields.getOrDefault("理由", "");
            List<String> ids = factIds(reason);
            if (ids.isEmpty()) errors.add("结果题理由缺少事实编号");
            JSONObject probabilities = probabilities(section.firstLine, outcome, errors);
            JSONObject answer = new JSONObject(true);
            answer.put("questionId", outcome.getString("id"));
            answer.put("probabilities", probabilities);
            answer.put("reasons", reasons(reason, ids));
            answer.put("falsifier", String.join("；", falsifiers));
            answers.add(answer);
        }
        return new Parsed(answers, drivers, errors, errors.isEmpty() ? List.of() : unread(lines));
    }

    /**
     * A line is read when it is a 【结果题】 or 【驱动 N】 heading, or lies in a field that section uses (理由 for
     * 结果题, the five driver fields for a driver). Everything else is not: lines dropped as Markdown, a preamble,
     * an unknown section, text between a heading and its first field, and a field the section does not use.
     */
    private static List<String> unread(List<Line> lines) {
        List<String> unread = new ArrayList<>();
        Set<String> sectionFields = Set.of();
        boolean reading = false;
        for (Line line : lines) {
            if (line.raw.codePoints().noneMatch(Character::isLetterOrDigit)) continue;
            boolean read = false;
            if (line.kept != null) {
                Matcher heading = HEADING.matcher(line.kept);
                Matcher field = FIELD.matcher(line.kept);
                if (heading.lookingAt()) {
                    String name = heading.group(1).trim();
                    sectionFields = "结果题".equals(name) ? Set.of("理由")
                            : DRIVER.matcher(name).matches() ? Set.copyOf(DRIVER_FIELDS) : Set.of();
                    reading = false;
                    read = !sectionFields.isEmpty();
                } else if (field.lookingAt()) {
                    reading = sectionFields.contains(field.group(1));
                    read = reading;
                } else {
                    read = reading;
                }
            }
            if (!read) {
                String text = line.raw.strip();
                unread.add(text.length() > UNREAD_LINE_CHARS ? text.substring(0, UNREAD_LINE_CHARS) : text);
            }
        }
        return unread;
    }

    static Parsed shadow(String reply, JSONArray questions) {
        List<String> errors = new ArrayList<>();
        Map<String, Section> byId = new LinkedHashMap<>();
        for (Section section : sections(reply)) {
            if (byId.put(section.heading, section) != null) errors.add(section.heading + " 重复作答");
        }
        JSONArray answers = new JSONArray();
        for (Object raw : questions) {
            JSONObject question = (JSONObject) raw;
            String id = question.getString("id");
            Section section = byId.remove(id);
            if (section == null) {
                errors.add("缺少【" + id + "】作答");
                continue;
            }
            Matcher choice = Pattern.compile("选[ \\t]*([A-Za-z0-9_-]+)").matcher(section.firstLine.trim());
            String option = choice.matches() ? choice.group(1) : null;
            boolean valid = question.getJSONArray("options").stream()
                    .anyMatch(item -> ((JSONObject) item).getString("id").equals(option));
            if (!valid) errors.add(id + " 必须按“选 选项编号”选择已有选项");
            Map<String, String> fields = fields(section.body, id, errors);
            require(fields, "理由", id, errors);
            String reason = fields.getOrDefault("理由", "");
            JSONObject answer = new JSONObject(true);
            answer.put("questionId", id);
            answer.put("optionId", option);
            answer.put("reasons", reasons(reason, factIds(reason)));
            answers.add(answer);
        }
        for (String id : byId.keySet()) errors.add("不认识的标题【" + id + "】");
        return new Parsed(answers, new JSONArray(), errors);
    }

    static JSONObject probabilities(String text, JSONObject outcome, List<String> errors) {
        Map<String, Double> values = new LinkedHashMap<>();
        Matcher matcher = PERCENT.matcher(text);
        while (matcher.find()) {
            String label = normalizeLabel(matcher.group(1));
            double value = Double.parseDouble(matcher.group(2));
            if (values.put(label, value) != null) errors.add("结果题区间 " + label + " 重复");
            if (!Double.isFinite(value) || value < 0 || value > 100) errors.add("结果题概率必须在 0–100% 之间");
        }
        JSONObject probabilities = new JSONObject(true);
        double sum = 0;
        for (Object raw : outcome.getJSONArray("options")) {
            JSONObject option = (JSONObject) raw;
            String label = option.getString("label");
            Double value = values.remove(normalizeLabel(label));
            if (value == null) errors.add("结果题缺少区间 " + label + " 的百分比");
            else {
                probabilities.put(option.getString("id"), value);
                sum += value;
            }
        }
        if (!values.isEmpty()) errors.add("结果题含有未知区间：" + String.join("、", values.keySet()));
        if (!Double.isFinite(sum) || sum < 99 - 1e-9 || sum > 101 + 1e-9) errors.add("结果题五档概率之和必须为 100±1%");
        if (sum > 0 && Double.isFinite(sum)) {
            for (String key : probabilities.keySet()) probabilities.put(key, probabilities.getDoubleValue(key) / sum);
        }
        return probabilities;
    }

    private static String normalizeLabel(String label) {
        return label.replace("跌幅超过", "跌超").replace("涨幅超过", "涨超")
                .replace("下跌", "跌").replace("上涨", "涨").replace("在±", "±")
                .replace('－', '–').replace('-', '–').replace("%–", "–");
    }

    static JSONArray reasons(String text, List<String> ids) {
        JSONObject reason = new JSONObject(true);
        reason.put("text", text);
        reason.put("factIds", ids);
        reason.put("use", "依据");
        JSONArray reasons = new JSONArray();
        reasons.add(reason);
        return reasons;
    }

    static void require(Map<String, String> fields, String field, String subject, List<String> errors) {
        if (!fields.containsKey(field) || fields.get(field).isBlank()) errors.add(subject + " 缺少" + field);
    }

    static List<String> factIds(String text) {
        Set<String> ids = new LinkedHashSet<>();
        Matcher matcher = FACT.matcher(text == null ? "" : text);
        while (matcher.find()) ids.add(matcher.group(1) + "-" + matcher.group(2));
        return new ArrayList<>(ids);
    }

    private static Map<String, String> fields(String body, String subject, List<String> errors) {
        return fields(body, subject, errors, FIELD);
    }

    static Map<String, String> fields(String body, String subject, List<String> errors, Pattern pattern) {
        Map<String, String> fields = new LinkedHashMap<>();
        Matcher matcher = pattern.matcher(body);
        String previous = null;
        int start = 0;
        while (matcher.find()) {
            if (previous != null) fields.put(previous, body.substring(start, matcher.start()).trim());
            String field = matcher.group(1);
            if (fields.containsKey(field) || field.equals(previous)) errors.add(subject + " " + field + " 重复");
            previous = field;
            start = matcher.end();
        }
        if (previous != null) fields.put(previous, body.substring(start).trim());
        return fields;
    }

    static List<Section> sections(String reply) {
        String text = reply == null ? "" : reply;
        List<Section> sections = new ArrayList<>();
        Matcher matcher = HEADING.matcher(text);
        Section previous = null;
        int start = 0;
        while (matcher.find()) {
            if (previous != null) previous.body = text.substring(start, matcher.start());
            previous = new Section(matcher.group(1).trim(), matcher.group(2).trim());
            sections.add(previous);
            start = matcher.end();
        }
        if (previous != null) previous.body = text.substring(start);
        return sections;
    }

    /**
     * Markdown layer from 2128f6f, derived from meeting 108's Sonnet answers: bold and bullets are removed, a Markdown
     * heading that wraps a 【】 heading is unwrapped, and any other Markdown heading is dropped with the lines under
     * it. Kept by user decision 2026-12-07 but marked: it was written from examples, it is not how format problems
     * are handled (the prompt asks to copy the markers verbatim, and a failing answer's error lists every line the
     * parser did not read for the member to fix), and it must not grow more variants.
     */
    private static List<Line> markdownLines(String reply) {
        List<Line> lines = new ArrayList<>();
        if (reply == null || reply.isEmpty()) return lines;
        boolean outsideSection = false;
        int pos = 0;
        while (pos < reply.length()) {
            int nl = reply.indexOf('\n', pos);
            boolean hasCr = nl > pos && reply.charAt(nl - 1) == '\r';
            int lineEnd = nl == -1 ? reply.length() : (hasCr ? nl - 1 : nl);
            String line = reply.substring(pos, lineEnd);
            String ending = nl == -1 ? "" : (hasCr ? "\r\n" : "\n");
            pos = nl == -1 ? reply.length() : nl + 1;

            String clean = line.replace("**", "").replace("__", "");
            Matcher heading = MD_HEADING.matcher(clean);
            String kept;
            if (heading.find()) {
                String rest = clean.substring(heading.end());
                outsideSection = !HEADING.matcher(rest).matches();
                kept = outsideSection ? null : rest;
            } else if (HEADING.matcher(clean).matches()) {
                outsideSection = false;
                kept = clean;
            } else {
                kept = outsideSection ? null : clean;
            }
            lines.add(new Line(line, kept == null ? null : BULLET_FIELD.matcher(kept).replaceFirst(""), ending));
        }
        return lines;
    }

    private static String normalized(List<Line> lines) {
        StringBuilder out = new StringBuilder();
        for (Line line : lines) {
            if (line.kept != null) out.append(line.kept).append(line.ending);
        }
        return out.toString();
    }

    /** One line of a reply, and what the parser keeps of it (null when the Markdown layer drops it). */
    private static final class Line {
        final String raw;
        final String kept;
        final String ending;

        private Line(String raw, String kept, String ending) {
            this.raw = raw;
            this.kept = kept;
            this.ending = ending;
        }
    }

    static final class Parsed {
        final JSONArray answers;
        final JSONArray drivers;
        /** The defects and, for a failing blind answer, the lines not read: what a rewrite is shown. */
        final String error;
        /** The defects alone, short enough for a pause reason. */
        final String defects;

        private Parsed(JSONArray answers, JSONArray drivers, List<String> errors) {
            this(answers, drivers, errors, List.of());
        }

        private Parsed(JSONArray answers, JSONArray drivers, List<String> errors, List<String> unread) {
            this.answers = answers;
            this.drivers = drivers;
            this.defects = errors.isEmpty() ? null : String.join("；", errors);
            this.error = defects == null || unread.isEmpty() ? defects
                    : defects + "；" + UNREAD_INTRO + "\n" + String.join("\n", unread) + "\n";
        }
    }

    static final class Section {
        final String heading;
        final String firstLine;
        String body;

        private Section(String heading, String firstLine) {
            this.heading = heading;
            this.firstLine = firstLine;
        }
    }
}
