package microservices.logaggregation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Parsing and formatting of the two line formats of this lesson:
 * <ul>
 *   <li>JSON lines: {@code {"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}}</li>
 *   <li>key=value text: {@code ts=1000 level=INFO msg="order created" order_id=42}</li>
 * </ul>
 * Reserved keys are {@code ts}, {@code level} and {@code msg}; every other key becomes a field.
 * The exact grammar is in {@code designpatterns/contracts/microservices_observability.md}.
 *
 * @author Animesh Kumar Dubey
 */
public final class LogLines {

    private static final Pattern KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");
    private static final Pattern TIMESTAMP = Pattern.compile("[0-9]{1,18}");

    private LogLines() {
    }

    /**
     * Detects the format (a line that starts with an opening brace is JSON) and parses one line.
     *
     * @param service the service the line came from
     * @param line the raw line
     * @return the record, or empty when the line is unparseable
     */
    public static Optional<LogRecord> parseLine(String service, String line) {
        String trimmed = trim(line);
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        return trimmed.charAt(0) == '{' ? parseJsonLine(service, trimmed) : parseKeyValueLine(service, trimmed);
    }

    private static String trim(String line) {
        int start = 0;
        int end = line.length();
        while (start < end && " \t\r\n".indexOf(line.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && " \t\r\n".indexOf(line.charAt(end - 1)) >= 0) {
            end--;
        }
        return line.substring(start, end);
    }

    /**
     * Parses one JSON object line.
     *
     * @param service the service the line came from
     * @param line the line
     * @return the record, or empty when it breaks any rule of the contract
     */
    public static Optional<LogRecord> parseJsonLine(String service, String line) {
        Optional<Map<String, FlatJsonParser.Value>> parsed = FlatJsonParser.parse(line);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Map<String, FlatJsonParser.Value> obj = parsed.get();
        // "ts":"1000" is a string, not a timestamp; "msg":42 is not a message.
        if (!hasKind(obj, "ts", FlatJsonParser.Value.INTEGER) || !hasKind(obj, "level", FlatJsonParser.Value.STRING)
                || !hasKind(obj, "msg", FlatJsonParser.Value.STRING)) {
            return Optional.empty();
        }
        Map<String, String> values = new LinkedHashMap<>();
        obj.forEach((k, v) -> values.put(k, v.text()));
        return toRecord(service, values);
    }

    private static boolean hasKind(Map<String, FlatJsonParser.Value> obj, String key, char kind) {
        FlatJsonParser.Value v = obj.get(key);
        return v == null || v.kind() == kind; // a missing key is reported by toRecord
    }

    /**
     * Parses one {@code key=value} line.
     *
     * @param service the service the line came from
     * @param line the line
     * @return the record, or empty on any syntax error
     */
    public static Optional<LogRecord> parseKeyValueLine(String service, String line) {
        Map<String, String> values = new LinkedHashMap<>();
        int i = 0;
        int n = line.length();
        while (i < n) {
            if (line.charAt(i) == ' ') {
                i++;
                continue;
            }
            int eq = line.indexOf('=', i);
            int space = line.indexOf(' ', i);
            if (eq == -1 || (space != -1 && space < eq)) {
                return Optional.empty(); // a token without '='
            }
            String key = line.substring(i, eq);
            if (!KEY.matcher(key).matches()) {
                return Optional.empty();
            }
            i = eq + 1;
            if (i < n && line.charAt(i) == '"') {
                StringBuilder value = new StringBuilder();
                i++;
                while (true) {
                    if (i >= n) {
                        return Optional.empty(); // missing closing quote
                    }
                    char c = line.charAt(i);
                    if (c == '"') {
                        i++;
                        break;
                    }
                    if (c == '\\') {
                        if (line.startsWith("\\u", i) && i + 6 <= n
                                && line.substring(i + 2, i + 6).matches("[0-9a-fA-F]{4}")) {
                            char decoded = (char) Integer.parseInt(line.substring(i + 2, i + 6), 16);
                            if (Character.isSurrogate(decoded)) {
                                return Optional.empty(); // half of a pair is not a character
                            }
                            value.append(decoded);
                            i += 6;
                            continue;
                        }
                        if (i + 1 >= n || "\"\\nr".indexOf(line.charAt(i + 1)) < 0) {
                            return Optional.empty();
                        }
                        value.append(switch (line.charAt(i + 1)) {
                            case 'n' -> '\n';
                            case 'r' -> '\r';
                            default -> line.charAt(i + 1);
                        });
                        i += 2;
                        continue;
                    }
                    value.append(c);
                    i++;
                }
                if (i < n && line.charAt(i) != ' ') {
                    return Optional.empty(); // msg="a"b is ambiguous: refuse it
                }
                values.put(key, value.toString());
            } else {
                int end = line.indexOf(' ', i);
                end = end == -1 ? n : end;
                String value = line.substring(i, end);
                if (value.indexOf('"') >= 0) {
                    return Optional.empty();
                }
                values.put(key, value);
                i = end;
            }
        }
        return toRecord(service, values);
    }

    private static Optional<LogRecord> toRecord(String service, Map<String, String> values) {
        String ts = values.remove("ts");
        String level = values.remove("level");
        String msg = values.remove("msg");
        if (ts == null || level == null || msg == null || !TIMESTAMP.matcher(ts).matches()) {
            return Optional.empty();
        }
        LogLevel parsedLevel;
        try {
            parsedLevel = LogLevel.parse(level);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.of(new LogRecord(Long.parseLong(ts), service, parsedLevel, msg, values));
    }

    /**
     * Formats {@code ts}, {@code level}, {@code msg}, then the fields sorted by key, as one compact
     * JSON object with string field values.
     *
     * @param ts milliseconds
     * @param level severity
     * @param message the message
     * @param fields extra fields
     * @return the line
     */
    public static String formatJsonLine(long ts, LogLevel level, String message, Map<String, String> fields) {
        StringBuilder out = new StringBuilder("{\"ts\":").append(ts)
                .append(",\"level\":").append(jsonString(level.name()))
                .append(",\"msg\":").append(jsonString(message));
        new TreeMap<>(fields).forEach((k, v) -> out.append(',').append(jsonString(k)).append(':').append(jsonString(v)));
        return out.append('}').toString();
    }

    /**
     * Formats {@code ts=.. level=.. msg=..} then the fields sorted by key, quoting values only where
     * a bare value would be misread.
     *
     * @param ts milliseconds
     * @param level severity
     * @param message the message
     * @param fields extra fields
     * @return the line
     */
    public static String formatKeyValueLine(long ts, LogLevel level, String message, Map<String, String> fields) {
        StringBuilder out = new StringBuilder("ts=").append(ts)
                .append(" level=").append(level.name())
                .append(" msg=").append(kvValue(message));
        new TreeMap<>(fields).forEach((k, v) -> out.append(' ').append(k).append('=').append(kvValue(v)));
        return out.toString();
    }

    static String jsonString(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (isControl(c)) {
                        out.append("\\u%04x".formatted((int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    static String kvValue(String text) {
        boolean needsQuotes = text.isEmpty();
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            needsQuotes |= " \"=\\".indexOf(c) >= 0 || isControl(c);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append(c);
                default -> out.append(isControl(c) ? "\\u%04x".formatted((int) c) : String.valueOf(c));
            }
        }
        return needsQuotes ? out.append('"').toString() : text;
    }

    // Characters that end a line, or steer a terminal (ESC), for some reader of the log.
    private static boolean isControl(char c) {
        return Character.isISOControl(c) || c == 0x2028 || c == 0x2029; // the last two: line and paragraph separator
    }
}
