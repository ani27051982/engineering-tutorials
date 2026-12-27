// Author: Animesh Kumar Dubey
package com.tutorials.pool.sim;

import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.core.Stats;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Collects request outcomes in a simulation: counts by status, end-to-end latency of the
 * answered requests (including the wait for a connection), the wait itself, requests that
 * were answered after the client had given up, and a per-window timeline.
 *
 * @author Animesh Kumar Dubey
 */
public final class Recorder {

    private final EnumMap<Outcome.Status, Long> counts = new EnumMap<>(Outcome.Status.class);
    private final Stats.Samples ok = new Stats.Samples();
    private final Stats.Samples waits = new Stats.Samples();
    private final long clientDeadlineMicros;
    private final long windowMicros;
    private final Map<Long, long[]> timeline = new LinkedHashMap<>();
    private long late;
    private long total;
    private long retried;
    private long lastErrorAt = -1;

    /**
     * @param clientDeadlineMicros the client gives up after this long; answers later than that
     *                             count as late (wasted work); 0 for no deadline
     * @param windowMicros         timeline window, 0 for none
     */
    public Recorder(long clientDeadlineMicros, long windowMicros) {
        this.clientDeadlineMicros = clientDeadlineMicros;
        this.windowMicros = windowMicros;
    }

    /**
     * @param startMicros when the request started
     * @param o           how it ended
     */
    public void record(long startMicros, Outcome o) {
        total++;
        counts.merge(o.status(), 1L, Long::sum);
        if (o.attempts() > 1) {
            retried++;
        }
        boolean isLate = clientDeadlineMicros > 0 && o.totalMicros() > clientDeadlineMicros;
        if (o.ok()) {
            if (isLate) {
                late++;
            } else {
                ok.add(o.totalMicros());
            }
        }
        if (o.ok() || o.status() == Outcome.Status.QUERY_TIMEOUT || o.status() == Outcome.Status.BROKEN) {
            waits.add(o.waitMicros());
        }
        if (!o.ok() || isLate) {
            lastErrorAt = Math.max(lastErrorAt, startMicros + o.totalMicros());
        }
        if (windowMicros > 0) {
            long[] w = timeline.computeIfAbsent(startMicros / windowMicros, k -> new long[3]);
            if (o.ok() && !isLate) {
                w[0]++;
                w[2] = Math.max(w[2], o.totalMicros());
            } else {
                w[1]++;
            }
        }
    }

    /** @return requests recorded */
    public long total() {
        return total;
    }

    /** @return answered in time */
    public long good() {
        return ok.count();
    }

    /** @return requests that did not get a useful answer */
    public long errors() {
        return total - ok.count();
    }

    /**
     * @param s a status
     * @return how many requests ended with it
     */
    public long count(Outcome.Status s) {
        return counts.getOrDefault(s, 0L);
    }

    /** @return answers that came after the client deadline */
    public long late() {
        return late;
    }

    /** @return when the last request that got no useful answer ended, in microseconds; -1 without one */
    public long lastErrorAt() {
        return lastErrorAt;
    }

    /** @return requests that needed a second attempt */
    public long retried() {
        return retried;
    }

    /** @return latency of good answers */
    public Stats.Samples latency() {
        return ok;
    }

    /** @return wait for a connection of requests that got one */
    public Stats.Samples waits() {
        return waits;
    }

    /** @return window index to {good, bad, worst good latency in micros} */
    public Map<Long, long[]> timeline() {
        return timeline;
    }

    /**
     * @param seconds duration of the arrivals
     * @return the standard summary used in the golden files
     */
    public Map<String, Object> summary(double seconds) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requests", total);
        m.put("ok", ok.count());
        m.put("errors", errors());
        m.put("errorRatePct", Stats.round(total == 0 ? 0 : 100.0 * errors() / total, 2));
        m.put("goodputPerSec", Stats.round(ok.count() / seconds, 1));
        m.put("p50Ms", ok.ms(0.50));
        m.put("p95Ms", ok.ms(0.95));
        m.put("p99Ms", ok.ms(0.99));
        m.put("waitP50Ms", waits.ms(0.50));
        m.put("waitP99Ms", waits.ms(0.99));
        Map<String, Object> byStatus = new LinkedHashMap<>();
        for (Map.Entry<Outcome.Status, Long> e : counts.entrySet()) {
            if (e.getKey() != Outcome.Status.OK) {
                byStatus.put(e.getKey().name(), e.getValue());
            }
        }
        if (late > 0) {
            byStatus.put("LATE", late);
        }
        m.put("failures", byStatus);
        return m;
    }
}
