package com.tutorials.architectures.tracing;

import com.tutorials.architectures.support.TimeSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * A minimal distributed tracer: makes ids, keeps the current span of the calling thread,
 * and collects finished spans (standing in for the collector that Jaeger, Zipkin or an
 * OpenTelemetry backend would run). All services of the in-process deployment report to
 * one tracer, so a checkout's spans can be read back as one tree.
 *
 * <p>Ids come from a counter mixed through a fixed permutation, so they look random but a
 * run is reproducible.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tracer {

    private static final int KEEP = 20_000;

    private final TimeSource clock;
    private final AtomicLong ids;
    private final ThreadLocal<TraceContext> current = new ThreadLocal<>();
    private final Deque<Span> spans = new ArrayDeque<>();

    /**
     * Creates a tracer.
     *
     * @param clock where span times come from
     * @param seed  first id (different seeds give different ids)
     */
    public Tracer(TimeSource clock, long seed) {
        this.clock = clock;
        this.ids = new AtomicLong(seed);
    }

    /** @return the clock */
    public TimeSource clock() {
        return clock;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    private String hex16() {
        long v = mix(ids.incrementAndGet());
        return String.format("%016x", v == 0 ? 1 : v);
    }

    /** @return a new trace id */
    public String newTraceId() {
        return hex16() + hex16();
    }

    /** @return a new span id */
    public String newSpanId() {
        return hex16();
    }

    /** @return the calling thread's current span context, or null */
    public TraceContext current() {
        return current.get();
    }

    /**
     * Runs work with the given context as the current span.
     *
     * @param ctx  the context (null clears it)
     * @param work what to run
     * @param <T>  result type
     * @return the result
     */
    public <T> T with(TraceContext ctx, Supplier<T> work) {
        TraceContext previous = current.get();
        if (ctx == null) {
            current.remove();
        } else {
            current.set(ctx);
        }
        try {
            return work.get();
        } finally {
            if (previous == null) {
                current.remove();
            } else {
                current.set(previous);
            }
        }
    }

    /**
     * Stores a finished span.
     *
     * @param span the span
     */
    public synchronized void record(Span span) {
        spans.addLast(span);
        while (spans.size() > KEEP) {
            spans.removeFirst();
        }
    }

    /**
     * Every span of one trace, in the order they finished.
     *
     * @param traceId the trace
     * @return the spans
     */
    public synchronized List<Span> trace(String traceId) {
        List<Span> out = new ArrayList<>();
        for (Span s : spans) {
            if (s.traceId().equals(traceId)) {
                out.add(s);
            }
        }
        return out;
    }

    /** @return how many spans are kept */
    public synchronized int size() {
        return spans.size();
    }
}
