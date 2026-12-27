package com.tutorials.saga.system;

import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.choreography.ChoreographyTracker;
import com.tutorials.saga.core.Hashing;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.metrics.LatencyHistogram;
import com.tutorials.saga.metrics.Metrics;
import com.tutorials.saga.metrics.Metrics.Sample;
import com.tutorials.saga.orchestration.LeaseTable;
import com.tutorials.saga.orchestration.OrchestratorCluster;
import com.tutorials.saga.orchestration.OrchestratorInstance;
import com.tutorials.saga.orchestration.SagaLog;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.participants.InventoryService;
import com.tutorials.saga.participants.InventoryService.Reservation;
import com.tutorials.saga.participants.InventoryService.ReservationState;
import com.tutorials.saga.participants.Participant;
import com.tutorials.saga.participants.PaymentService;
import com.tutorials.saga.participants.ShippingService;
import com.tutorials.saga.http.Json;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * The whole saga system on one scheduler: the bus, the three participants, the order
 * service with its choreography tracker, and the partitioned orchestrator tier with its
 * lease table and saga log. Both coordination styles run side by side on the same
 * participants, so they can be compared on the same traffic.
 *
 * <p>One thread at a time by design: apart from the metrics, nothing here takes a lock. The
 * HTTP server's threads and its driver hold this object's monitor around every call (see
 * {@link RealTimeDriver}).
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaSystem {

    /** What a cancel request did. */
    public enum CancelResult {
        /** Recorded: the saga compensates before charging the card. */
        WILL_CANCEL_BEFORE_PAYMENT,
        /** The pivot has started: the order will complete; a return is the way back. */
        TOO_LATE_PAYMENT_STARTED,
        /** The saga is already being rolled back (nothing was charged): the order will be rejected. */
        ALREADY_COMPENSATING,
        /** The saga has already ended. */
        ALREADY_ENDED,
        /** Choreography has no single place to honour a cancel before the pivot. */
        NOT_SUPPORTED,
        /** The naive cancel (semantic lock off): order cancelled and stock released at once. */
        CANCELLED_AT_ONCE
    }

    private final SagaConfig config;
    private final Scheduler scheduler = new Scheduler();
    private final MessageBus bus;
    private final InventoryService inventory;
    private final PaymentService payment;
    private final ShippingService shipping;
    private final OrderService orders = new OrderService();
    private final SagaLog log;
    private final LeaseTable leases;
    private final OrchestratorCluster cluster;
    private final ChoreographyTracker tracker;
    private final Consumer<String> logSink;
    private final Map<Mode, Long> started = new EnumMap<>(Mode.class);
    private final Map<String, Long> ended = new LinkedHashMap<>();
    private final Map<Mode, LatencyHistogram> durations = new EnumMap<>(Mode.class);

    /**
     * Builds the system (nothing runs until {@link #start()} and the scheduler advances).
     *
     * @param config  settings (kept by reference: fault rates may be changed at run time)
     * @param logSink receives one JSON line per saga event, or null
     */
    public SagaSystem(SagaConfig config, Consumer<String> logSink) {
        this.config = config;
        this.logSink = logSink;
        // Independent random streams per component: changing one component's use of
        // randomness does not shift the others, so configurations stay comparable.
        this.bus = new MessageBus(scheduler, config, new SplittableRandom(config.seed * 31 + 1));
        this.inventory = new InventoryService(scheduler, bus, config, new SplittableRandom(config.seed * 31 + 2));
        this.payment = new PaymentService(scheduler, bus, config, new SplittableRandom(config.seed * 31 + 3));
        this.shipping = new ShippingService(scheduler, bus, config, new SplittableRandom(config.seed * 31 + 4));
        this.log = new SagaLog(config.partitions, config.fencing);
        this.leases = new LeaseTable(config.partitions);
        this.cluster = new OrchestratorCluster(scheduler, bus, config, new SplittableRandom(config.seed * 31 + 5),
                log, leases, orders, this::terminal, this::event);
        this.tracker = new ChoreographyTracker(scheduler, bus, config, new SplittableRandom(config.seed * 31 + 6),
                orders, this::terminal, this::event);
        for (Mode m : Mode.values()) {
            started.put(m, 0L);
            durations.put(m, new LatencyHistogram(1 << 17));
        }
    }

    /** Starts the orchestrator instances (they take their partitions at once). */
    public void start() {
        cluster.start();
    }

    /**
     * Starts the order saga. Idempotent by order id: a second call returns the saga
     * already running (or ended) for that order.
     *
     * @param mode  orchestration or choreography
     * @param order order data
     * @return a copy of the saga's row
     */
    public SagaRecord startSaga(Mode mode, OrderDetails order) {
        String sagaId = "saga-" + order.orderId();
        if (orders.get(order.orderId()) != null) {
            return saga(sagaId);
        }
        long now = scheduler.now();
        SagaRecord r = new SagaRecord();
        r.sagaId = sagaId;
        r.mode = mode;
        r.partition = Hashing.partition(order.orderId(), config.partitions);
        r.order = order;
        r.createdAt = now;
        r.stepStartedAt = now;
        r.updatedAt = now;
        r.history = config.trace ? new ArrayList<>() : null;
        r.note(now, "order " + order.orderId() + " created PENDING (" + mode.name().toLowerCase() + ", partition "
                + r.partition + ")");
        orders.create(order, sagaId, mode, now);
        started.merge(mode, 1L, Long::sum);
        event(sagaId, "saga started", "mode", mode.name(), "partition", r.partition, "orderId", order.orderId());
        if (mode == Mode.ORCHESTRATION) {
            cluster.begin(r);
        } else {
            tracker.begin(r);
        }
        return saga(sagaId);
    }

    /**
     * @param sagaId saga
     * @return a copy of its row (from the saga log or the choreography tracker), or null
     */
    public SagaRecord saga(String sagaId) {
        SagaRecord r = log.get(sagaId);
        return r != null ? r : tracker.get(sagaId);
    }

    /**
     * A customer cancels an order.
     *
     * @param orderId order id
     * @return what happened
     * @throws NoSuchElementException for an unknown order
     */
    public CancelResult cancel(String orderId) {
        OrderService.Order o = orders.get(orderId);
        if (o == null) {
            throw new NoSuchElementException("no order " + orderId);
        }
        SagaRecord r = saga(o.sagaId());
        if (r == null || r.state.terminal()) {
            return CancelResult.ALREADY_ENDED;
        }
        if (!config.semanticLock) {
            // The bug: act on a PENDING order as if its saga had finished.
            orders.cancelNow(orderId);
            inventory.release(o.sagaId(), o.details().sku(), o.details().qty());
            event(o.sagaId(), "order cancelled at once (no semantic lock)");
            return CancelResult.CANCELLED_AT_ONCE;
        }
        if (o.mode() == Mode.CHOREOGRAPHY) {
            return CancelResult.NOT_SUPPORTED;
        }
        if (r.state == SagaState.COMPENSATING) {
            return CancelResult.ALREADY_COMPENSATING;
        }
        if (r.state.rank() >= SagaState.CHARGING.rank()) {
            return CancelResult.TOO_LATE_PAYMENT_STARTED;
        }
        orders.requestCancel(orderId);
        event(o.sagaId(), "cancel requested", "state", r.state.name());
        return CancelResult.WILL_CANCEL_BEFORE_PAYMENT;
    }

    private void terminal(SagaRecord r) {
        String key = r.mode.name().toLowerCase() + "/" + r.state.name();
        ended.merge(key, 1L, Long::sum);
        durations.get(r.mode).record(r.durationMicros());
        event(r.sagaId, "saga ended", "mode", r.mode.name(), "state", r.state.name(), "durationMs",
                r.durationMicros() / 1000.0, "reason", r.reason);
    }

    void event(String sagaId, String msg, Object... kv) {
        if (logSink == null) {
            return;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("t", String.format(java.util.Locale.ROOT, "%.3f", scheduler.now() / 1e6));
        line.put("level", msg.contains("fenced") || msg.contains("stuck") || msg.contains("crashed") ? "WARN" : "INFO");
        line.put("msg", msg);
        if (sagaId != null) {
            line.put("sagaId", sagaId);
        }
        for (int i = 0; i + 1 < kv.length; i += 2) {
            line.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        logSink.accept(Json.write(line));
    }

    // ------------------------------------------------------------------ consistency

    /** @return every saga row, orchestration and choreography */
    public List<SagaRecord> allSagas() {
        List<SagaRecord> out = new ArrayList<>(log.all());
        out.addAll(tracker.all());
        return out;
    }

    /**
     * Checks every saga against what the services actually did.
     *
     * @return the report
     */
    public ConsistencyReport check() {
        int completed = 0;
        int compensated = 0;
        int failed = 0;
        int open = 0;
        int stuck = 0;
        int inconsistent = 0;
        List<String> examples = new ArrayList<>();
        List<SagaRecord> all = allSagas();
        for (SagaRecord r : all) {
            switch (r.state) {
                case COMPLETED -> completed++;
                case COMPENSATED -> compensated++;
                case FAILED -> failed++;
                default -> {
                    open++;
                    if (r.stuck) {
                        stuck++;
                    }
                }
            }
            String problem = problem(r);
            if (problem != null) {
                inconsistent++;
                if (examples.size() < 10) {
                    examples.add(r.sagaId + " " + r.state + ": " + problem);
                }
            }
        }
        return new ConsistencyReport(all.size(), completed, compensated, failed, open, stuck, inconsistent,
                inventory.imbalance(), examples);
    }

    /**
     * @param r a saga
     * @return what the services disagree about, or null when they agree
     */
    public String problem(SagaRecord r) {
        OrderService.Order o = orders.get(r.order.orderId());
        Reservation res = inventory.reservation(r.sagaId);
        ReservationState rs = res == null ? null : res.state();
        int charges = payment.chargesFor(r.sagaId);
        int ships = shipping.bookingsFor(r.sagaId);
        if (charges > 1) {
            return "card charged " + charges + " times";
        }
        if (ships > 1) {
            return "shipment booked " + ships + " times";
        }
        switch (r.state) {
            case COMPLETED -> {
                if (o.status() != OrderService.Status.APPROVED || rs != ReservationState.COMMITTED || charges != 1
                        || ships != 1) {
                    return "completed but order " + o.status() + ", reservation " + rs + ", charges " + charges
                            + ", shipments " + ships;
                }
            }
            case COMPENSATED -> {
                boolean stockBack = rs == null || rs == ReservationState.RELEASED || rs == ReservationState.TOMBSTONE;
                if (o.status() != OrderService.Status.REJECTED || !stockBack || charges != 0 || ships != 0) {
                    return "compensated but order " + o.status() + ", reservation " + rs + ", charges " + charges
                            + ", shipments " + ships;
                }
            }
            case FAILED -> {
                return "failed: " + r.reason + " (order " + o.status() + ", reservation " + rs + ", charges "
                        + charges + ", shipments " + ships + ")";
            }
            default -> {
                if (o.status() != OrderService.Status.PENDING) {
                    return "order " + o.status() + " while the saga is still " + r.state;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ metrics

    /**
     * Registers the saga metrics. Values are read under this object's monitor at scrape time.
     *
     * @param m registry
     */
    public void registerMetrics(Metrics m) {
        m.computed("saga_started_total", "counter", "Sagas started, by mode", () -> {
            synchronized (this) {
                List<Sample> out = new ArrayList<>();
                started.forEach((mode, n) -> out.add(sample(n, "mode", mode.name().toLowerCase())));
                return out;
            }
        });
        m.computed("saga_ended_total", "counter", "Sagas ended, by mode and final state", () -> {
            synchronized (this) {
                List<Sample> out = new ArrayList<>();
                ended.forEach((key, n) -> {
                    String[] p = key.split("/");
                    out.add(sample(n, "mode", p[0], "state", p[1]));
                });
                return out;
            }
        });
        m.gauge("saga_in_flight", "Sagas not yet ended, by mode", () -> {
            synchronized (this) {
                return List.of(sample(log.openCount(), "mode", "orchestration"),
                        sample(tracker.openCount(), "mode", "choreography"));
            }
        });
        m.gauge("saga_stuck", "Sagas flagged stuck by a sweeper and not yet ended", () -> {
            synchronized (this) {
                int n = 0;
                for (SagaRecord r : allSagas()) {
                    if (r.stuck && !r.state.terminal()) {
                        n++;
                    }
                }
                return List.of(sample(n));
            }
        });
        m.gauge("saga_inconsistent", "Sagas whose services disagree (must be 0)", () -> {
            synchronized (this) {
                return List.of(sample(check().inconsistent()));
            }
        });
        m.gauge("inventory_imbalance_units", "Units lost or invented over all SKUs (must be 0)", () -> {
            synchronized (this) {
                return List.of(sample(inventory.imbalance()));
            }
        });
        m.computed("bus_messages_total", "counter", "Bus deliveries by fate", () -> {
            synchronized (this) {
                return List.of(sample(bus.delivered(), "fate", "delivered"), sample(bus.dropped(), "fate", "dropped"),
                        sample(bus.duplicated(), "fate", "duplicated"));
            }
        });
        m.computed("participant_duplicates_skipped_total", "counter",
                "Messages answered from a participant's inbox instead of executed again", () -> {
                    synchronized (this) {
                        List<Sample> out = new ArrayList<>();
                        for (Participant p : List.of(inventory, payment, shipping)) {
                            out.add(sample(p.duplicatesSkipped(), "service", p.name()));
                        }
                        return out;
                    }
                });
        m.computed("participant_transient_failures_total", "counter", "Unavailable answers by service", () -> {
            synchronized (this) {
                List<Sample> out = new ArrayList<>();
                for (Participant p : List.of(inventory, payment, shipping)) {
                    out.add(sample(p.transientFailures(), "service", p.name()));
                }
                return out;
            }
        });
        m.computed("saga_step_retries_total", "counter", "Commands resent after a timeout or an unavailable answer",
                () -> {
                    synchronized (this) {
                        return List.of(sample(cluster.instances().stream().mapToLong(OrchestratorInstance::retries)
                                .sum()));
                    }
                });
        m.computed("saga_step_timeouts_total", "counter", "Step timeouts", () -> {
            synchronized (this) {
                return List.of(sample(cluster.instances().stream().mapToLong(OrchestratorInstance::timeouts).sum()));
            }
        });
        m.computed("saga_resumed_total", "counter", "Sagas resumed from the log after a partition changed owner",
                () -> {
                    synchronized (this) {
                        return List.of(sample(cluster.instances().stream().mapToLong(OrchestratorInstance::resumed)
                                .sum()));
                    }
                });
        m.computed("saga_log_fenced_writes_total", "counter", "Saga log writes refused by fencing", () -> {
            synchronized (this) {
                return List.of(sample(log.fencedWrites()));
            }
        });
        m.computed("choreography_republished_total", "counter", "Events re-published by the tracker", () -> {
            synchronized (this) {
                return List.of(sample(tracker.republished()));
            }
        });
        m.gauge("orchestrator_partitions_owned", "Partitions owned per orchestrator instance", () -> {
            synchronized (this) {
                List<Sample> out = new ArrayList<>();
                for (OrchestratorInstance i : cluster.instances()) {
                    out.add(sample(i.crashed() ? 0 : i.owned().size(), "instance", i.id()));
                }
                return out;
            }
        });
        m.gauge("orchestrator_up", "1 if the instance is running", () -> {
            synchronized (this) {
                List<Sample> out = new ArrayList<>();
                for (OrchestratorInstance i : cluster.instances()) {
                    out.add(sample(i.crashed() ? 0 : 1, "instance", i.id()));
                }
                return out;
            }
        });
        m.gauge("saga_duration_quantile_seconds", "p50, p95 and p99 saga duration by mode", () -> {
            synchronized (this) {
                List<Sample> out = new ArrayList<>();
                durations.forEach((mode, h) -> {
                    for (double q : new double[] {0.5, 0.95, 0.99}) {
                        out.add(sample(h.percentileMicros(q) / 1e6, "mode", mode.name().toLowerCase(), "quantile",
                                Double.toString(q)));
                    }
                });
                return out;
            }
        });
    }

    private static Sample sample(double v, String... labels) {
        Map<String, String> l = new LinkedHashMap<>();
        for (int i = 0; i + 1 < labels.length; i += 2) {
            l.put(labels[i], labels[i + 1]);
        }
        return new Sample(l, v);
    }

    // ------------------------------------------------------------------ accessors

    /** @return settings */
    public SagaConfig config() {
        return config;
    }

    /** @return the clock */
    public Scheduler scheduler() {
        return scheduler;
    }

    /** @return the bus */
    public MessageBus bus() {
        return bus;
    }

    /** @return inventory */
    public InventoryService inventory() {
        return inventory;
    }

    /** @return payment */
    public PaymentService payment() {
        return payment;
    }

    /** @return shipping */
    public ShippingService shipping() {
        return shipping;
    }

    /** @return the order service */
    public OrderService orders() {
        return orders;
    }

    /** @return the orchestrator tier */
    public OrchestratorCluster cluster() {
        return cluster;
    }

    /** @return the choreography tracker */
    public ChoreographyTracker tracker() {
        return tracker;
    }

    /** @return the saga log */
    public SagaLog log() {
        return log;
    }

    /** @return sagas started per mode */
    public Map<Mode, Long> started() {
        return started;
    }

    /**
     * @param mode a mode
     * @return durations of its ended sagas (microseconds)
     */
    public LatencyHistogram durations(Mode mode) {
        return durations.get(mode);
    }
}
