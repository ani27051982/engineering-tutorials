package microservices.distributedtracing;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * In-memory stand-in for a tracing back end (Jaeger, Zipkin, Tempo...). Thread-
 * safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class SpanCollector {

    private final List<SpanData> spans = new ArrayList<>();

    /** Creates an empty collector. */
    public SpanCollector() {
    }

    /**
     * Receives one finished span.
     *
     * @param span the span
     */
    public synchronized void export(SpanData span) {
        spans.add(span);
    }

    /**
     * Every span received, in arrival order (children usually arrive before their parents).
     *
     * @return a copy of the list
     */
    public synchronized List<SpanData> spans() {
        return List.copyOf(spans);
    }

    /**
     * The spans of one trace, in arrival order.
     *
     * @param traceId the trace id
     * @return matching spans
     */
    public synchronized List<SpanData> trace(String traceId) {
        return spans.stream().filter(s -> s.traceId().equals(traceId)).toList();
    }

    /**
     * Distinct trace ids in the order they were first seen.
     *
     * @return trace ids
     */
    public synchronized List<String> traceIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        spans.forEach(s -> ids.add(s.traceId()));
        return new ArrayList<>(ids);
    }
}
