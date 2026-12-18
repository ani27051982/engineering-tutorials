package com.tutorials.architectures.sim;

import java.util.ArrayList;
import java.util.List;

/**
 * A deployable unit of the simulated deployment (the monolith, or one microservice, or the
 * gateway) and its running instances. Each instance has its own cores, worker threads (with
 * an accept queue) and database connections; the unit's database is shared by its instances.
 *
 * @author Animesh Kumar Dubey
 */
final class Unit {

    /** One process. */
    static final class Instance {
        final Unit unit;
        final int index;
        final long launchedAt;
        final long readyAt;
        final Pool cores;
        final Pool threads;
        final Pool conns;
        final Pool checkoutPermits;
        long lastBusyArea;

        Instance(Unit unit, int index, long launchedAt, long readyAt) {
            this.unit = unit;
            this.index = index;
            this.launchedAt = launchedAt;
            this.readyAt = readyAt;
            Engine e = unit.engine;
            this.cores = new Pool(e, unit.coresEach, Integer.MAX_VALUE);
            this.threads = new Pool(e, unit.threadsEach, unit.acceptQueue);
            int conns = 0;
            if (unit.db != null) {
                conns = Math.min(unit.connsEach, unit.db.maxConnections - unit.db.allocated);
                unit.db.allocated += Math.max(0, conns);
                unit.db.peakAllocated = Math.max(unit.db.peakAllocated, unit.db.allocated);
            }
            this.conns = new Pool(e, Math.max(0, conns), Integer.MAX_VALUE);
            this.checkoutPermits = unit.bulkhead > 0 ? new Pool(e, unit.bulkhead, 0) : null;
        }

        boolean ready(long now) {
            return now >= readyAt;
        }
    }

    /** A database server. */
    static final class Db {
        final String name;
        final Pool cores;
        final int coreCount;
        final int maxConnections;
        int allocated;
        int peakAllocated;

        Db(Engine e, String name, int cores, int maxConnections) {
            this.name = name;
            this.coreCount = cores;
            this.cores = new Pool(e, cores, Integer.MAX_VALUE);
            this.maxConnections = maxConnections;
        }
    }

    final Engine engine;
    final String name;
    final int coresEach;
    final int threadsEach;
    final int acceptQueue;
    final int connsEach;
    final double memoryGbEach;
    final Db db;
    final int min;
    final int max;
    final int bulkhead;
    final List<Instance> instances = new ArrayList<>();
    double lastUtilization;

    Unit(Engine engine, String name, int coresEach, int threadsEach, int acceptQueue, int connsEach,
         double memoryGbEach, Db db, int min, int max, int bulkhead) {
        this.engine = engine;
        this.name = name;
        this.coresEach = coresEach;
        this.threadsEach = threadsEach;
        this.acceptQueue = acceptQueue;
        this.connsEach = connsEach;
        this.memoryGbEach = memoryGbEach;
        this.db = db;
        this.min = min;
        this.max = max;
        this.bulkhead = bulkhead;
        for (int i = 0; i < min; i++) {
            instances.add(new Instance(this, i, engine.now(), engine.now()));
        }
    }

    void launch(long readyAt) {
        instances.add(new Instance(this, instances.size(), engine.now(), readyAt));
    }

    /** @return the ready instance with the fewest busy and queued threads (lowest index on a tie) */
    Instance pick() {
        Instance best = null;
        int bestLoad = Integer.MAX_VALUE;
        long now = engine.now();
        for (Instance in : instances) {
            if (!in.ready(now)) {
                continue;
            }
            int load = in.threads.inUse() + in.threads.queued();
            if (load < bestLoad) {
                best = in;
                bestLoad = load;
            }
        }
        return best;
    }

    int ready() {
        int n = 0;
        for (Instance in : instances) {
            if (in.ready(engine.now())) {
                n++;
            }
        }
        return n;
    }

    int cores() {
        return instances.size() * coresEach;
    }
}
