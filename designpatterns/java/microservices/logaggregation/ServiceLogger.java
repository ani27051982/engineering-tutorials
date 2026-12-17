package microservices.logaggregation;

import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * What a service uses to write structured lines in its chosen format.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceLogger {

    /** The two line formats. */
    public enum Format {
        /** {@code {"ts":..,"level":..,"msg":..}} */
        JSON,
        /** {@code ts=.. level=.. msg=..} */
        KV
    }

    private final String service;
    private final Format format;
    private final LongSupplier clock;
    private final BiConsumer<String, String> sink;

    /**
     * Creates a logger.
     *
     * @param service name passed to the sink with every line
     * @param format line format
     * @param clock milliseconds
     * @param sink receives {@code (service, line)}, usually {@code aggregator::ingest}
     */
    public ServiceLogger(String service, Format format, LongSupplier clock, BiConsumer<String, String> sink) {
        this.service = service;
        this.format = format;
        this.clock = clock;
        this.sink = sink;
    }

    /**
     * Formats one line, hands it to the sink and returns it.
     *
     * @param level severity
     * @param message the message
     * @param fields extra fields
     * @return the line
     */
    public String log(LogLevel level, String message, Map<String, String> fields) {
        long now = clock.getAsLong();
        String line = format == Format.JSON
                ? LogLines.formatJsonLine(now, level, message, fields)
                : LogLines.formatKeyValueLine(now, level, message, fields);
        sink.accept(service, line);
        return line;
    }
}
