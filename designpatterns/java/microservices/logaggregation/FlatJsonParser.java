package microservices.logaggregation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A deliberately small JSON reader for one log line: a single object whose values are strings,
 * integers (at most 18 digits) or booleans. Anything else (null, fractions, exponents, nested
 * objects, arrays, trailing text) makes the line unparseable. The JDK has no JSON parser, and log
 * lines need no more than this.
 *
 * @author Animesh Kumar Dubey
 */
final class FlatJsonParser {

    /** A parsed value: its text and whether it was a string, an integer or a boolean. */
    record Value(String text, char kind) {
        static final char STRING = 's';
        static final char INTEGER = 'i';
        static final char BOOLEAN = 'b';
    }

    private final String s;
    private int i;

    private FlatJsonParser(String s) {
        this.s = s;
    }

    /** Parses {@code text}; duplicated keys keep the last value, like most JSON parsers. */
    static Optional<Map<String, Value>> parse(String text) {
        FlatJsonParser p = new FlatJsonParser(text);
        try {
            Map<String, Value> out = p.object();
            p.whitespace();
            return p.i == p.s.length() ? Optional.of(out) : Optional.empty();
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return Optional.empty();
        }
    }

    private void whitespace() {
        while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) {
            i++;
        }
    }

    private void expect(char c) {
        whitespace();
        if (s.charAt(i) != c) {
            throw new IllegalArgumentException("expected " + c);
        }
        i++;
    }

    private Map<String, Value> object() {
        Map<String, Value> out = new LinkedHashMap<>();
        expect('{');
        whitespace();
        if (s.charAt(i) == '}') {
            i++;
            return out;
        }
        while (true) {
            whitespace();
            String key = string();
            expect(':');
            out.put(key, value());
            whitespace();
            char c = s.charAt(i++);
            if (c == '}') {
                return out;
            }
            if (c != ',') {
                throw new IllegalArgumentException("expected , or }");
            }
        }
    }

    private Value value() {
        whitespace();
        char c = s.charAt(i);
        if (c == '"') {
            return new Value(string(), Value.STRING);
        }
        if (s.startsWith("true", i)) {
            i += 4;
            return new Value("true", Value.BOOLEAN);
        }
        if (s.startsWith("false", i)) {
            i += 5;
            return new Value("false", Value.BOOLEAN);
        }
        if (c == '-' || (c >= '0' && c <= '9')) {
            return new Value(integer(), Value.INTEGER);
        }
        throw new IllegalArgumentException("unsupported value"); // null, objects, arrays
    }

    private String integer() {
        int start = i;
        if (s.charAt(i) == '-') {
            i++;
        }
        int digitsStart = i;
        while (i < s.length() && Character.isDigit(s.charAt(i)) && s.charAt(i) < 128) {
            i++;
        }
        int digits = i - digitsStart;
        if (digits == 0 || digits > 18 || (digits > 1 && s.charAt(digitsStart) == '0')) {
            throw new IllegalArgumentException("bad integer");
        }
        if (i < s.length() && ".eE".indexOf(s.charAt(i)) >= 0) {
            throw new IllegalArgumentException("only integers are allowed");
        }
        return s.substring(start, i);
    }

    private String string() {
        if (s.charAt(i) != '"') {
            throw new IllegalArgumentException("expected string");
        }
        i++;
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                throw new IllegalArgumentException("raw control character");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char e = s.charAt(i++);
            switch (e) {
                case '"', '\\', '/' -> out.append(e);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    String hex = s.substring(i, i + 4);
                    if (!hex.matches("[0-9a-fA-F]{4}")) {
                        throw new IllegalArgumentException("bad \\u escape");
                    }
                    out.append((char) Integer.parseInt(hex, 16)); // surrogate pairs combine naturally
                    i += 4;
                }
                default -> throw new IllegalArgumentException("bad escape");
            }
        }
    }
}
