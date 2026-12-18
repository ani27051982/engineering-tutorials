package com.tutorials.degradation.http;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Just enough JSON for the HTTP layer, so production code needs no library.
 *
 * <p>{@link #parse} reads any JSON value: objects become {@code LinkedHashMap}s (field
 * order kept), arrays {@code List}s, whole numbers {@code Long}, numbers with a fraction
 * or exponent {@code Double}, plus {@code String}, {@code Boolean} and {@code null}.
 * Keeping whole numbers as {@code Long} lets handlers refuse {@code 1.5} where only a
 * count or an amount in minor units makes sense. {@link #write} serialises maps, lists,
 * strings, numbers, booleans and null. Real services should use Jackson or similar; the
 * tests do.
 *
 * @author Animesh Kumar Dubey
 */
public final class Json {

    private Json() {
    }

    /**
     * Parses one JSON value.
     *
     * @param text JSON text
     * @return the value tree (see the class comment for the Java types)
     * @throws IllegalArgumentException if the text is not valid JSON
     */
    public static Object parse(String text) {
        Parser p = new Parser(text);
        Object result = p.value();
        p.skipWhitespace();
        if (!p.atEnd()) {
            throw new IllegalArgumentException("trailing characters at " + p.pos);
        }
        return result;
    }

    /**
     * Parses a JSON object; an empty or blank body counts as {@code {}}.
     *
     * @param text for example {@code {"amount":10000,"currency":"USD"}}
     * @return field name to value
     * @throws IllegalArgumentException if the text is not a JSON object
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        if (text == null || text.isBlank()) {
            return new LinkedHashMap<>();
        }
        if (parse(text) instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        throw new IllegalArgumentException("expected a JSON object");
    }

    /**
     * Serialises a value tree to compact JSON. Map keys keep their iteration order.
     *
     * @param value a Map, List, CharSequence, Number, Boolean or null
     * @return JSON text
     */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    /**
     * Entries in a stable order: insertion order for ordered maps, otherwise sorted by key.
     * {@code Map.of} iterates in an order that changes from one JVM run to the next, and the
     * output (golden files, logs, responses) must not.
     *
     * @param map any map
     * @return its entries in a deterministic order
     */
    static Iterable<? extends Map.Entry<?, ?>> entries(Map<?, ?> map) {
        if (map instanceof java.util.LinkedHashMap<?, ?> || map instanceof java.util.SortedMap<?, ?>
                || map instanceof java.util.EnumMap<?, ?>) {
            return map.entrySet();
        }
        java.util.List<Map.Entry<?, ?>> sorted = new java.util.ArrayList<>(map.entrySet());
        sorted.sort(java.util.Comparator.comparing(e -> String.valueOf(e.getKey())));
        return sorted;
    }

    private static void write(Object value, StringBuilder out) {
        switch (value) {
            case null -> out.append("null");
            case Map<?, ?> map -> {
                out.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> e : entries(map)) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    writeString(String.valueOf(e.getKey()), out);
                    out.append(':');
                    write(e.getValue(), out);
                }
                out.append('}');
            }
            case List<?> list -> {
                out.append('[');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(list.get(i), out);
                }
                out.append(']');
            }
            case Number n -> out.append(n);
            case Boolean b -> out.append(b);
            default -> writeString(value.toString(), out);
        }
    }

    private static void writeString(String s, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /** Recursive-descent parser. */
    private static final class Parser {
        private final String s;
        private int pos;
        private int depth;

        Parser(String s) {
            this.s = s == null ? "" : s;
        }

        boolean atEnd() {
            return pos >= s.length();
        }

        void skipWhitespace() {
            while (!atEnd() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        void expect(char c) {
            skipWhitespace();
            if (atEnd() || s.charAt(pos) != c) {
                throw new IllegalArgumentException("expected '" + c + "' at " + pos);
            }
            pos++;
        }

        boolean consume(char c) {
            skipWhitespace();
            if (!atEnd() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        Object value() {
            skipWhitespace();
            if (atEnd()) {
                throw new IllegalArgumentException("unexpected end");
            }
            // A hostile body of "[[[[..." must not overflow the stack of a request thread.
            if (depth > 64) {
                throw new IllegalArgumentException("nested too deeply");
            }
            char c = s.charAt(pos);
            if (c == '{') {
                return object();
            }
            if (c == '[') {
                return array();
            }
            if (c == '"') {
                return string();
            }
            for (String literal : new String[] {"true", "false", "null"}) {
                if (s.startsWith(literal, pos)) {
                    pos += literal.length();
                    return literal.equals("null") ? null : Boolean.valueOf(literal);
                }
            }
            return number();
        }

        Map<String, Object> object() {
            depth++;
            Map<String, Object> result = new LinkedHashMap<>();
            expect('{');
            if (consume('}')) {
                depth--;
                return result;
            }
            do {
                skipWhitespace();
                String key = string();
                expect(':');
                result.put(key, value());
            } while (consume(','));
            expect('}');
            depth--;
            return result;
        }

        List<Object> array() {
            depth++;
            List<Object> result = new ArrayList<>();
            expect('[');
            if (consume(']')) {
                depth--;
                return result;
            }
            do {
                result.add(value());
            } while (consume(','));
            expect(']');
            depth--;
            return result;
        }

        Object number() {
            int start = pos;
            if (!atEnd() && s.charAt(pos) == '-') {
                pos++;
            }
            int digits = pos;
            while (!atEnd() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            if (digits == pos) {
                throw new IllegalArgumentException("unsupported value at " + start);
            }
            boolean fraction = false;
            if (!atEnd() && s.charAt(pos) == '.') {
                fraction = true;
                pos++;
                while (!atEnd() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (!atEnd() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                fraction = true;
                pos++;
                if (!atEnd() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                while (!atEnd() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            String text = s.substring(start, pos);
            try {
                return fraction ? (Object) Double.parseDouble(text) : (Object) Long.parseLong(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad number " + text);
            }
        }

        String string() {
            if (atEnd() || s.charAt(pos) != '"') {
                throw new IllegalArgumentException("expected string at " + pos);
            }
            pos++;
            StringBuilder out = new StringBuilder();
            while (!atEnd()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (atEnd()) {
                        break;
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'u' -> {
                            if (pos + 4 > s.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            try {
                                out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            } catch (NumberFormatException e) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape \\" + esc);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }
    }

    /**
     * Serialises a value tree as indented JSON, for printing.
     *
     * @param value a Map, List, CharSequence, Number, Boolean or null
     * @return JSON text, two spaces per level
     */
    public static String pretty(Object value) {
        StringBuilder out = new StringBuilder();
        pretty(value, out, "");
        return out.toString();
    }

    private static void pretty(Object value, StringBuilder out, String indent) {
        String inner = indent + "  ";
        if (value instanceof Map<?, ?> map && !map.isEmpty()) {
            out.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : entries(map)) {
                out.append(inner).append(write(String.valueOf(e.getKey()))).append(": ");
                pretty(e.getValue(), out, inner);
                out.append(++i < map.size() ? ",\n" : "\n");
            }
            out.append(indent).append('}');
        } else if (value instanceof List<?> list && !list.isEmpty()) {
            out.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                out.append(inner);
                pretty(list.get(i), out, inner);
                out.append(i + 1 < list.size() ? ",\n" : "\n");
            }
            out.append(indent).append(']');
        } else {
            out.append(write(value));
        }
    }
}
