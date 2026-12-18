// Author: Animesh Kumar Dubey
package com.tutorials.pool.metrics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * A tiny metrics registry that renders the Prometheus text format (version 0.0.4), so
 * the service needs no client library.
 *
 * <p>Three kinds of metric:
 * <ul>
 *   <li>{@link Counter}: HTTP requests by route and status;</li>
 *   <li>values read at scrape time from a supplier, as a gauge (active, idle and pending
 *       connections per pool) or as a counter whose value the pool keeps itself
 *       (connections created, acquire timeouts), see {@link #computed};</li>
 *   <li>{@link LatencyHistogram}: request latency per route and acquire wait per pool,
 *       exposed as buckets plus a {@code _quantile_seconds} gauge with p50/p95/p99.</li>
 * </ul>
 * Families render in name order and samples in label order, so a scrape is stable and
 * tests can compare lines.
 *
 * @author Animesh Kumar Dubey
 */
public final class Metrics {

    /**
     * One gauge sample.
     *
     * @param labels label names to values (rendered in the given order)
     * @param value  the value
     */
    public record Sample(Map<String, String> labels, double value) {
    }

    private record Family(String type, String help) {
    }

    private final Map<String, Family> families = new TreeMap<>();
    private final Map<String, Map<String, Counter>> counters = new TreeMap<>();
    private final Map<String, Map<String, LatencyHistogram>> histograms = new TreeMap<>();
    private final Map<String, Supplier<List<Sample>>> gauges = new TreeMap<>();

    /**
     * Returns the counter for one label set, creating it on first use.
     *
     * @param name       metric name, ending in {@code _total}
     * @param help       one line of help
     * @param labelPairs label name, value, name, value, ...
     * @return the counter
     */
    public synchronized Counter counter(String name, String help, String... labelPairs) {
        register(name, "counter", help);
        return counters.computeIfAbsent(name, n -> new TreeMap<>())
                .computeIfAbsent(labels(labelPairs), l -> new Counter());
    }

    /**
     * Returns the histogram for one label set, creating it on first use.
     *
     * @param name       metric name, ending in {@code _seconds}
     * @param help       one line of help
     * @param labelPairs label name, value, ...
     * @return the histogram
     */
    public synchronized LatencyHistogram histogram(String name, String help, String... labelPairs) {
        register(name, "histogram", help);
        register(name.replace("_seconds", "") + "_quantile_seconds", "gauge", "p50, p95 and p99 of " + name);
        return histograms.computeIfAbsent(name, n -> new TreeMap<>())
                .computeIfAbsent(labels(labelPairs), l -> new LatencyHistogram());
    }

    /**
     * Registers a gauge whose samples are computed at scrape time.
     *
     * @param name    metric name
     * @param help    one line of help
     * @param samples called on every scrape
     */
    public synchronized void gauge(String name, String help, Supplier<List<Sample>> samples) {
        computed(name, "gauge", help, samples);
    }

    /**
     * Registers a metric whose samples are computed at scrape time, with an explicit type.
     * The pools keep their own counts (they run on one thread, on a virtual or a real
     * clock), so their counters are read this way instead of through {@link Counter}.
     *
     * @param name    metric name
     * @param type    {@code counter} or {@code gauge}
     * @param help    one line of help
     * @param samples called on every scrape
     */
    public synchronized void computed(String name, String type, String help, Supplier<List<Sample>> samples) {
        if (!type.equals("counter") && !type.equals("gauge")) {
            throw new IllegalArgumentException("type must be counter or gauge");
        }
        register(name, type, help);
        gauges.put(name, samples);
    }

    /**
     * Registers a histogram that something else owns and records into (a pool's acquire
     * wait, for example).
     *
     * @param name       metric name, ending in {@code _seconds}
     * @param help       one line of help
     * @param h          the histogram
     * @param labelPairs label name, value, ...
     */
    public synchronized void attach(String name, String help, LatencyHistogram h, String... labelPairs) {
        register(name, "histogram", help);
        register(name.replace("_seconds", "") + "_quantile_seconds", "gauge", "p50, p95 and p99 of " + name);
        histograms.computeIfAbsent(name, n -> new TreeMap<>()).put(labels(labelPairs), h);
    }

    /**
     * Returns an existing histogram without creating one.
     *
     * @param name       metric name
     * @param labelPairs label name, value, ...
     * @return the histogram, or null if nothing was recorded under these labels
     */
    public synchronized LatencyHistogram existingHistogram(String name, String... labelPairs) {
        return histograms.getOrDefault(name, Map.of()).get(labels(labelPairs));
    }

    /**
     * Convenience for a gauge with no labels.
     *
     * @param name  metric name
     * @param help  one line of help
     * @param value called on every scrape
     */
    public void gauge(String name, String help, java.util.function.DoubleSupplier value) {
        gauge(name, help, () -> List.of(new Sample(Map.of(), value.getAsDouble())));
    }

    private void register(String name, String type, String help) {
        if (!name.matches("[a-zA-Z_:][a-zA-Z0-9_:]*")) {
            throw new IllegalArgumentException("bad metric name " + name);
        }
        Family old = families.putIfAbsent(name, new Family(type, help));
        if (old != null && !old.type().equals(type)) {
            throw new IllegalStateException(name + " is already a " + old.type());
        }
    }

    /** @return every metric in the Prometheus text exposition format */
    public synchronized String scrape() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Family> f : families.entrySet()) {
            String name = f.getKey();
            List<String> lines = new ArrayList<>();
            if (counters.containsKey(name)) {
                counters.get(name).forEach((l, c) -> lines.add(name + l + " " + c.value()));
            } else if (histograms.containsKey(name)) {
                histograms.get(name).forEach((l, h) -> histogramLines(lines, name, l, h));
            } else if (gauges.containsKey(name)) {
                List<Sample> samples = new ArrayList<>(gauges.get(name).get());
                samples.sort((a, b) -> render(a.labels()).compareTo(render(b.labels())));
                for (Sample s : samples) {
                    lines.add(name + render(s.labels()) + " " + number(s.value()));
                }
            } else if (name.endsWith("_quantile_seconds")) {
                String base = name.replace("_quantile_seconds", "_seconds");
                histograms.getOrDefault(base, Map.of()).forEach((l, h) -> {
                    for (double q : new double[] {0.5, 0.95, 0.99}) {
                        lines.add(name + withLabel(l, "quantile", number(q)) + " "
                                + number(h.percentileMicros(q) / 1e6));
                    }
                });
            }
            out.append("# HELP ").append(name).append(' ').append(f.getValue().help()).append('\n');
            out.append("# TYPE ").append(name).append(' ').append(f.getValue().type()).append('\n');
            lines.forEach(line -> out.append(line).append('\n'));
        }
        return out.toString();
    }

    private static void histogramLines(List<String> lines, String name, String labels, LatencyHistogram h) {
        long[] bounds = LatencyHistogram.BOUNDS_MICROS;
        long[] cumulative = h.cumulativeBuckets();
        for (int i = 0; i < bounds.length; i++) {
            lines.add(name + "_bucket" + withLabel(labels, "le", number(bounds[i] / 1e6)) + " " + cumulative[i]);
        }
        lines.add(name + "_bucket" + withLabel(labels, "le", "+Inf") + " " + cumulative[bounds.length]);
        lines.add(name + "_sum" + labels + " " + number(h.sumMicros() / 1e6));
        lines.add(name + "_count" + labels + " " + h.count());
    }

    private static String labels(String... pairs) {
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("labels come in name, value pairs");
        }
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return render(m);
    }

    private static String render(Map<String, String> labels) {
        if (labels.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder("{");
        labels.forEach((k, v) -> {
            if (b.length() > 1) {
                b.append(',');
            }
            b.append(k).append("=\"").append(v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n"))
                    .append('"');
        });
        return b.append('}').toString();
    }

    private static String withLabel(String labels, String name, String value) {
        String extra = name + "=\"" + value + "\"";
        return labels.isEmpty() ? "{" + extra + "}" : labels.substring(0, labels.length() - 1) + "," + extra + "}";
    }

    private static String number(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return Long.toString((long) v);
        }
        return java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }
}
