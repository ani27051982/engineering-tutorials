// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.sim.Arrivals;
import com.tutorials.pool.sim.Recorder;
import com.tutorials.pool.wire.Query;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Consumer;
import java.util.function.LongToDoubleFunction;
import java.util.function.Supplier;

/**
 * Helpers shared by the worked examples.
 *
 * @author Animesh Kumar Dubey
 */
public final class Common {

    /** One second in microseconds. */
    public static final long SEC = 1_000_000;
    /** One millisecond in microseconds. */
    public static final long MS = 1_000;

    private Common() {
    }

    /**
     * @param r    random source
     * @param mean mean in microseconds
     * @return an exponentially distributed duration (at least 1)
     */
    public static long exp(SplittableRandom r, long mean) {
        return Math.max(1, Math.round(-Math.log(1 - r.nextDouble()) * mean));
    }

    /**
     * @param r random source
     * @return the checkout query: exponential CPU and I/O, 1 ms each on average
     */
    public static Query checkout(SplittableRandom r) {
        return Query.work(exp(r, Query.CPU), exp(r, Query.IO));
    }

    /**
     * @param s     the clock
     * @param tweak changes to the default settings
     * @return a database server
     */
    public static DatabaseServer db(Scheduler s, Consumer<DbConfig> tweak) {
        DbConfig c = new DbConfig();
        tweak.accept(c);
        return new DatabaseServer(s, c);
    }

    /**
     * Drives open (Poisson) load through a runner and records the outcomes.
     *
     * @param s        the clock
     * @param rnd      random source for arrivals and query costs
     * @param runner   who runs the statements
     * @param from     first arrival
     * @param to       last arrival before this
     * @param rate     requests per second over time
     * @param query    statement per request
     * @param origin   call site label
     * @param deadline client deadline (0 none)
     * @param window   timeline window (0 none)
     * @return the recorder (filled as the scheduler runs)
     */
    public static Recorder openLoad(Scheduler s, SplittableRandom rnd, QueryRunner runner, long from, long to,
                                    LongToDoubleFunction rate, Supplier<Query> query, String origin, long deadline,
                                    long window) {
        Recorder rec = new Recorder(deadline, window);
        Arrivals.poisson(s, rnd, from, to, rate, seq -> {
            long start = s.now();
            runner.run("req-" + seq, origin, query.get(), o -> rec.record(start, o));
        });
        return rec;
    }

    /**
     * @param kv key, value, key, value, ...
     * @return an ordered map
     */
    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /**
     * @param micros microseconds
     * @return milliseconds, 2 decimals
     */
    public static double ms(long micros) {
        return Stats.round(micros / 1000.0, 2);
    }

    /**
     * @param fmt  format
     * @param args arguments
     * @return the text, formatted with the root locale
     */
    public static String f(String fmt, Object... args) {
        return String.format(Locale.ROOT, fmt, args);
    }

    /**
     * @param bytes bytes
     * @return mebibytes, whole
     */
    public static long mb(long bytes) {
        return bytes / (1024 * 1024);
    }
}
