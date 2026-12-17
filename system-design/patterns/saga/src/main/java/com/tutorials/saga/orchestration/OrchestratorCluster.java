package com.tutorials.saga.orchestration;

import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.participants.Participant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * The orchestrator tier: N instances, the lease table they share and the saga log they
 * write. Sagas are partitioned by order id; each partition is driven by exactly one
 * instance at a time (the lease holder), so no saga has two drivers and no lock is ever
 * taken across instances.
 *
 * <p>Replies from participants go to the topic {@code orchestrator}; the cluster routes
 * each one to whoever holds its partition's lease <em>now</em>. A reply that arrives while
 * the partition has no live owner (between a crash and the take-over) is lost; the new
 * owner's resend brings the answer back from the participant's inbox.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrchestratorCluster {

    /** Event logger: saga id (or null), message, then key, value pairs. */
    public interface EventLog {
        /**
         * @param sagaId saga or null
         * @param msg    message
         * @param kv     key, value, key, value, ...
         */
        void event(String sagaId, String msg, Object... kv);
    }

    final Scheduler scheduler;
    final MessageBus bus;
    final SagaConfig config;
    final SplittableRandom rng;
    final SagaLog log;
    final LeaseTable leases;
    final OrderService orders;
    private final Consumer<SagaRecord> onTerminal;
    private final EventLog events;
    private final List<OrchestratorInstance> instances = new ArrayList<>();
    private long orphanReplies;

    /**
     * @param scheduler  clock
     * @param bus        bus
     * @param config     settings
     * @param rng        random source (jitter)
     * @param log        saga log
     * @param leases     lease table
     * @param orders     order service (the orchestrator lives in it)
     * @param onTerminal called when a saga ends
     * @param events     structured event log
     */
    public OrchestratorCluster(Scheduler scheduler, MessageBus bus, SagaConfig config, SplittableRandom rng,
                               SagaLog log, LeaseTable leases, OrderService orders,
                               Consumer<SagaRecord> onTerminal, EventLog events) {
        this.scheduler = scheduler;
        this.bus = bus;
        this.config = config;
        this.rng = rng;
        this.log = log;
        this.leases = leases;
        this.orders = orders;
        this.onTerminal = onTerminal;
        this.events = events;
        for (int i = 1; i <= config.instances; i++) {
            instances.add(new OrchestratorInstance("orch-" + i, this));
        }
        bus.subscribe(Participant.ORCHESTRATOR, this::route);
    }

    /** Starts every instance; they share out the partitions on their first ticks. */
    public void start() {
        instances.forEach(OrchestratorInstance::boot);
        instances.forEach(OrchestratorInstance::run);
    }

    private void route(Message m) {
        OrchestratorInstance owner = liveOwner(m.partition());
        if (owner == null) {
            orphanReplies++;
            return;
        }
        owner.onReply(m);
    }

    /**
     * @param p partition
     * @return the running instance whose current session holds the partition's live lease, or null
     */
    public OrchestratorInstance liveOwner(int p) {
        LeaseTable.Lease l = leases.current(p, scheduler.now());
        if (l == null) {
            return null;
        }
        for (OrchestratorInstance i : instances) {
            if (!i.crashed() && l.owner().equals(i.session())) {
                return i;
            }
        }
        return null;
    }

    /**
     * Registers a new saga in the log and asks its partition's owner to start it. With no
     * owner right now, the next owner's recovery or sweeper picks it up.
     *
     * @param r the new saga (state NEW)
     * @return false if a saga with this id already existed
     */
    public boolean begin(SagaRecord r) {
        if (!log.insert(r)) {
            return false;
        }
        OrchestratorInstance owner = liveOwner(r.partition);
        if (owner != null) {
            owner.kick(r.sagaId, r.partition);
        }
        return true;
    }

    /**
     * Crashes an instance. With a non-durable log its open sagas are lost with it.
     *
     * @param id instance id
     * @return the partitions it owned
     */
    public List<Integer> crash(String id) {
        List<Integer> had = instance(id).crash();
        if (!config.durableLog) {
            log.forget(had);
        }
        return had;
    }

    /**
     * Restarts a crashed instance with empty memory; it rejoins and takes its share back.
     *
     * @param id instance id
     */
    public void restart(String id) {
        OrchestratorInstance i = instance(id);
        if (!i.crashed()) {
            throw new IllegalStateException(id + " is running");
        }
        i.start();
    }

    /**
     * @param id instance id
     * @return the instance
     * @throws IllegalArgumentException if unknown
     */
    public OrchestratorInstance instance(String id) {
        for (OrchestratorInstance i : instances) {
            if (i.id().equals(id)) {
                return i;
            }
        }
        throw new IllegalArgumentException("no instance " + id);
    }

    /** @return the instances */
    public List<OrchestratorInstance> instances() {
        return instances;
    }

    /**
     * @return partition to the running instance holding its live lease ("-" for none, which
     *         includes a lease still held by a crashed instance's session)
     */
    public Map<Integer, String> ownership() {
        Map<Integer, String> out = new LinkedHashMap<>();
        for (int p = 0; p < config.partitions; p++) {
            OrchestratorInstance i = liveOwner(p);
            out.put(p, i == null ? "-" : i.id());
        }
        return out;
    }

    /** @return replies that arrived while their partition had no live owner */
    public long orphanReplies() {
        return orphanReplies;
    }

    /** @return the saga log */
    public SagaLog log() {
        return log;
    }

    /** @return the lease table */
    public LeaseTable leases() {
        return leases;
    }

    void terminal(SagaRecord r) {
        onTerminal.accept(r);
    }

    void event(String sagaId, String msg, Object... kv) {
        events.event(sagaId, msg, kv);
    }
}
