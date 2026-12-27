package com.tutorials.saga.choreography;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.core.Scheduler.Timer;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.orchestration.OrchestratorCluster.EventLog;
import com.tutorials.saga.orchestration.SagaRecord;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * Choreography: no orchestrator. Each participant reacts to the previous one's event:
 *
 * <pre>
 *   ORDER_CREATED -> inventory -> INVENTORY_RESERVED -> payment -> PAYMENT_CHARGED -> shipping
 *   -> SHIPPING_BOOKED -> inventory -> RESERVATION_COMMITTED -> order APPROVED
 *   failure paths: INVENTORY_REJECTED -> order REJECTED;
 *                  PAYMENT_DECLINED -> inventory releases -> INVENTORY_RELEASED -> order REJECTED
 * </pre>
 *
 * <p>Pure choreography has a blind spot: when an event is lost, nobody is waiting for it,
 * so the saga simply stops. This tracker, which lives in the order service (the saga's
 * initiator), subscribes to every event of its sagas, keeps the furthest state reached and
 * the last event that got it there, and when a saga makes no progress within the step's
 * timeout it <b>re-publishes that last event</b> (same id) with jittered back-off. The
 * consumer either acts (the first copy was lost) or replays its answer from its inbox (its
 * answer was lost). Out-of-order and duplicate events are recognised by their state rank
 * and ignored. Its timers also flag stuck sagas: a saga is checked when it is re-published.
 *
 * <p>The price, visible in the code: the flow is spread over four classes, the tracker
 * still has to know the whole flow to re-drive it, and a cancel cannot be honoured
 * "before the pivot" without the payment service asking the order service first.
 *
 * @author Animesh Kumar Dubey
 */
public final class ChoreographyTracker {

    private final Scheduler scheduler;
    private final MessageBus bus;
    private final SagaConfig config;
    private final SplittableRandom rng;
    private final OrderService orders;
    private final Consumer<SagaRecord> onTerminal;
    private final EventLog events;
    private final Map<String, SagaRecord> sagas = new LinkedHashMap<>();
    private final Map<String, Timer> timers = new HashMap<>();
    private long republished;
    private long staleEvents;
    private long stuckFlagged;

    /**
     * @param scheduler  clock
     * @param bus        bus
     * @param config     timeouts and back-off
     * @param rng        random source (jitter)
     * @param orders     the order service this tracker belongs to
     * @param onTerminal called when a saga ends
     * @param events     structured event log
     */
    public ChoreographyTracker(Scheduler scheduler, MessageBus bus, SagaConfig config, SplittableRandom rng,
                               OrderService orders, Consumer<SagaRecord> onTerminal, EventLog events) {
        this.scheduler = scheduler;
        this.bus = bus;
        this.config = config;
        this.rng = rng;
        this.orders = orders;
        this.onTerminal = onTerminal;
        this.events = events;
        for (Kind k : Kind.values()) {
            if (k.isEvent() && k != Kind.ORDER_CREATED) {
                bus.subscribe(k.name(), "order-service", this::onEvent);
            }
        }
    }

    /**
     * Starts a saga: the order is already PENDING; publish ORDER_CREATED.
     *
     * @param r the new saga
     */
    public void begin(SagaRecord r) {
        long now = scheduler.now();
        r.state = SagaState.RESERVING;
        r.stepStartedAt = now;
        r.lastEvent = Message.event(Kind.ORDER_CREATED, r.sagaId, r.partition, r.order, null);
        r.note(now, "published ORDER_CREATED -> RESERVING");
        sagas.put(r.sagaId, r);
        bus.publish(r.lastEvent.topic(), r.lastEvent);
        arm(r);
    }

    private void onEvent(Message ev) {
        SagaRecord r = sagas.get(ev.sagaId());
        if (r == null || r.state.terminal()) {
            staleEvents++;
            return;
        }
        SagaState next = stateAfter(ev.kind());
        if (next.rank() <= r.state.rank()) {
            staleEvents++;
            return;
        }
        long now = scheduler.now();
        r.state = next;
        r.lastEvent = ev;
        r.attempts = 0;
        r.stepStartedAt = now;
        r.updatedAt = now;
        r.stuck = false;
        r.note(now, ev.kind() + (ev.reason() == null ? "" : " (" + ev.reason() + ")") + " -> " + next);
        if (next.terminal()) {
            r.endedAt = now;
            Timer t = timers.remove(r.sagaId);
            if (t != null) {
                t.cancel();
            }
            if (next == SagaState.COMPLETED) {
                orders.approve(r.order.orderId());
            } else {
                r.reason = ev.kind() == Kind.INVENTORY_RELEASED ? "card declined" : ev.reason();
                orders.reject(r.order.orderId(), r.reason);
            }
            onTerminal.accept(r);
        } else {
            arm(r);
        }
    }

    private static SagaState stateAfter(Kind k) {
        return switch (k) {
            case INVENTORY_RESERVED -> SagaState.CHARGING;
            case INVENTORY_REJECTED, INVENTORY_RELEASED -> SagaState.COMPENSATED;
            case PAYMENT_CHARGED -> SagaState.SHIPPING;
            case PAYMENT_DECLINED -> SagaState.COMPENSATING;
            case SHIPPING_BOOKED -> SagaState.COMMITTING;
            case RESERVATION_COMMITTED -> SagaState.COMPLETED;
            default -> throw new IllegalArgumentException("not a reply event: " + k);
        };
    }

    private void arm(SagaRecord r) {
        Timer old = timers.remove(r.sagaId);
        if (old != null) {
            old.cancel();
        }
        long wait = config.stepTimeout.get(r.state.step());
        if (r.attempts > 0) {
            wait += config.retry.backoff(r.attempts, rng);
        }
        String sagaId = r.sagaId;
        int attempts = r.attempts;
        SagaState state = r.state;
        timers.put(sagaId, scheduler.schedule(wait, () -> stalled(sagaId, state, attempts)));
    }

    private void stalled(String sagaId, SagaState state, int attempts) {
        SagaRecord r = sagas.get(sagaId);
        if (r == null || r.state != state || r.attempts != attempts) {
            return;
        }
        long now = scheduler.now();
        r.attempts++;
        republished++;
        r.note(now, "no progress: re-published " + r.lastEvent.kind() + " (attempt " + r.attempts + ")");
        if (!r.stuck && now - r.stepStartedAt > config.stuckAfter) {
            r.stuck = true;
            stuckFlagged++;
            r.note(now, "flagged STUCK: " + r.state + " for " + (now - r.stepStartedAt) / 1_000_000 + " s");
            events.event(sagaId, "saga stuck", "state", r.state.name(), "attempts", r.attempts);
        }
        bus.publish(r.lastEvent.topic(), r.lastEvent);
        arm(r);
    }

    /**
     * @param sagaId saga
     * @return a copy of the tracker's row, or null
     */
    public SagaRecord get(String sagaId) {
        SagaRecord r = sagas.get(sagaId);
        return r == null ? null : r.copy();
    }

    /** @return every saga (live view, do not modify) */
    public Collection<SagaRecord> all() {
        return sagas.values();
    }

    /** @return sagas not yet ended */
    public int openCount() {
        int n = 0;
        for (SagaRecord r : sagas.values()) {
            if (!r.state.terminal()) {
                n++;
            }
        }
        return n;
    }

    /** @return events re-published because a saga made no progress */
    public long republished() {
        return republished;
    }

    /** @return events ignored as duplicate or out of order */
    public long staleEvents() {
        return staleEvents;
    }

    /** @return sagas flagged stuck */
    public long stuckFlagged() {
        return stuckFlagged;
    }
}
