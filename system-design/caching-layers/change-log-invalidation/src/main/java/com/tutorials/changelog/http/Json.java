package com.tutorials.changelog.http;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The little JSON this service needs, so that it has no runtime dependency. {@link #write} turns
 * maps, lists, strings, numbers, booleans and null into text. {@link #parseFlat} reads one flat
 * object whose values are strings, whole numbers, booleans or null; nothing else is accepted as
 * a request body. Use a real library in production.
 *
 * @author Animesh Kumar Dubey
 */
public final class Json {

    private static final String STRING = "\"((?:[^\"\\\\\\x00-\\x1f]|\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}))*+)\"";
    private static final Pattern FIELD = Pattern.compile(
            "\\s*" + STRING + "\\s*:\\s*(?:" + STRING + "|(-?\\d{1,18})|(true|false)|null)\\s*(,|\\z)");

    private Json() {
    }

    /**
     * Reads a flat JSON object.
     *
     * @param text for example {@code {"value":"red","afterSteps":3}}
     * @return fields in order; whole numbers are {@code Long}
     * @throws IllegalArgumentException if it is anything else
     */
    public static Map<String, Object> parseFlat(String text) {
        String body = text.strip();
        if (body.length() < 2 || body.charAt(0) != '{' || body.charAt(body.length() - 1) != '}') {
            throw new IllegalArgumentException("expected a JSON object");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        String fields = body.substring(1, body.length() - 1);
        if (fields.isBlank()) {
            return out;
        }
        Matcher m = FIELD.matcher(fields);
        String separator = ",";
        while (separator.equals(",")) {
            if (!m.lookingAt()) {
                throw new IllegalArgumentException("bad or unsupported JSON field");
            }
            Object value = null;
            if (m.group(2) != null) {
                value = unescape(m.group(2));
            } else if (m.group(3) != null) {
                value = Long.valueOf(m.group(3));
            } else if (m.group(4) != null) {
                value = Boolean.valueOf(m.group(4));
            }
            out.put(unescape(m.group(1)), value);
            separator = m.group(5);
            m.region(m.end(), fields.length());
        }
        return out;
    }

    private static String unescape(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char escaped = s.charAt(++i);
            switch (escaped) {
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> out.append(escaped);
            }
        }
        return out.toString();
    }

    /**
     * Writes a value as compact JSON.
     *
     * @param value a map, list, number, boolean, null, or anything else as its string form
     * @return the text
     */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object value, StringBuilder out) {
        switch (value) {
            case null -> out.append("null");
            case Map<?, ?> map -> {
                String separator = "{";
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    out.append(separator);
                    quote(String.valueOf(e.getKey()), out);
                    out.append(':');
                    write(e.getValue(), out);
                    separator = ",";
                }
                out.append(map.isEmpty() ? "{}" : "}");
            }
            case List<?> list -> {
                String separator = "[";
                for (Object item : list) {
                    out.append(separator);
                    write(item, out);
                    separator = ",";
                }
                out.append(list.isEmpty() ? "[]" : "]");
            }
            case Number n -> out.append(n);
            case Boolean b -> out.append(b);
            default -> quote(value.toString(), out);
        }
    }

    private static void quote(String s, StringBuilder out) {
        out.append('"');
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }
}
