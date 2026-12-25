package io.github.wadiobao.sqloptz.jdbc.explain;

import io.github.wadiobao.sqloptz.api.explain.PlanNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lightweight, dependency-free parser for PostgreSQL {@code EXPLAIN (FORMAT JSON)} output.
 *
 * <p>Extracts the root {@code Plan} object and recursively builds a {@link PlanNode} tree from
 * nested {@code Plans} arrays.
 *
 * @since 0.1.0
 */
public final class ExplainPlanJsonParser {

    private ExplainPlanJsonParser() {
    }

    /**
     * Parses PostgreSQL {@code EXPLAIN (FORMAT JSON)} text into a {@link PlanNode} tree.
     *
     * @param json JSON string returned by PostgreSQL; may be {@code null}
     * @return the root {@link PlanNode}, or {@link Optional#empty()} if invalid or missing
     */
    @SuppressWarnings("unchecked")
    public static Optional<PlanNode> parse(String json) {
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            Object root = new MiniJsonReader(json).parseValue();
            Map<String, Object> planMap = null;
            if (root instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> first) {
                Object p = first.get("Plan");
                if (p instanceof Map<?, ?>) {
                    planMap = (Map<String, Object>) p;
                }
            } else if (root instanceof Map<?, ?> map && map.get("Plan") instanceof Map<?, ?> p) {
                planMap = (Map<String, Object>) p;
            }
            if (planMap == null) {
                return Optional.empty();
            }
            return Optional.of(toPlanNode(planMap));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    private static PlanNode toPlanNode(Map<String, Object> map) {
        String nodeType = map.get("Node Type") instanceof String s ? s : "Unknown";
        String relationName = map.get("Relation Name") instanceof String s ? s : null;
        double planRows = map.get("Plan Rows") instanceof Number n ? n.doubleValue() : 0.0;
        double totalCost = map.get("Total Cost") instanceof Number n ? n.doubleValue() : 0.0;

        List<PlanNode> children = new ArrayList<>();
        if (map.get("Plans") instanceof List<?> plans) {
            for (Object item : plans) {
                if (item instanceof Map<?, ?> childMap) {
                    children.add(toPlanNode((Map<String, Object>) childMap));
                }
            }
        }
        return new PlanNode(nodeType, relationName, planRows, totalCost, children);
    }

    /** Minimal RFC 8259 recursive-descent JSON reader with nesting depth protection. */
    private static final class MiniJsonReader {

        private static final int MAX_DEPTH = 100;

        private final String src;
        private int pos;
        private int depth;

        MiniJsonReader(String src) {
            this.src = src;
        }

        Object parseValue() {
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting exceeds max depth " + MAX_DEPTH);
            }
            try {
                expect('{');
                Map<String, Object> map = new LinkedHashMap<>();
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                while (true) {
                    skipWhitespace();
                    String key = parseString();
                    skipWhitespace();
                    expect(':');
                    Object val = parseValue();
                    map.put(key, val);
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                    } else if (peek('}')) {
                        pos++;
                        return map;
                    } else {
                        throw new IllegalArgumentException("expected ',' or '}' at " + pos);
                    }
                }
            } finally {
                depth--;
            }
        }

        private List<Object> parseArray() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting exceeds max depth " + MAX_DEPTH);
            }
            try {
                expect('[');
                List<Object> list = new ArrayList<>();
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                while (true) {
                    list.add(parseValue());
                    skipWhitespace();
                    if (peek(',')) {
                        pos++;
                    } else if (peek(']')) {
                        pos++;
                        return list;
                    } else {
                        throw new IllegalArgumentException("expected ',' or ']' at " + pos);
                    }
                }
            } finally {
                depth--;
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            String hex = src.substring(pos, pos + 4);
                            sb.append((char) Integer.parseInt(hex, 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("invalid escape: \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("invalid boolean at " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("invalid null at " + pos);
        }

        private Number parseNumber() {
            int start = pos;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            String token = src.substring(start, pos);
            if (token.isEmpty()) {
                throw new IllegalArgumentException("expected number at " + start);
            }
            return Double.parseDouble(token);
        }

        private void skipWhitespace() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (!peek(expected)) {
                throw new IllegalArgumentException("expected '" + expected + "' at " + pos);
            }
            pos++;
        }
    }
}
