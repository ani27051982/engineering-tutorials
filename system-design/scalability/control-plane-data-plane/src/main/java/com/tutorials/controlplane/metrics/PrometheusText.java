package com.tutorials.controlplane.metrics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * Writes metrics in the text format of Prometheus, version 0.0.4.
 *
 * @author Animesh Kumar Dubey
 */
public final class PrometheusText {

    private final StringBuilder out = new StringBuilder();

    /**
     * Begins a metric.
     *
     * @param name its name
     * @param type {@code counter}, {@code gauge} or {@code histogram}
     * @param help one line about it
     * @return this
     */
    public PrometheusText metric(String name, String type, String help) {
        out.append("# HELP ").append(name).append(' ').append(help).append("\n# TYPE ").append(name).append(' ')
                .append(type).append('\n');
        return this;
    }

    /**
     * Adds a value.
     *
     * @param name   name of the metric
     * @param labels such as {@code server="gateway-1"}, or an empty text
     * @param value  the value
     * @return this
     */
    public PrometheusText value(String name, String labels, double value) {
        out.append(name);
        if (!labels.isEmpty()) {
            out.append('{').append(labels).append('}');
        }
        out.append(' ').append(new BigDecimal(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros()
                .toPlainString()).append('\n');
        return this;
    }

    /**
     * Adds one value for each entry of a map.
     *
     * @param name   name of the metric
     * @param labels labels that all of them have, or an empty text
     * @param label  the label that gets the key of the map, in lower case
     * @param values the values
     * @return this
     */
    public PrometheusText values(String name, String labels, String label, Map<?, Long> values) {
        values.forEach((key, n) -> value(name, (labels.isEmpty() ? "" : labels + ",") + label + "=\""
                + key.toString().toLowerCase() + "\"", n));
        return this;
    }

    /**
     * Adds the buckets, the sum and the count of a histogram.
     *
     * @param name      name of the metric
     * @param labels    labels of all lines
     * @param histogram the durations
     * @return this
     */
    public PrometheusText histogram(String name, String labels, Histogram histogram) {
        long[] cumulative = histogram.cumulative();
        for (int i = 0; i < cumulative.length; i++) {
            String bound = i < Histogram.BOUNDS.length ? Double.toString(Histogram.BOUNDS[i]) : "+Inf";
            value(name + "_bucket", labels + ",le=\"" + bound + "\"", cumulative[i]);
        }
        return value(name + "_sum", labels, histogram.sum())
                .value(name + "_count", labels, cumulative[cumulative.length - 1]);
    }

    /** @return everything so far */
    public String text() {
        return out.toString();
    }
}
