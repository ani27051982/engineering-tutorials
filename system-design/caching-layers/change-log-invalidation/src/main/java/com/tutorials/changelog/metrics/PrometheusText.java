package com.tutorials.changelog.metrics;

import java.util.Locale;

/**
 * Writes metrics in the Prometheus text format (version 0.0.4).
 *
 * @author Animesh Kumar Dubey
 */
public final class PrometheusText {

    private final StringBuilder out = new StringBuilder();

    /**
     * Starts a metric.
     *
     * @param name metric name
     * @param type {@code counter}, {@code gauge} or {@code histogram}
     * @param help one line of help
     * @return this
     */
    public PrometheusText metric(String name, String type, String help) {
        out.append("# HELP ").append(name).append(' ').append(help).append('\n');
        out.append("# TYPE ").append(name).append(' ').append(type).append('\n');
        return this;
    }

    /**
     * Adds one sample.
     *
     * @param name   metric name
     * @param labels inside the braces, for example {@code node="cache-1"}, or an empty string
     * @param value  the value
     * @return this
     */
    public PrometheusText sample(String name, String labels, double value) {
        out.append(name);
        if (!labels.isEmpty()) {
            out.append('{').append(labels).append('}');
        }
        out.append(' ').append(number(value)).append('\n');
        return this;
    }

    /**
     * Adds a histogram in seconds.
     *
     * @param name   metric name ending in {@code _seconds}
     * @param help   one line of help
     * @param values samples in microseconds
     * @return this
     */
    public PrometheusText histogram(String name, String help, LatencyHistogram values) {
        metric(name, "histogram", help);
        long[] cumulative = values.cumulative();
        for (int i = 0; i < cumulative.length; i++) {
            String bound = i < LatencyHistogram.BOUNDS.length ? number(LatencyHistogram.BOUNDS[i] / 1e6) : "+Inf";
            sample(name + "_bucket", "le=\"" + bound + "\"", cumulative[i]);
        }
        return sample(name + "_sum", "", values.sum() / 1e6).sample(name + "_count", "", values.count());
    }

    private static String number(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v)
                : String.format(Locale.ROOT, "%.6f", v).replaceAll("0+$", "");
    }

    /** @return everything written so far */
    public String text() {
        return out.toString();
    }
}
