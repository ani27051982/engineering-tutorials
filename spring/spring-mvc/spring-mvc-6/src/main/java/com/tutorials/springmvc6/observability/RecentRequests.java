package com.tutorials.springmvc6.observability;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import org.springframework.http.server.observation.ServerRequestObservationContext;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * A tiny {@link ObservationHandler} that remembers the last few HTTP server observations.
 *
 * <p>Spring 6.0 instrumented its web stack with the Micrometer <em>Observation</em> API: one
 * instrumentation point, many handlers. In production the handlers are a metrics registry
 * (timers per URI/status) and a tracer (spans); this one just keeps the "low cardinality" key
 * values in memory so the tutorial can show what is recorded without any backend.
 *
 * <p>Low cardinality = values from a small fixed set (method, URI pattern, status, outcome),
 * safe as metric tags. That is why the URI is the <em>pattern</em> {@code /api/books/{id}}, not
 * {@code /api/books/1}: one time series per endpoint, not per id.
 *
 * @author Animesh Kumar Dubey
 */
public class RecentRequests implements ObservationHandler<ServerRequestObservationContext> {

    /** How many requests to keep. */
    static final int CAPACITY = 20;

    /** Newest last; synchronized because request threads stop observations concurrently. */
    private final Deque<RequestRecord> records = new ArrayDeque<>();

    /** Only HTTP server observations are interesting here. */
    @Override
    public boolean supportsContext(Observation.Context context) {
        return context instanceof ServerRequestObservationContext;
    }

    /**
     * Called when the request has finished; the key values are filled in by then.
     *
     * @param context the HTTP server observation context
     */
    @Override
    public void onStop(ServerRequestObservationContext context) {
        RequestRecord record = new RequestRecord(
                value(context, "method"), value(context, "uri"),
                value(context, "status"), value(context, "outcome"));
        synchronized (records) {
            records.addLast(record);
            if (records.size() > CAPACITY) {
                records.removeFirst();
            }
        }
    }

    /** @return a snapshot of the remembered requests, oldest first */
    public List<RequestRecord> snapshot() {
        synchronized (records) {
            return List.copyOf(records);
        }
    }

    /** Clears the history (used by the /ops endpoint and tests). */
    public void clear() {
        synchronized (records) {
            records.clear();
        }
    }

    private static String value(Observation.Context context, String key) {
        KeyValue keyValue = context.getLowCardinalityKeyValue(key);
        return keyValue == null ? "unknown" : keyValue.getValue();
    }
}
