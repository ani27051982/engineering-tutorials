package microservices.logaggregation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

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

    /**
     * Runnable demo of the Log Aggregation lesson on a fake clock: two services log in different
     * formats (JSON and key=value), the aggregator parses both into one record shape, counts lines
     * it cannot parse instead of failing, and answers queries by service, level, time range and
     * field. An unknown level name is rejected.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.logaggregation.Aggregator}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Log Aggregation: Aggregator ==");
        long[] now = {1000};
        Aggregator logs = new Aggregator();
        ServiceLogger orders = new ServiceLogger("orders", ServiceLogger.Format.JSON, () -> now[0], logs::ingest);
        ServiceLogger payments = new ServiceLogger("payments", ServiceLogger.Format.KV, () -> now[0], logs::ingest);
        System.out.println("orders (JSON) -> " + orders.log(LogLevel.INFO, "order created", Map.of("order_id", "42")));
        now[0] = 1010;
        System.out.println("payments (KV) -> " + payments.log(LogLevel.ERROR, "card declined", Map.of("order_id", "42")));
        now[0] = 1020;
        orders.log(LogLevel.WARN, "retrying payment", Map.of("order_id", "42"));
        orders.log(LogLevel.INFO, "order created", Map.of("order_id", "43"));
        // A malformed line is counted, not fatal: one bad logger must not stop the pipeline.
        System.out.println("ingest(payments, \"not a log line\") -> " + logs.ingest("payments", "not a log line")
                + ", droppedCount " + logs.droppedCount());
        System.out.println("records() -> " + logs.records().size() + " parsed records");
        for (LogRecord r : logs.query(LogQuery.all().withField("order_id", "42"))) {
            System.out.println("  order_id=42: " + r.timestampMs() + " " + r.service() + " " + r.level() + " " + r.message());
        }
        System.out.println("query(minLevel WARN) -> " + logs.query(LogQuery.all().withMinLevel(LogLevel.WARN)).size() + " records");
        System.out.println("query(service orders, time 1000..1010) -> "
                + logs.query(LogQuery.all().withService("orders").withTimeRange(1000L, 1010L)).size() + " record");
        System.out.println("countByLevel() -> " + new TreeMap<>(logs.countByLevel()));
        try {
            LogQuery.all().withMinLevel("LOUD");
        } catch (IllegalArgumentException e) {
            System.out.println("withMinLevel(\"LOUD\") -> error: " + e.getMessage());
        }
    }
}
