package com.aimeeting.room.service.batchsearch;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The arithmetic a router may write over its own input names: numbers, names, + - * /, ** or ^ for powers, and
 * parentheses. Nothing else is accepted, so a reply can never make the program do more than arithmetic.
 */
public final class PlanFormula {

    private interface Node {
        double eval(Map<String, Double> values);
    }

    private final Node root;

    private PlanFormula(Node root) {
        this.root = root;
    }

    public static PlanFormula parse(String text, Set<String> names) {
        if (text == null || text.isBlank()) throw new PlanException("算式为空");
        Parser parser = new Parser(tokens(text), names);
        Node root = parser.expr();
        if (parser.pos < parser.tokens.size()) {
            throw new PlanException("算式在“" + parser.tokens.get(parser.pos) + "”处无法解析：" + text);
        }
        return new PlanFormula(root);
    }

    public double evaluate(Map<String, Double> values) {
        double result = root.eval(values);
        if (Double.isNaN(result) || Double.isInfinite(result)) throw new PlanException("算式结果不是有限数");
        return result;
    }

    private static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (Character.isDigit(c) || c == '.') {
                int j = i;
                while (j < text.length() && (Character.isDigit(text.charAt(j)) || text.charAt(j) == '.')) j++;
                out.add(text.substring(i, j));
                i = j;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < text.length() && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '_')) j++;
                out.add(text.substring(i, j));
                i = j;
            } else if (text.startsWith("**", i)) {
                out.add("**");
                i += 2;
            } else if ("+-*/^()".indexOf(c) >= 0) {
                out.add(String.valueOf(c));
                i++;
            } else {
                throw new PlanException("算式里有不认识的字符“" + c + "”：" + text);
            }
        }
        return out;
    }

    private static final class Parser {
        final List<String> tokens;
        final Set<String> names;
        int pos;

        Parser(List<String> tokens, Set<String> names) {
            this.tokens = tokens;
            this.names = names;
        }

        String peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        String next() {
            if (pos >= tokens.size()) throw new PlanException("算式不完整");
            return tokens.get(pos++);
        }

        Node expr() {
            Node left = term();
            while ("+".equals(peek()) || "-".equals(peek())) {
                boolean plus = "+".equals(next());
                Node l = left, r = term();
                left = plus ? v -> l.eval(v) + r.eval(v) : v -> l.eval(v) - r.eval(v);
            }
            return left;
        }

        Node term() {
            Node left = unary();
            while ("*".equals(peek()) || "/".equals(peek())) {
                boolean times = "*".equals(next());
                Node l = left, r = unary();
                left = times ? v -> l.eval(v) * r.eval(v) : v -> {
                    double d = r.eval(v);
                    if (d == 0) throw new PlanException("算式里除数为 0");
                    return l.eval(v) / d;
                };
            }
            return left;
        }

        Node unary() {
            if ("-".equals(peek())) {
                next();
                Node inner = unary();
                return v -> -inner.eval(v);
            }
            if ("+".equals(peek())) {
                next();
                return unary();
            }
            return power();
        }

        Node power() {
            Node base = primary();
            if ("**".equals(peek()) || "^".equals(peek())) {
                next();
                Node exponent = unary();
                return v -> Math.pow(base.eval(v), exponent.eval(v));
            }
            return base;
        }

        Node primary() {
            String t = next();
            if ("(".equals(t)) {
                Node inner = expr();
                if (!")".equals(next())) throw new PlanException("算式括号不配对");
                return inner;
            }
            char c = t.charAt(0);
            if (Character.isDigit(c) || c == '.') {
                double value;
                try {
                    value = Double.parseDouble(t);
                } catch (NumberFormatException e) {
                    throw new PlanException("算式里的数字写错了：" + t);
                }
                return v -> value;
            }
            if (Character.isLetter(c) || c == '_') {
                if (!names.contains(t)) throw new PlanException("算式用到了不存在的输入“" + t + "”");
                return v -> {
                    Double value = v.get(t);
                    if (value == null) throw new PlanException("缺少输入“" + t + "”的值");
                    return value;
                };
            }
            throw new PlanException("算式在“" + t + "”处无法解析");
        }
    }
}
