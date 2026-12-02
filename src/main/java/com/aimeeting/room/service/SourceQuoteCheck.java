package com.aimeeting.room.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks that answers have figures and genuine quotes from pages available by the cutoff.
 * Numeric, date and caliber doubts are hints for the reviewer, which judges the page's meaning.
 */
final class SourceQuoteCheck {
    static final String VERIFIED = "VERIFIED";
    static final String FAILED = "FAILED";
    static final String NO_ANSWER = "NO_ANSWER";

    /** The fetch API returns markdown, which escapes punctuation the models quote without the backslash. */
    private static final Pattern MD_ESCAPE = Pattern.compile("\\\\([\\\\`*_{}\\[\\]()#+\\-.!%|<>~^$=&:;,\"'/?@])");
    private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    /** A comma separates thousands only before exactly three digits; otherwise it is a decimal comma (19,45). */
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\d.,])-?\\d{1,3}(?:,\\d{3})+(?!\\d)(?:\\.\\d+)?|(?<![\\d.,])-?\\d+(?:[.,]\\d+)?");
    private static final Pattern THOUSANDS = Pattern.compile("-?\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?");
    private static final Pattern FRACTION = Pattern.compile(
            "(?<![\\d.])(\\d+)[- \u2010-\u2015\u2212](\\d)/(\\d)(?![\\d/])|(?<![\\d.])(\\d+)\\s?(\\d)⁄(\\d)");
    private static final Pattern FIELD_DATE = Pattern.compile("(\\d{4})[-/年.](\\d{1,2})[-/月.](\\d{1,2})");
    private static final Pattern TARGET = Pattern.compile("截至(\\d{4}-\\d{2}-\\d{2})");
    /** The type the question was asked as; 截至 means "on that day" only for a day's level or a change. */
    private static final Pattern TYPE = Pattern.compile("^\\s*【(当日|区间|最新|预测)】");
    private static final Pattern CATEGORY = Pattern.compile("^\\s*(?:【(?:当日|区间|最新|预测)】\\s*)?【(公司|市场)】");
    static final String LATEST = "最新";
    private static final Pattern FIELD_MONTH = Pattern.compile("(\\d{4})\\s*[-/年.]\\s*(\\d{1,2})(?!\\d)(?!\\s*[-/.月]\\s*\\d)");
    private static final Pattern HINT_MONTHS = Pattern.compile("(\\d{1,2})\\s*月?\\s*[—–\\-~至到]\\s*(\\d{1,2})\\s*月");
    private static final Pattern HINT_YEAR = Pattern.compile("财年|全年|年度");
    private static final Pattern HINT_NINE = Pattern.compile("前三季度|九个月");
    private static final Pattern HINT_HALF = Pattern.compile("上半年|六个月|中期|半年");
    private static final Pattern HINT_QUARTER = Pattern.compile("第[一二三四1-4]季度|[一二三四]季度|单季|Q[1-4]|季度");
    private static final Pattern ASK_CUMULATIVE = Pattern.compile("累计|前三季度|年初至今|1\\s*[—–\\-~至]\\s*\\d{1,2}\\s*月");
    private static final Pattern ASK_MONTH = Pattern.compile("\\d{4}年\\d{1,2}月(?!\\s*\\d)|当月|月度|单月");
    private static final Pattern ASK_QUARTER = Pattern.compile("第[一二三四1-4]季度|[一二三四]季度|Q[1-4]|单季|季度");
    private static final Pattern ASK_HALF = Pattern.compile("上半年|下半年|中期|半年");
    private static final Pattern ASK_YEAR = Pattern.compile("全年|年度|财年");
    /** Company results come out quarterly, whatever span a figure quoted from them covers. */
    private static final Pattern REPORT = Pattern.compile("财报|业绩|季报|年报|财季|中期报告");
    static final String FORECAST = "预测";
    private static final String MONTH = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)";
    private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep",
            "oct", "nov", "dec");
    /** Tried in order; a later form never reads inside a span an earlier one took. */
    private static final List<Map.Entry<String, Pattern>> DATE_FORMS = List.of(
            Map.entry("ymd", Pattern.compile("(?<!\\d)(\\d{4}) ?[-/年.] ?(\\d{1,2}) ?[-/月.] ?(\\d{1,2})(?!\\d)")),
            Map.entry("ymd8", Pattern.compile("(?<!\\d)(20\\d{2})(\\d{2})(\\d{2})(?!\\d)")),
            Map.entry("mdy", Pattern.compile("(?<![\\d/-])(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})(?!\\d)")),
            Map.entry("mon_d_y", Pattern.compile("\\b" + MONTH + "[a-z]*\\.? ?(\\d{1,2}),? ?(\\d{4})(?!\\d)")),
            Map.entry("md_cn", Pattern.compile("(?<![\\d年./-])(\\d{1,2}) ?月 ?(\\d{1,2}) ?日")),
            Map.entry("md_us", Pattern.compile("(?<![\\d/.])(\\d{1,2})/(\\d{1,2})(?![\\d/])")),
            Map.entry("mon_d", Pattern.compile("\\b" + MONTH + "[a-z]*\\.? ?(\\d{1,2})(?!\\d)")),
            Map.entry("d_mon", Pattern.compile("(?<!\\d)(\\d{1,2}) ?" + MONTH + "[a-z]*\\b")),
            Map.entry("d_only", Pattern.compile("(?<![\\d月/.-])(\\d{1,2}) ?日(?!\\d)|\\bthe (\\d{1,2})(?:st|nd|rd|th)\\b")));
    private static final Map<String, Double> TOLERANCE = Map.of("bp", 3.0, "pct", 0.05, "pt", 0.2);

    private SourceQuoteCheck() {}

    static final class Page {
        final String id;
        final String url;
        /** Publication date in Beijing time, or null when the search gave none. */
        final String date;
        final String content;

        Page(String id, String url, String date, String content) {
            this.id = id;
            this.url = url;
            this.date = date;
            this.content = content;
        }
    }

    static final class Result {
        final String status;
        final List<String> problems;
        final List<String> hints;
        final List<Double> values;

        private Result(String status, List<String> problems, List<Double> values) {
            this(status, problems, values, List.of());
        }

        private Result(String status, List<String> problems, List<Double> values, List<String> hints) {
            this.status = status;
            this.problems = problems;
            this.hints = hints;
            this.values = values;
        }
    }

    static Result verify(String question, String asOf, JSONObject extraction, List<Page> pages) {
        question = EvidenceCaliber.questionText(question);
        JSONObject answer = extraction == null ? null : extraction.getJSONObject("answer");
        if (answer == null) {
            String reason = extraction == null ? "" : String.valueOf(extraction.getString("reason"));
            return new Result(NO_ANSWER, List.of(reason.length() > 200 ? reason.substring(0, 200) : reason), null);
        }
        List<Double> values = values(answer.getString("value"));
        if (values.isEmpty()) return new Result(FAILED, List.of("answer value has no number"), null);
        String reported = answer.getString("value");
        Map<String, Page> byId = new HashMap<>();
        for (Page page : pages) byId.put(page.id, page);
        List<String> problems = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        JSONObject caliber = answer.getJSONObject("caliber");
        String unitHint = caliber == null ? null : EvidenceCaliber.unitHint(answer.getString("unit"), caliber.getString("unit"));
        if (unitHint != null) hints.add(unitHint);
        String operation = extraction.getString("operation") == null ? "none" : extraction.getString("operation").trim();
        JSONArray components = extraction.getJSONArray("components");
        if (!"none".equals(operation) && (components == null || components.isEmpty())) {
            hints.add("答案 " + reported + " 的运算组件不足，需要两个数值端点");
        }
        String target = targetDate(question);
        Set<String> answerDates;
        if ("none".equals(operation) || components == null || components.isEmpty()) {
            JSONArray quotes = extraction.getJSONArray("quotes");
            if (quotes == null || quotes.isEmpty()) problems.add("no quotes");
            StringBuilder joined = new StringBuilder();
            boolean targetBacked = false;
            for (int i = 0; quotes != null && i < quotes.size(); i++) {
                JSONObject quote = quotes.getJSONObject(i);
                Page page = checkQuote(byId, quote.getString("page"), quote.getString("text"), asOf, "quote", problems);
                joined.append(' ').append(quote.getString("text"));
                if (target != null && dateBacked(target, quote.getString("text"), page)) targetBacked = true;
            }
            for (double value : values) {
                if (!inQuote(value, joined.toString())) hints.add("数字 " + value + " 未在原文引文中找到");
            }
            answerDates = fieldDates(answer.getString("period"));
            if (target != null && answerDates.contains(target) && !targetBacked) {
                hints.add("数字 " + reported + " 的日期 " + target + " 未获引文或页面发布日期支持");
            }
        } else {
            List<Double> figures = new ArrayList<>();
            boolean supported = List.of("difference", "difference_bp", "percent_change").contains(operation);
            boolean convertible = true;
            for (int i = 0; i < components.size(); i++) {
                JSONObject component = components.getJSONObject(i);
                String what = "component " + (i + 1);
                Page page = checkQuote(byId, component.getString("page"), component.getString("quote"), asOf, what, problems);
                List<Double> figure = values(component.getString("value"));
                if (figure.isEmpty()) {
                    hints.add("答案 " + reported + " 的组件 " + (i + 1) + " 缺少数值");
                    continue;
                }
                if (!inQuote(figure.get(0), component.getString("quote"))) {
                    hints.add("组件 " + (i + 1) + " 的数字 " + figure.get(0) + " 未在自己的原文引文中找到");
                }
                for (String date : fieldDates(component.getString("date"))) {
                    if (!dateBacked(date, component.getString("quote"), page)) {
                        hints.add("组件 " + (i + 1) + " 的数字 " + figure.get(0) + "，日期 " + date + " 未获引文或页面发布日期支持");
                    }
                }
                double value = figure.get(0);
                if (supported && component.getJSONObject("caliber") != null) {
                    JSONObject first = components.getJSONObject(0).getJSONObject("caliber");
                    String targetUnit = "difference_bp".equals(operation) ? "%"
                            : "difference".equals(operation) ? answer.getString("unit")
                            : first == null ? null : first.getString("unit");
                    List<Double> converted = EvidenceCaliber.convert(List.of(value),
                            component.getJSONObject("caliber").getString("unit"), targetUnit);
                    if (converted == null) {
                        hints.add("变化端点单位无法换算：" + component.getJSONObject("caliber").getString("unit")
                                + " 与 " + targetUnit + "，请复核运算和数量级");
                        convertible = false;
                    } else value = converted.get(0);
                }
                figures.add(value);
            }
            if (figures.size() >= 2) {
                Double computed = compute(operation, figures.get(0), figures.get(figures.size() - 1));
                if (!supported) {
                    hints.add("答案 " + reported + " 的运算 " + operation + " 程序不支持，请依据原文核算");
                } else if (computed == null) {
                    hints.add("答案 " + reported + " 的 percent_change 分母为零，程序无法计算");
                } else if (convertible) {
                    double tolerance = Math.max(0.6 * Math.pow(10, -decimals(answer.getString("value"))),
                            0.005 * Math.abs(values.get(0)));
                    if (Math.abs(computed - values.get(0)) > tolerance) {
                        hints.add(String.format("答案 %s 按 %s 计算得 %.4f，与声明数值不同", reported, operation, computed));
                    }
                }
            } else {
                hints.add("答案 " + reported + " 的运算组件不足，需要两个数值端点");
            }
            // The data's date is the date field; a label like "截至10-23可得的最新" says nothing about it.
            answerDates = fieldDates(components.getJSONObject(components.size() - 1).getString("date"));
        }
        String type = questionType(question);
        if (LATEST.equals(type)) {
            for (String date : answerDates) {
                if (date.compareTo(asOf) > 0) hints.add("答案 " + reported + " 的最新数据日期 " + date + " 晚于截至日 " + asOf);
            }
        }
        if (!problems.isEmpty()) return new Result(FAILED, problems, values, hints);
        if ("none".equals(operation) && components != null) {
            for (int i = 0; i < components.size(); i++) {
                JSONObject component = components.getJSONObject(i);
                checkQuote(byId, component.getString("page"), component.getString("quote"), asOf,
                        "component " + (i + 1), problems);
                List<Double> figures = values(component.getString("value"));
                if (figures.isEmpty()) hints.add("答案 " + reported + " 的组件 " + (i + 1) + " 缺少数值");
                for (double value : figures) {
                    if (!inQuote(value, component.getString("quote"))) hints.add("数字 " + value + " 不在自己的原文引文中");
                }
            }
            if (!problems.isEmpty()) return new Result(FAILED, problems, values, hints);
        }
        if (LATEST.equals(type) && ("none".equals(operation) || components == null || components.isEmpty())) {
            Span span = Span.of(answer.getString("period"), answer.getString("statement"));
            String asked = askedSpan(question);
            if (asked != null && span != null && span.kind != null && !asked.equals(span.kind)) {
                hints.add("答案 " + reported + " 的期间跨度为" + spanName(span.kind) + "（" + span.start + "至" + span.end
                        + "），问题要求" + spanName(asked) + "口径");
            }
            LocalDate due = nextReleaseDue(question, asked, span);
            if (due != null && due.isBefore(LocalDate.parse(asOf))) {
                hints.add("答案 " + reported + " 的数据期间截至 " + span.end + "，按发布周期推算 " + due + " 应有更新一期，请查原文");
            }
        }
        // The latest published figure or a named forecast is for its own period, not for the 截至 day.
        if (LATEST.equals(type) || FORECAST.equals(type)) return new Result(VERIFIED, List.of(), values, hints);
        if (target != null && !answerDates.contains(target)) {
            hints.add("答案 " + reported + " 的日期为 " + answerDates + "（期间 " + answer.getString("period")
                    + "），问题要求 " + target);
        }
        return new Result(VERIFIED, List.of(), values, hints);
    }

    private static Page checkQuote(Map<String, Page> byId, String pageId, String text, String asOf, String what,
                                   List<String> problems) {
        Page page = pageId == null ? null : byId.get(pageId.trim());
        if (page == null) {
            problems.add(what + ": unknown page " + pageId);
            return null;
        }
        String quote = norm(text);
        if (quote.isEmpty() || !norm(page.content).contains(quote)) {
            problems.add(what + ": quote not found verbatim in " + page.id);
        }
        if (page.date != null && page.date.compareTo(asOf) > 0) {
            problems.add(what + ": page " + page.id + " dated " + page.date + " after asOf");
        }
        return page;
    }

    private static Double compute(String operation, double first, double last) {
        switch (operation) {
            case "difference": return last - first;
            case "difference_bp": return (last - first) * 100;
            case "percent_change": return first == 0 ? null : (last / first - 1) * 100;
            default: return null;
        }
    }

    /**
     * A dated figure needs that date in its quote; else the nearest date before the quote in the same paragraph;
     * else, for prose only, a page published that day. An undated table row never borrows the page's date.
     */
    static boolean dateBacked(String date, String quote, Page page) {
        String pageDate = page == null ? null : page.date;
        List<String> named = findDates(quote, pageDate);
        if (!named.isEmpty()) return named.contains(date);
        String wanted = norm(quote).toLowerCase();
        if (!wanted.isEmpty() && page != null && page.content != null) {
            for (String line : page.content.split("\n")) {
                String spaced = spaced(line);
                StringBuilder compact = new StringBuilder();
                List<Integer> index = new ArrayList<>();
                for (int i = 0; i < spaced.length(); i++) {
                    if (spaced.charAt(i) != ' ') {
                        compact.append(spaced.charAt(i));
                        index.add(i);
                    }
                }
                int at = compact.indexOf(wanted);
                if (at < 0) continue;
                int start = index.get(at);
                List<String> before = findDates(spaced.substring(Math.max(0, start - 300), start), pageDate);
                if (!before.isEmpty()) return before.get(before.size() - 1).equals(date);
                break;
            }
        }
        if (quote != null && quote.contains("|")) return false;
        return date.equals(pageDate);
    }

    /** Dates the text names, in order. A month and day without a year take the year of the page's publication. */
    static List<String> findDates(String text, String pageDate) {
        String t = spaced(text);
        LocalDate published = parse(pageDate);
        TreeMap<Integer, String> found = new TreeMap<>();
        List<int[]> taken = new ArrayList<>();
        // A mixed fraction's slash does not name a month and day.
        Matcher fractions = FRACTION.matcher(t);
        while (fractions.find()) taken.add(new int[]{fractions.start(), fractions.end()});
        for (Map.Entry<String, Pattern> form : DATE_FORMS) {
            Matcher m = form.getValue().matcher(t);
            while (m.find()) {
                int start = m.start();
                if (taken.stream().anyMatch(span -> span[0] <= start && start < span[1])) continue;
                String date = read(form.getKey(), m, published);
                if (date == null) continue;
                found.put(start, date);
                taken.add(new int[]{start, m.end()});
            }
        }
        return new ArrayList<>(found.values());
    }

    private static String read(String kind, Matcher m, LocalDate published) {
        switch (kind) {
            case "ymd":
            case "ymd8":
                return iso(m.group(1), m.group(2), m.group(3));
            case "mdy":
                return iso(m.group(3), m.group(1), m.group(2));
            case "mon_d_y":
                return iso(m.group(3), String.valueOf(MONTHS.indexOf(m.group(1)) + 1), m.group(2));
            case "d_only": {
                if (published == null) return null;
                int day = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
                for (int back = 0; back <= 31; back++) {
                    LocalDate candidate = published.minusDays(back);
                    if (candidate.getDayOfMonth() == day) return candidate.toString();
                }
                return null;
            }
            default: {
                if (published == null) return null;
                int month;
                int day;
                if ("mon_d".equals(kind)) {
                    month = MONTHS.indexOf(m.group(1)) + 1;
                    day = Integer.parseInt(m.group(2));
                } else if ("d_mon".equals(kind)) {
                    month = MONTHS.indexOf(m.group(2)) + 1;
                    day = Integer.parseInt(m.group(1));
                } else {
                    month = Integer.parseInt(m.group(1));
                    day = Integer.parseInt(m.group(2));
                }
                int year = published.getYear();
                if (month > published.getMonthValue() || (month == published.getMonthValue() && day > published.getDayOfMonth())) {
                    year--;
                }
                return iso(String.valueOf(year), String.valueOf(month), String.valueOf(day));
            }
        }
    }

    static List<Double> numbers(String text) {
        String t = MD_ESCAPE.matcher(nfkc(text)).replaceAll("$1");
        // Identifier fields distinguish CSV rows from decimal commas and grouped thousands in prose.
        StringBuilder rows = new StringBuilder();
        for (String row : t.split("\\R")) {
            String[] fields = row.split(",", -1);
            if (fields.length >= 3) {
                for (String field : fields) {
                    if (field.trim().matches("[\\p{L}][\\p{L}\\d_-]*")) {
                        row = row.replace(',', ' ');
                        break;
                    }
                }
            }
            rows.append(row).append('\n');
        }
        t = rows.toString();
        List<Double> numbers = new ArrayList<>();
        Matcher fraction = FRACTION.matcher(t);
        while (fraction.find()) {
            int base = fraction.group(1) != null ? 1 : 4;
            numbers.add(Integer.parseInt(fraction.group(base))
                    + Double.parseDouble(fraction.group(base + 1)) / Double.parseDouble(fraction.group(base + 2)));
        }
        Matcher number = NUMBER.matcher(t);
        while (number.find()) {
            String raw = number.group();
            numbers.add(THOUSANDS.matcher(raw).matches()
                    ? Double.parseDouble(raw.replace(",", "")) : Double.parseDouble(raw.replace(',', '.')));
        }
        return numbers;
    }

    private static boolean inQuote(double value, String quote) {
        for (double number : numbers(quote)) {
            if (Math.abs(Math.abs(value) - Math.abs(number)) < 1e-9) return true;
        }
        return false;
    }

    /** Expands mixed fractions in normalized text before numbers and their units are read. */
    static String expandMixedFractions(String normalized) {
        Matcher fraction = FRACTION.matcher(normalized);
        StringBuffer expanded = new StringBuffer();
        while (fraction.find()) {
            int base = fraction.group(1) != null ? 1 : 4;
            double number = Integer.parseInt(fraction.group(base))
                    + Double.parseDouble(fraction.group(base + 1)) / Double.parseDouble(fraction.group(base + 2));
            fraction.appendReplacement(expanded, Double.toString(number));
        }
        fraction.appendTail(expanded);
        return expanded.toString();
    }

    /** Mixed fractions are one value; a hyphen between decimals separates a range. */
    static List<Double> values(String value) {
        String s = expandMixedFractions(nfkc(value)).replace(",", "").replaceAll("(?<=\\d)\\s*[-–~至到]\\s*(?=\\d)", " | ");
        List<Double> values = new ArrayList<>();
        Matcher m = Pattern.compile("-?\\d+(?:\\.\\d+)?").matcher(s);
        while (m.find()) values.add(Double.parseDouble(m.group()));
        return values;
    }

    private static int decimals(String value) {
        Matcher m = Pattern.compile("\\.(\\d+)").matcher(nfkc(value));
        return m.find() ? m.group(1).length() : 0;
    }

    private static Set<String> fieldDates(String text) {
        Set<String> dates = new TreeSet<>();
        Matcher m = FIELD_DATE.matcher(nfkc(text));
        while (m.find()) {
            String date = iso(m.group(1), m.group(2), m.group(3));
            if (date != null) dates.add(date);
        }
        return dates;
    }

    /**
     * The span a figure covers: two dates or months in its period field, one month, or, when the field names a single
     * day, what its statement says (财年, 六个月, 7—9月). Null when it cannot be told, so nothing is held against it.
     */
    static final class Span {
        final LocalDate start;
        final LocalDate end;
        final String kind;

        private Span(LocalDate start, LocalDate end) {
            this.start = start;
            this.end = end;
            this.kind = start == null ? null : kindOf(java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1);
        }

        static Span of(String period, String statement) {
            String field = nfkc(period);
            List<LocalDate> days = new ArrayList<>();
            Matcher m = FIELD_DATE.matcher(field);
            while (m.find()) {
                String date = iso(m.group(1), m.group(2), m.group(3));
                if (date != null) days.add(LocalDate.parse(date));
            }
            if (days.size() >= 2) return new Span(days.get(0), days.get(days.size() - 1));
            List<LocalDate> months = new ArrayList<>();
            m = FIELD_MONTH.matcher(field);
            while (m.find()) {
                String date = iso(m.group(1), m.group(2), "1");
                if (date != null) months.add(LocalDate.parse(date));
            }
            String said = nfkc(statement);
            if (days.isEmpty() && months.size() >= 2) {
                return new Span(months.get(0), months.get(months.size() - 1).plusMonths(1).minusDays(1));
            }
            LocalDate end = !days.isEmpty() ? days.get(0)
                    : months.size() == 1 ? months.get(0).plusMonths(1).minusDays(1) : null;
            if (end == null) return null;
            Integer spanMonths = hintedMonths(said);
            if (spanMonths != null) return new Span(end.plusDays(1).minusMonths(spanMonths), end);
            if (days.isEmpty()) return new Span(months.get(0), end);
            return new Span(null, end);
        }

        private static Integer hintedMonths(String said) {
            Matcher range = HINT_MONTHS.matcher(said);
            if (range.find()) {
                int from = Integer.parseInt(range.group(1));
                int to = Integer.parseInt(range.group(2));
                if (from >= 1 && to <= 12 && to >= from) return to - from + 1;
            }
            if (HINT_YEAR.matcher(said).find()) return 12;
            if (HINT_NINE.matcher(said).find()) return 9;
            if (HINT_HALF.matcher(said).find()) return 6;
            if (HINT_QUARTER.matcher(said).find()) return 3;
            return null;
        }

        private static String kindOf(long days) {
            if (days <= 3) return "day";
            if (days <= 35) return "month";
            if (days <= 100) return "quarter";
            if (days <= 190) return "half-year";
            if (days <= 300) return "cumulative";
            if (days <= 380) return "year";
            return "multi-year";
        }
    }

    /** The span a question asks for, or null when it names none; a cumulative figure is not held to one. */
    static String askedSpan(String question) {
        String q = nfkc(question);
        if (ASK_CUMULATIVE.matcher(q).find()) return null;
        if (ASK_MONTH.matcher(q).find()) return "month";
        if (ASK_QUARTER.matcher(q).find()) return "quarter";
        if (ASK_HALF.matcher(q).find()) return "half-year";
        if (ASK_YEAR.matcher(q).find()) return "year";
        return null;
    }

    private static String spanName(String kind) {
        switch (kind) {
            case "day": return "单日";
            case "month": return "月度";
            case "quarter": return "季度";
            case "half-year": return "半年";
            case "cumulative": return "累计";
            case "year": return "年度";
            default: return "多年";
        }
    }

    /**
     * When the next release after this figure was due: its end, one release cycle, and the usual delay before
     * publication. Company results are quarterly unless the question asks for a yearly figure; a cumulative series
     * grows every month (every quarter for 前三季度). A figure for a single day with no cycle goes stale after half a
     * year, since such standing figures (a buyback authorization, a holding) are restated at least that often.
     */
    private static LocalDate nextReleaseDue(String question, String asked, Span span) {
        if (span == null || span.end == null) return null;
        String q = nfkc(question);
        int months;
        int delayDays;
        if ("year".equals(asked)) {
            months = 12;
            delayDays = 120;
        } else if (REPORT.matcher(q).find()) {
            months = 3;
            delayDays = 75;
        } else if (ASK_CUMULATIVE.matcher(q).find()) {
            boolean quarterly = q.contains("季度");
            months = quarterly ? 3 : 1;
            delayDays = quarterly ? 75 : 30;
        } else if ("month".equals(span.kind) || "cumulative".equals(span.kind)) {
            months = 1;
            delayDays = 30;
        } else if ("quarter".equals(span.kind)) {
            months = 3;
            delayDays = 75;
        } else if ("half-year".equals(span.kind)) {
            months = 6;
            delayDays = 90;
        } else if ("year".equals(span.kind)) {
            months = 12;
            delayDays = 120;
        } else if (span.kind == null || "day".equals(span.kind)) {
            return span.end.plusDays(183);
        } else {
            return null;
        }
        return span.end.plusMonths(months).plusDays(delayDays);
    }

    /** 公司 (company and industry figures) or 市场 (indices, prices, rates, macro statistics); null when untagged. */
    static String questionCategory(String question) {
        Matcher m = CATEGORY.matcher(question == null ? "" : question);
        return m.find() ? m.group(1) : null;
    }

    static String questionType(String question) {
        Matcher m = TYPE.matcher(question == null ? "" : question);
        return m.find() ? m.group(1) : null;
    }

    static String targetDate(String question) {
        Matcher m = TARGET.matcher(question == null ? "" : question);
        return m.find() ? m.group(1) : null;
    }

    static String family(String unit) {
        // "人民币亿元" and "亿元" are the same unit; "亿港元" is not.
        String u = nfkc(unit).toLowerCase().replace("人民币", "").replace("rmb", "").replace("cny", "").trim();
        if (u.contains("基点") || u.contains("bp")) return "bp";
        if (u.contains("%") || u.contains("百分")) return "pct";
        if (u.equals("pt") || u.equals("points") || u.endsWith("点")) return "pt";
        return u.isEmpty() ? "other" : u;
    }

    /** Within the unit's tolerance or 1%, after reading percentage points as basis points when the other is in bp. */
    static boolean agree(List<Double> a, String unitA, List<Double> b, String unitB) {
        String familyA = family(unitA);
        List<Double> converted = EvidenceCaliber.convert(b, unitB, unitA);
        if (converted == null) converted = convert(b, family(unitB), familyA);
        if (a == null || converted == null) return false;
        double tolerance = TOLERANCE.getOrDefault(familyA, 0.0);
        // A range on one side (-10.45 to -10.44) agrees with a single figure inside it.
        if (a.size() != converted.size()) {
            if (Math.min(a.size(), converted.size()) != 1 || Math.max(a.size(), converted.size()) != 2) return false;
            double single = a.size() == 1 ? a.get(0) : converted.get(0);
            List<Double> range = a.size() == 2 ? a : converted;
            double low = Math.min(range.get(0), range.get(1));
            double high = Math.max(range.get(0), range.get(1));
            double slack = Math.max(tolerance, 0.01 * Math.abs(single));
            return single >= low - slack && single <= high + slack;
        }
        for (int i = 0; i < a.size(); i++) {
            double x = a.get(i);
            double y = converted.get(i);
            if (Math.abs(x - y) > Math.max(tolerance, 0.01 * Math.max(Math.abs(x), Math.abs(y)))) return false;
        }
        return true;
    }

    private static List<Double> convert(List<Double> values, String from, String to) {
        if (values == null) return null;
        if (from.equals(to)) return values;
        List<Double> converted = new ArrayList<>();
        if ("pct".equals(from) && "bp".equals(to)) values.forEach(v -> converted.add(v * 100));
        else if ("bp".equals(from) && "pct".equals(to)) values.forEach(v -> converted.add(v / 100));
        else return null;
        return converted;
    }

    static String norm(String text) {
        return SPACES.matcher(MD_ESCAPE.matcher(nfkc(text)).replaceAll("$1")).replaceAll("");
    }

    private static String spaced(String text) {
        return SPACES.matcher(MD_ESCAPE.matcher(nfkc(text)).replaceAll("$1")).replaceAll(" ").toLowerCase();
    }

    private static String nfkc(String text) {
        return Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC);
    }

    private static String iso(String year, String month, String day) {
        try {
            return LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day)).toString();
        } catch (DateTimeException | NumberFormatException invalid) {
            return null;
        }
    }

    private static LocalDate parse(String date) {
        try {
            return date == null ? null : LocalDate.parse(date);
        } catch (DateTimeException invalid) {
            return null;
        }
    }
}
