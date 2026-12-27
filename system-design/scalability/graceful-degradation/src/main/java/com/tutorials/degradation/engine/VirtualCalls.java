package com.tutorials.degradation.engine;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.core.Config;
import java.util.ArrayList;
import java.util.List;

/**
 * Calls on the virtual clock: each call's latency is sampled from the fake dependency at
 * the moment it starts, and the caller "waits" by arithmetic. In parallel mode every call
 * starts at the same instant and the page waits for the slowest one it still cares about;
 * in sequential mode each call starts when the previous one ended.
 *
 * @author Animesh Kumar Dubey
 */
public final class VirtualCalls implements CallRunner {

    private final Backends backends;
    private final Config cfg;

    /**
     * @param backends fake dependencies
     * @param cfg      settings (parallel or sequential)
     */
    public VirtualCalls(Backends backends, Config cfg) {
        this.backends = backends;
        this.cfg = cfg;
    }

    @Override
    public List<Outcome> run(PageRequest req, int shard, List<Call> calls, long startMicros) {
        List<Outcome> out = new ArrayList<>(calls.size());
        long t = startMicros;
        for (Call c : calls) {
            long start = cfg.parallelCalls ? startMicros : t;
            long timeout = c.giveUpAt(start) - start;
            Outcome o;
            if (timeout <= 0) {
                o = new Outcome(c, Kind.TIMEOUT, null, 0, start);
            } else {
                Backends.Sample s = backends.call(c.dependency(), req.region(), req.sku(), req.user(), shard, start);
                if (s.latencyMicros() > timeout) {
                    o = new Outcome(c, Kind.TIMEOUT, null, 0, start + timeout);
                } else if (s.error()) {
                    o = new Outcome(c, Kind.ERROR, null, 0, start + s.latencyMicros());
                } else {
                    o = new Outcome(c, Kind.OK, s.value(), start, start + s.latencyMicros());
                }
            }
            out.add(o);
            t = o.endMicros();
        }
        return out;
    }

    @Override
    public long elapse(long fromMicros, long durationMicros) {
        return fromMicros + durationMicros;
    }
}
