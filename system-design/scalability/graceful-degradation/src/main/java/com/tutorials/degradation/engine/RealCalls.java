package com.tutorials.degradation.engine;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.core.Config;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/**
 * Calls on real threads for the HTTP service. Every call runs on its own virtual thread
 * (cheap, so a hung dependency costs a parked thread, not a pool slot); the fake dependency
 * sleeps for its sampled latency. The page waits for each call until that call's absolute
 * deadline ({@code start + timeout}), and a call still running at its deadline is cancelled
 * (its thread is interrupted). The calls are awaited one after another, so a call may already
 * have answered when its turn comes; an answer given after the call's own deadline still counts
 * as a timeout, or waiting for one call would extend another's.
 *
 * @author Animesh Kumar Dubey
 */
public final class RealCalls implements CallRunner, AutoCloseable {

    private record Answer(boolean error, Object value, long sentMicros, long endMicros) {
    }

    private final Backends backends;
    private final Config cfg;
    private final LongSupplier clock;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    /**
     * @param backends fake dependencies
     * @param cfg      settings
     * @param clock    microseconds since the service started
     */
    public RealCalls(Backends backends, Config cfg, LongSupplier clock) {
        this.backends = backends;
        this.cfg = cfg;
        this.clock = clock;
    }

    @Override
    public List<Outcome> run(PageRequest req, int shard, List<Call> calls, long startMicros) {
        List<Outcome> out = new ArrayList<>(calls.size());
        if (cfg.parallelCalls) {
            List<Future<Answer>> futures = new ArrayList<>(calls.size());
            for (Call c : calls) {
                futures.add(executor.submit(() -> invoke(req, shard, c)));
            }
            for (int i = 0; i < calls.size(); i++) {
                out.add(await(calls.get(i), futures.get(i), calls.get(i).giveUpAt(startMicros)));
            }
        } else {
            long t = startMicros;
            for (Call c : calls) {
                long deadline = c.giveUpAt(t);
                Outcome o = deadline <= t ? new Outcome(c, Kind.TIMEOUT, null, 0, t)
                        : await(c, executor.submit(() -> invoke(req, shard, c)), deadline);
                out.add(o);
                t = clock.getAsLong();
            }
        }
        return out;
    }

    private Answer invoke(PageRequest req, int shard, Call c) {
        long sent = clock.getAsLong();
        Backends.Sample s = backends.call(c.dependency(), req.region(), req.sku(), req.user(), shard, sent);
        sleepMicros(s.latencyMicros());
        return new Answer(s.error(), s.value(), sent, clock.getAsLong());
    }

    private Outcome await(Call c, Future<Answer> f, long deadlineMicros) {
        try {
            long wait = Math.max(0, deadlineMicros - clock.getAsLong());
            Answer a = f.get(wait, TimeUnit.MICROSECONDS);
            if (a.endMicros() > deadlineMicros) {
                return new Outcome(c, Kind.TIMEOUT, null, 0, deadlineMicros);
            }
            return a.error() ? new Outcome(c, Kind.ERROR, null, 0, a.endMicros())
                    : new Outcome(c, Kind.OK, a.value(), a.sentMicros(), a.endMicros());
        } catch (TimeoutException | CancellationException e) {
            f.cancel(true);
            return new Outcome(c, Kind.TIMEOUT, null, 0, Math.max(deadlineMicros, 0));
        } catch (ExecutionException e) {
            return new Outcome(c, Kind.ERROR, null, 0, clock.getAsLong());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            return new Outcome(c, Kind.TIMEOUT, null, 0, clock.getAsLong());
        }
    }

    /**
     * Runs a few rounds of every page call for a scratch SKU, without breakers, caches or
     * metrics, so the first real request does not pay for class loading and JIT warm-up
     * (on a cold JVM every call of the first page can miss a 15 ms timeout).
     *
     * @param region a region to call
     * @param rounds rounds
     */
    public void warmUp(String region, int rounds) {
        List<Call> calls = new ArrayList<>();
        for (com.tutorials.degradation.model.Dependency d : com.tutorials.degradation.model.Dependency.PAGE) {
            calls.add(new Call(d, 1_000_000, Long.MAX_VALUE / 4, null));
        }
        PageRequest req = new PageRequest("warm-up", region, "warm-up", "warm-up");
        for (int i = 0; i < rounds; i++) {
            run(req, 0, calls, clock.getAsLong());
        }
    }

    @Override
    public long elapse(long fromMicros, long durationMicros) {
        long until = fromMicros + durationMicros;
        sleepMicros(until - clock.getAsLong());
        return clock.getAsLong();
    }

    private static void sleepMicros(long micros) {
        long end = System.nanoTime() + micros * 1_000;
        long left = micros * 1_000;
        while (left > 0 && !Thread.currentThread().isInterrupted()) {
            LockSupport.parkNanos(left);
            left = end - System.nanoTime();
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
