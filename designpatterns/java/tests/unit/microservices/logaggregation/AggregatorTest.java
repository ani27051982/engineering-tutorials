package unit.microservices.logaggregation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import microservices.logaggregation.Aggregator;
import microservices.logaggregation.LogLevel;
import microservices.logaggregation.LogLines;
import microservices.logaggregation.LogQuery;
import microservices.logaggregation.LogRecord;
import microservices.logaggregation.ServiceLogger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for Aggregator.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AggregatorTest {

    @Test
    void jsonLineBecomesARecordWithStringFields() {
        assertEquals(Optional.of(new LogRecord(1000, "orders", LogLevel.INFO, "created",
                        Map.of("order_id", "42", "vip", "false"))),
                LogLines.parseLine("orders", "{\"ts\":1000,\"level\":\"info\",\"msg\":\"created\",\"order_id\":42,\"vip\":false}"));
    }

    @Test
    void keyValueLineBecomesTheSameShape() {
        assertEquals(Optional.of(new LogRecord(1000, "payments", LogLevel.INFO, "created",
                        Map.of("order_id", "42", "vip", "false"))),
                LogLines.parseLine("payments", "ts=1000 level=INFO msg=created order_id=42 vip=false"));
    }

    @Test
    void keyValueQuotingAndEscapes() {
        LogRecord r = LogLines.parseKeyValueLine("s",
                "ts=1 level=WARN msg=\"a \\\"b\\\" c\\\\d\\ne\" empty=\"\" bare=x=y").orElseThrow();
        assertEquals("a \"b\" c\\d\ne", r.message());
        assertEquals(Map.of("empty", "", "bare", "x=y"), r.fields());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "ts=1 level=INFO", "level=INFO msg=x", "ts=1 level=TRACE msg=x",
        "ts=1x level=INFO msg=x", "ts=1 level=INFO msg=x stray", "ts=1 level=INFO msg=\"open",
        "ts=1 level=INFO msg=\"a\"b", "ts=1 level=INFO msg=\"bad \\t escape\"", "ts=1 level=INFO msg=x 9key=v",
        "ts=1 level=INFO msg=a\"b", "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"x\",\"f\":1.5}",
        "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"x\",\"f\":[1]}", "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"x\",\"f\":null}",
        "{\"ts\":1,\"level\":\"INFO\",\"msg\":42}", "{\"ts\":-1,\"level\":\"INFO\",\"msg\":\"x\"}",
        "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"x\"} trailing", "{\"ts\":NaN,\"level\":\"INFO\",\"msg\":\"x\"}",
        "{\"ts\":1,\"level\":\"INFO\",\"msg\":\"x\",\"n\":1234567890123456789}", "{\"ts\":01,\"level\":\"INFO\",\"msg\":\"x\"}"})
    void unparseableLinesAreEmpty(String line) {
        assertEquals(Optional.empty(), LogLines.parseLine("s", line));
    }

    @Test
    void jsonParserAcceptsWhitespaceAndEighteenDigitIntegers() {
        LogRecord r = LogLines.parseJsonLine("s",
                "{ \"ts\" : 5 , \"level\" : \"ERROR\" , \"msg\" : \"x\" , \"n\" : -123456789012345678 }").orElseThrow();
        assertEquals(Map.of("n", "-123456789012345678"), r.fields());
    }

    @Test
    void formattersRoundTrip() {
        Map<String, String> fields = Map.of("z", "last", "a", "with space", "q", "say \"hi\"", "e", "");
        LogRecord expected = new LogRecord(7, "s", LogLevel.WARN, "multi\nline", fields);
        assertEquals(Optional.of(expected), LogLines.parseLine("s",
                LogLines.formatJsonLine(7, LogLevel.WARN, "multi\nline", fields)));
        assertEquals(Optional.of(expected), LogLines.parseLine("s",
                LogLines.formatKeyValueLine(7, LogLevel.WARN, "multi\nline", fields)));
        assertEquals("ts=1 level=INFO msg=ok a=1 b=2",
                LogLines.formatKeyValueLine(1, LogLevel.INFO, "ok", new TreeMap<>(Map.of("b", "2", "a", "1"))));
        assertEquals("{\"ts\":1,\"level\":\"INFO\",\"msg\":\"ok\"}", LogLines.formatJsonLine(1, LogLevel.INFO, "ok", Map.of()));
    }

    @Test
    void serviceLoggerWritesThroughTheSink() {
        List<String> lines = new ArrayList<>();
        ServiceLogger logger = new ServiceLogger("orders", ServiceLogger.Format.JSON, () -> 50,
                (s, line) -> lines.add(s + "|" + line));
        logger.log(LogLevel.INFO, "created", Map.of("order_id", "1"));
        assertEquals(List.of("orders|{\"ts\":50,\"level\":\"INFO\",\"msg\":\"created\",\"order_id\":\"1\"}"), lines);
    }

    private static Aggregator build() {
        Aggregator agg = new Aggregator();
        agg.ingest("orders", "{\"ts\":300,\"level\":\"INFO\",\"msg\":\"c\",\"cid\":\"1\"}");
        agg.ingest("payments", "ts=100 level=ERROR msg=a cid=1");
        agg.ingest("orders", "ts=200 level=DEBUG msg=b cid=2");
        agg.ingest("gateway", "ts=200 level=WARN msg=b2 cid=1");
        return agg;
    }

    private static List<String> messages(List<LogRecord> records) {
        return records.stream().map(LogRecord::message).toList();
    }

    @Test
    void ingestCountsDroppedLinesAndKeepsArrivalOrder() {
        Aggregator agg = build();
        assertFalse(agg.ingest("orders", "nonsense"));
        assertTrue(agg.ingest("orders", "ts=1 level=INFO msg=ok"));
        assertEquals(1, agg.droppedCount());
        assertEquals(List.of("c", "a", "b", "b2", "ok"), messages(agg.records()));
    }

    @Test
    void querySortsByTimeThenArrivalAndCombinesFilters() {
        Aggregator agg = build();
        assertEquals(List.of("a", "b", "b2", "c"), messages(agg.query(LogQuery.all())));
        assertEquals(List.of("b", "c"), messages(agg.query(LogQuery.all().withService("orders"))));
        assertEquals(List.of("a", "b2"), messages(agg.query(LogQuery.all().withMinLevel("warn"))));
        assertEquals(List.of("b", "b2"), messages(agg.query(LogQuery.all().withTimeRange(200L, 300L))));
        assertEquals(List.of("a", "b2", "c"),
                messages(agg.query(LogQuery.all().withField("cid", "1").withMinLevel(LogLevel.INFO))));
        assertEquals(List.of(), agg.query(LogQuery.all().withField("cid", "9")));
    }

    @Test
    void invalidQueriesThrow() {
        assertThrows(IllegalArgumentException.class, () -> LogQuery.all().withMinLevel("TRACE"));
        assertThrows(IllegalArgumentException.class, () -> build().query(LogQuery.all().withTimeRange(5L, 4L)));
    }

    @Test
    void countByLevelIncludesZeroCounts() {
        Aggregator agg = build();
        assertEquals(Map.of(LogLevel.DEBUG, 1L, LogLevel.INFO, 1L, LogLevel.WARN, 1L, LogLevel.ERROR, 1L),
                agg.countByLevel());
        assertEquals(Map.of(LogLevel.DEBUG, 1L, LogLevel.INFO, 1L, LogLevel.WARN, 0L, LogLevel.ERROR, 0L),
                agg.countByLevel(LogQuery.all().withService("orders")));
    }
}
