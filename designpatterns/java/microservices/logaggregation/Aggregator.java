package microservices.logaggregation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Collects log lines from many services, parses both formats into {@link LogRecord}s, drops and
 * counts lines it cannot parse, and answers queries. Results are sorted by timestamp, then arrival
 * order, so a line that arrives late still shows up in the right place. Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class Aggregator {

    private final List<LogRecord> records = new ArrayList<>();
    private long dropped;

    /** Creates an empty aggregator. */
    public Aggregator() {
    }

    /**
     * Parses and stores one line. Never throws: one malformed line must not stop the pipeline.
     *
     * @param service the service the line came from (the shipper knows which one it tails)
     * @param line the raw line
     * @return false (and the line is counted as dropped) when it is unparseable
     */
    public synchronized boolean ingest(String service, String line) {
        Optional<LogRecord> record = LogLines.parseLine(service, line);
        if (record.isEmpty()) {
            dropped++;
            return false;
        }
        records.add(record.get());
        return true;
    }

    /**
     * Every stored record, in arrival order.
     *
     * @return a copy
     */
    public synchronized List<LogRecord> records() {
        return List.copyOf(records);
    }

    /**
     * How many lines could not be parsed.
     *
     * @return the count
     */
    public synchronized long droppedCount() {
        return dropped;
    }

    /**
     * Matching records sorted by timestamp, then arrival order.
     *
     * @param q the filters
     * @return matching records
     * @throws IllegalArgumentException when {@code fromTs > toTs}
     */
    public synchronized List<LogRecord> query(LogQuery q) {
        if (q.fromTs() != null && q.toTs() != null && q.fromTs() > q.toTs()) {
            throw new IllegalArgumentException("fromTs must not be after toTs");
        }
        List<LogRecord> hits = new ArrayList<>();
        for (LogRecord r : records) {
            if (matches(q, r)) {
                hits.add(r);
            }
        }
        // List.sort is a stable merge sort: equal timestamps keep arrival order.
        hits.sort(Comparator.comparingLong(LogRecord::timestampMs));
        return hits;
    }

    private static boolean matches(LogQuery q, LogRecord r) {
        if (q.service() != null && !q.service().equals(r.service())) {
            return false;
        }
        if (q.minLevel() != null && r.level().compareTo(q.minLevel()) < 0) {
            return false;
        }
        if (q.fromTs() != null && r.timestampMs() < q.fromTs()) {
            return false;
        }
        if (q.toTs() != null && r.timestampMs() >= q.toTs()) {
            return false;
        }
        for (Map.Entry<String, String> f : q.fields().entrySet()) {
            if (!f.getValue().equals(r.fields().get(f.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Matching records per level; every level is present, zero included.
     *
     * @param q the filters
     * @return counts in level order
     */
    public synchronized Map<LogLevel, Long> countByLevel(LogQuery q) {
        Map<LogLevel, Long> counts = new EnumMap<>(LogLevel.class);
        for (LogLevel level : LogLevel.values()) {
            counts.put(level, 0L);
        }
        for (LogRecord r : query(q)) {
            counts.merge(r.level(), 1L, Long::sum);
        }
        return counts;
    }

    /**
     * Records per level over everything.
     *
     * @return counts in level order
     */
    public Map<LogLevel, Long> countByLevel() {
        return countByLevel(LogQuery.all());
    }
}
