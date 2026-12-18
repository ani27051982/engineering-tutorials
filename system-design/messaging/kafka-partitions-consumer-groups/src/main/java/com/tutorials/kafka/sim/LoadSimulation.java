package com.tutorials.kafka.sim;

import java.util.ArrayList;
import java.util.List;

/**
 * The deterministic half of {@code make load-test}: four configurations of the same
 * workload on a virtual clock, with the same faults in each.
 *
 * <p>Workload: 20,000 records/s for 15 s (Poisson arrivals, 10,000 keys with Zipf 0.6
 * popularity, each key always sent by the same one of 3 producers), then 5 s for the
 * consumers to catch up. 3 brokers, 12 partitions, replication factor 3,
 * min.insync.replicas 2, acks=all, idempotent producers, max 5 requests in flight. 6
 * consumers (cooperative sticky), 150 us of processing per record. Broker 2 crashes at 5 s
 * (noticed 0.5 s later) and comes back at 9 s; consumer c2 crashes at 7 s and a
 * replacement joins at 11 s.
 *
 * <ol>
 *   <li>{@code linger 0 ms}: every record is sent as soon as possible.</li>
 *   <li>{@code linger 5 ms}: batches wait up to 5 ms.</li>
 *   <li>{@code hot key 30%}: as 2, but 30% of records carry one key.</li>
 *   <li>{@code hot key salted x8}: as 3, with the hot key spread over 8 sub-keys.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class LoadSimulation {

    private LoadSimulation() {
    }

    /** @return the base settings with the scripted faults */
    public static Settings standard() {
        Settings s = new Settings();
        s.faults.add(Fault.at(5_000, Fault.Kind.CRASH_BROKER, 2));
        s.faults.add(Fault.at(7_000, Fault.Kind.CRASH_CONSUMER, 2));
        s.faults.add(Fault.at(9_000, Fault.Kind.RESTART_BROKER, 2));
        s.faults.add(Fault.at(11_000, Fault.Kind.RESTART_CONSUMER, 2));
        return s;
    }

    /** @return the four configurations, in table order */
    public static List<Settings> configurations() {
        List<Settings> out = new ArrayList<>();
        Settings linger0 = standard();
        linger0.name = "linger 0 ms";
        linger0.producer = linger0.producer.withLinger(0);
        out.add(linger0);
        Settings linger5 = standard();
        linger5.name = "linger 5 ms";
        out.add(linger5);
        Settings hot = standard();
        hot.name = "hot key 30%";
        hot.hotKeyShare = 0.30;
        out.add(hot);
        Settings salted = standard();
        salted.name = "hot key salted x8";
        salted.hotKeyShare = 0.30;
        salted.salt = 8;
        out.add(salted);
        return out;
    }

    /** @return one result per configuration, in table order */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Settings s : configurations()) {
            out.add(new World(s).run());
        }
        return out;
    }
}
