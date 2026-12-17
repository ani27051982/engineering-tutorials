package microservices.logaggregation;

import java.util.Map;
import java.util.TreeMap;

/**
 * Filters combined with AND; a {@code null} part means "do not filter on this". {@code fromTs} is
 * inclusive and {@code toTs} exclusive, so adjacent windows never count a line twice. Build one with
 * {@link #all()} and the {@code with...} methods.
 *
 * @param service exact service name, or null
 * @param minLevel lowest level to include, or null
 * @param fromTs inclusive lower bound, or null
 * @param toTs exclusive upper bound, or null
 * @param fields fields that must all be equal (copied)
 *
 * @author Animesh Kumar Dubey
 */
public record LogQuery(String service, LogLevel minLevel, Long fromTs, Long toTs, Map<String, String> fields) {

    /**
     * Copies the field filter.
     *
     * @param service exact service name, or null
     * @param minLevel lowest level to include, or null
     * @param fromTs inclusive lower bound, or null
     * @param toTs exclusive upper bound, or null
     * @param fields fields that must all be equal
     */
    public LogQuery {
        fields = Map.copyOf(fields);
    }

    /**
     * A query that matches everything.
     *
     * @return the query
     */
    public static LogQuery all() {
        return new LogQuery(null, null, null, null, Map.of());
    }

    /**
     * Restricts to one service.
     *
     * @param name service name
     * @return a new query
     */
    public LogQuery withService(String name) {
        return new LogQuery(name, minLevel, fromTs, toTs, fields);
    }

    /**
     * Restricts to a minimum level.
     *
     * @param level the level
     * @return a new query
     */
    public LogQuery withMinLevel(LogLevel level) {
        return new LogQuery(service, level, fromTs, toTs, fields);
    }

    /**
     * Restricts to a minimum level given by name.
     *
     * @param level e.g. {@code "warn"}
     * @return a new query
     * @throws IllegalArgumentException for an unknown level
     */
    public LogQuery withMinLevel(String level) {
        return withMinLevel(LogLevel.parse(level));
    }

    /**
     * Restricts to {@code from <= ts < to}; either bound may be null.
     *
     * @param from inclusive lower bound
     * @param to exclusive upper bound
     * @return a new query
     */
    public LogQuery withTimeRange(Long from, Long to) {
        return new LogQuery(service, minLevel, from, to, fields);
    }

    /**
     * Adds one field that must be equal.
     *
     * @param key field name
     * @param value expected value
     * @return a new query
     */
    public LogQuery withField(String key, String value) {
        Map<String, String> copy = new TreeMap<>(fields);
        copy.put(key, value);
        return new LogQuery(service, minLevel, fromTs, toTs, copy);
    }
}
