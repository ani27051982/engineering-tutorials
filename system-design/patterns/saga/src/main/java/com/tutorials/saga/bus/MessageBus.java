package com.tutorials.saga.bus;

import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * An in-process message bus that behaves like a real one on a bad day: every delivery can
 * be <b>dropped</b>, <b>duplicated</b>, <b>delayed</b> and, because each copy gets its own
 * random delay, <b>reordered</b>. It promises nothing, not even at-least-once; the saga
 * code has to cope.
 *
 * <p>A topic has subscribers; {@link #publish} gives each subscriber its own copy, each
 * with its own fate. Delays are {@code min + lognormal(median, sigma)}, capped. All
 * randomness comes from one seeded generator, so a run is repeatable.
 *
 * <p>Tests and worked examples can also script faults ("drop the first reply to the charge
 * command"), see {@link #script}.
 *
 * @author Animesh Kumar Dubey
 */
public final class MessageBus {

    /** What a scripted rule does to a matching delivery. */
    public enum Action {
        /** Lose it. */
        DROP,
        /** Deliver it twice. */
        DUPLICATE,
        /** Add {@code extraMicros} to its delay. */
        DELAY
    }

    /** Observer of every delivery, for traces in the worked examples. */
    public interface Listener {
        /**
         * @param event  {@code send}, {@code deliver}, {@code drop} or {@code duplicate}
         * @param to     the subscriber this copy is for (the topic name for commands and replies)
         * @param m      the message
         * @param atTime virtual time in microseconds
         */
        void on(String event, String to, Message m, long atTime);
    }

    private static final class Rule {
        final Predicate<Message> when;
        final Action action;
        final long extraMicros;
        int remaining;

        Rule(Predicate<Message> when, Action action, long extraMicros, int remaining) {
            this.when = when;
            this.action = action;
            this.extraMicros = extraMicros;
            this.remaining = remaining;
        }
    }

    private final Scheduler scheduler;
    private final SagaConfig config;
    private final SplittableRandom rng;
    private record Sub(String name, Consumer<Message> handler) {
    }

    private final Map<String, List<Sub>> subscribers = new HashMap<>();
    private final List<Rule> rules = new ArrayList<>();
    private final Map<String, Integer> deliveriesBySaga = new HashMap<>();
    private final Map<String, Long> deliveriesByKind = new LinkedHashMap<>();
    private Listener listener;
    private long sent;
    private long delivered;
    private long dropped;
    private long duplicated;

    /**
     * @param scheduler the clock
     * @param config    fault rates and delays (read on every send, so they can change at run time)
     * @param rng       seeded random source
     */
    public MessageBus(Scheduler scheduler, SagaConfig config, SplittableRandom rng) {
        this.scheduler = scheduler;
        this.config = config;
        this.rng = rng;
    }

    /**
     * Adds a subscriber to a topic.
     *
     * @param topic   topic name
     * @param handler called once per delivered copy
     */
    public void subscribe(String topic, Consumer<Message> handler) {
        subscribe(topic, topic, handler);
    }

    /**
     * Adds a named subscriber to a topic (the name shows up in traces).
     *
     * @param topic      topic name
     * @param subscriber subscriber name
     * @param handler    called once per delivered copy
     */
    public void subscribe(String topic, String subscriber, Consumer<Message> handler) {
        subscribers.computeIfAbsent(topic, t -> new ArrayList<>()).add(new Sub(subscriber, handler));
    }

    /**
     * Sends a message to every subscriber of a topic, each copy with its own faults.
     *
     * @param topic topic name
     * @param m     message
     */
    public void publish(String topic, Message m) {
        for (Sub sub : subscribers.getOrDefault(topic, List.of())) {
            deliver(sub.name(), m, sub.handler());
        }
    }

    private void deliver(String topic, Message m, Consumer<Message> handler) {
        sent++;
        notify("send", topic, m);
        long extra = 0;
        boolean dup = false;
        for (Rule r : rules) {
            if (r.remaining > 0 && r.when.test(m)) {
                r.remaining--;
                switch (r.action) {
                    case DROP -> {
                        dropped++;
                        notify("drop", topic, m);
                        return;
                    }
                    case DUPLICATE -> dup = true;
                    case DELAY -> extra += r.extraMicros;
                    default -> throw new IllegalStateException();
                }
            }
        }
        if (config.drop > 0 && rng.nextDouble() < config.drop) {
            dropped++;
            notify("drop", topic, m);
            return;
        }
        if (dup || (config.duplicate > 0 && rng.nextDouble() < config.duplicate)) {
            duplicated++;
            notify("duplicate", topic, m);
            schedule(topic, m, handler, delay() + extra);
        }
        schedule(topic, m, handler, delay() + extra);
    }

    private void schedule(String topic, Message m, Consumer<Message> handler, long delay) {
        scheduler.schedule(delay, () -> {
            delivered++;
            deliveriesBySaga.merge(m.sagaId(), 1, Integer::sum);
            deliveriesByKind.merge(m.kind().name(), 1L, Long::sum);
            notify("deliver", topic, m);
            handler.accept(m);
        });
    }

    private long delay() {
        long d = config.minDelay;
        if (config.delaySigma > 0) {
            d += Math.round(config.medianDelay * Math.exp(config.delaySigma * rng.nextGaussian()));
        } else {
            d += config.medianDelay;
        }
        return Math.min(d, config.maxDelay);
    }

    private void notify(String event, String topic, Message m) {
        if (listener != null) {
            listener.on(event, topic, m, scheduler.now());
        }
    }

    /**
     * Scripts a fault for the next matching deliveries.
     *
     * @param when        which deliveries
     * @param action      what to do
     * @param extraMicros extra delay for {@link Action#DELAY}
     * @param times       how many matching deliveries it applies to
     */
    public void script(Predicate<Message> when, Action action, long extraMicros, int times) {
        rules.add(new Rule(when, action, extraMicros, times));
    }

    /** @param l observer of every send, delivery, drop and duplicate (null to remove) */
    public void listener(Listener l) {
        this.listener = l;
    }

    /** @return deliveries attempted (each subscriber's copy counts once) */
    public long sent() {
        return sent;
    }

    /** @return copies handed to a handler, duplicates included */
    public long delivered() {
        return delivered;
    }

    /** @return copies lost */
    public long dropped() {
        return dropped;
    }

    /** @return copies delivered twice */
    public long duplicated() {
        return duplicated;
    }

    /**
     * @param sagaId saga
     * @return messages delivered for it
     */
    public int deliveriesFor(String sagaId) {
        return deliveriesBySaga.getOrDefault(sagaId, 0);
    }

    /** @return deliveries per message kind */
    public Map<String, Long> deliveriesByKind() {
        return deliveriesByKind;
    }
}
