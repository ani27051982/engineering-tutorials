package com.tutorials.controlplane.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The little JSON that this service needs, so that it has no runtime dependency: {@link #write}
 * for maps, lists, texts, numbers and booleans, and {@link #parseFlat} for one flat object. Use a
 * real library in production.
 *
 * @author Animesh Kumar Dubey
 */
public final class Json {

    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    /**
     * An ordered map from name, value, name, value and so on.
     *
     * @param pairs names and values
     * @return the map
     */
    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return m;
    }

    /**
     * Writes a value as compact JSON.
     *
     * @param value a map, list, number, boolean, null, or anything else as its text
     * @return the JSON
     */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object value, StringBuilder out) {
        switch (value) {
            case Map<?, ?> map -> {
                out.append('{');
                String comma = "";
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    out.append(comma);
                    quote(String.valueOf(e.getKey()), out);
                    out.append(':');
                    write(e.getValue(), out);
                    comma = ",";
                }
                out.append('}');
            }
            case List<?> list -> {
                out.append('[');
                String comma = "";
                for (Object item : list) {
                    out.append(comma);
                    write(item, out);
                    comma = ",";
                }
                out.append(']');
            }
            case null -> out.append("null");
            case Number n -> out.append(n);
            case Boolean b -> out.append(b);
            default -> quote(value.toString(), out);
        }
    }

    private static void quote(String s, StringBuilder out) {
        out.append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"', '\\' -> out.append('\\').append(c);
                default -> {
                    if (c < ' ') {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /**
     * Reads one flat JSON object. Values are texts, whole numbers and booleans; nested values,
     * fractions, null and repeated names are refused, because no request of this service has them.
     *
     * @param text for example {@code {"name":"acme","perSecond":50}}
     * @return the fields in order; whole numbers are {@code Long}
     * @throws IllegalArgumentException if it is anything else
     */
    public static Map<String, Object> parseFlat(String text) {
        Json in = new Json(text);
        Map<String, Object> out = new LinkedHashMap<>();
        in.expect('{');
        if (!in.next('}')) {
            do {
                String name = in.string();
                in.expect(':');
                if (out.put(name, in.value()) != null) {
                    throw new IllegalArgumentException("the field " + name + " is there twice");
                }
            } while (in.next(','));
            in.expect('}');
        }
        in.space();
        if (in.at != text.length()) {
            throw in.wrong();
        }
        return out;
    }

    private IllegalArgumentException wrong() {
        return new IllegalArgumentException("not a flat JSON object: position " + at);
    }

    private void space() {
        while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) {
            at++;
        }
    }

    private boolean next(char c) {
        space();
        if (at < text.length() && text.charAt(at) == c) {
            at++;
            return true;
        }
        return false;
    }

    private void expect(char c) {
        if (!next(c)) {
            throw wrong();
        }
    }

    private char read() {
        if (at >= text.length()) {
            throw wrong();
        }
        return text.charAt(at++);
    }

    private Object value() {
        space();
        if (text.startsWith("true", at)) {
            at += 4;
            return true;
        }
        if (text.startsWith("false", at)) {
            at += 5;
            return false;
        }
        int start = at;
        while (at < text.length() && at - start < 19 && "-0123456789".indexOf(text.charAt(at)) >= 0) {
            at++;
        }
        // NumberFormatException is an IllegalArgumentException, which is what we promise.
        return at > start ? (Object) Long.valueOf(text.substring(start, at)) : string();
    }

    private String string() {
        expect('"');
        StringBuilder out = new StringBuilder();
        for (char c = read(); c != '"'; c = read()) {
            if (c < ' ') {
                throw wrong();
            }
            out.append(c == '\\' ? escaped() : c);
        }
        return out.toString();
    }

    private char escaped() {
        char c = read();
        int simple = "\"\\/bfnrt".indexOf(c);
        if (simple >= 0) {
            return "\"\\/\b\f\n\r\t".charAt(simple);
        }
        if (c != 'u' || at + 4 > text.length()) {
            throw wrong();
        }
        at += 4;
        return (char) Integer.parseInt(text.substring(at - 4, at), 16);
    }
}
