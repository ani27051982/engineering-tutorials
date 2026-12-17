package com.tutorials.saga.participants;

import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.Outcome;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Predicate;

/**
 * A service that takes part in sagas, in either style.
 *
 * <ul>
 *   <li><b>Orchestration</b>: {@link #onCommand} runs one local transaction and sends a
 *       {@code REPLY} to the topic {@code orchestrator}.</li>
 *   <li><b>Choreography</b>: {@link #onEvent} reacts to another service's event and
 *       publishes its own event.</li>
 * </ul>
 *
 * <p><b>Idempotent by message id.</b> The bus duplicates messages and orchestrators retry
 * with the same id, so the participant keeps an inbox: message id to the messages it sent
 * in answer. A second copy is not executed again; its first answer is sent again (not
 * ignored: the first answer may be the copy that was lost). In a real service the inbox row
 * is written in the same database transaction as the effect, and kept for longer than the
 * bus can redeliver (days).
 *
 * <p><b>Transient failures</b> ("unavailable, try again") change nothing and are not
 * remembered, so the retry runs for real. In orchestration the reply says so and the
 * orchestrator retries; in choreography nobody is waiting for an answer, so the participant
 * retries the event itself after a jittered back-off.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class Participant {

    /** Replies to commands go to this topic. */
    public static final String ORCHESTRATOR = "orchestrator";

    /**
     * One message to send.
     *
     * @param topic   topic
     * @param message message
     */
    public record Outgoing(String topic, Message message) {
    }

    /**
     * Result of one local transaction.
     *
     * @param outcome OK or REJECTED
     * @param reason  why
     */
    public record Result(Outcome outcome, String reason) {
    }

    /** Topic and name of the participant. */
    protected final String name;
    /** The clock. */
    protected final Scheduler scheduler;
    /** The bus. */
    protected final MessageBus bus;
    /** Fault rates and switches. */
    protected final SagaConfig config;
    /** Seeded random source. */
    protected final SplittableRandom rng;
    private final Map<String, List<Outgoing>> inbox = new HashMap<>();
    private final Map<String, Integer> localRetries = new HashMap<>();
    private final List<Object[]> scripted = new java.util.ArrayList<>();
    private long executed;
    private long duplicatesSkipped;
    private long transientFailures;

    /**
     * @param name      topic and name
     * @param scheduler clock
     * @param bus       bus
     * @param config    faults and switches
     * @param rng       random source
     */
    protected Participant(String name, Scheduler scheduler, MessageBus bus, SagaConfig config,
                          SplittableRandom rng) {
        this.name = name;
        this.scheduler = scheduler;
        this.bus = bus;
        this.config = config;
        this.rng = rng;
        bus.subscribe(name, this::onCommand);
    }

    /**
     * Handles a command from an orchestrator.
     *
     * @param cmd the command
     */
    public final void onCommand(Message cmd) {
        if (replayed(cmd)) {
            return;
        }
        String down = unavailable(cmd);
        if (down != null) {
            transientFailures++;
            emit(List.of(new Outgoing(ORCHESTRATOR, Message.reply(cmd, Outcome.UNAVAILABLE, down))));
            return;
        }
        Message reply = execute(cmd);
        executed++;
        List<Outgoing> out = List.of(new Outgoing(ORCHESTRATOR, reply));
        inbox.put(cmd.id(), out);
        emit(out);
    }

    /**
     * Handles a choreography event.
     *
     * @param ev the event
     */
    public final void onEvent(Message ev) {
        if (localRetries.containsKey(ev.id())) {
            // A copy of an event this service is already retrying (re-published by the
            // tracker, or duplicated by the bus): one retry loop per event is enough.
            duplicatesSkipped++;
            return;
        }
        attempt(ev);
    }

    private void attempt(Message ev) {
        if (replayed(ev)) {
            localRetries.remove(ev.id());
            return;
        }
        String down = unavailable(ev);
        if (down != null) {
            transientFailures++;
            int n = localRetries.merge(ev.id(), 1, Integer::sum);
            scheduler.schedule(config.retry.backoff(n, rng), () -> attempt(ev));
            return;
        }
        localRetries.remove(ev.id());
        List<Outgoing> out = react(ev);
        executed++;
        inbox.put(ev.id(), out);
        emit(out);
    }

    private boolean replayed(Message m) {
        if (!config.dedupe) {
            return false;
        }
        List<Outgoing> first = inbox.get(m.id());
        if (first == null) {
            return false;
        }
        duplicatesSkipped++;
        emit(first);
        return true;
    }

    private void emit(List<Outgoing> out) {
        if (out.isEmpty()) {
            return;
        }
        scheduler.schedule(serviceTime(), () -> out.forEach(o -> bus.publish(o.topic(), o.message())));
    }

    private long serviceTime() {
        long median = medianServiceMicros();
        if (config.serviceSigma <= 0) {
            return median;
        }
        return Math.round(median * Math.exp(config.serviceSigma * rng.nextGaussian()));
    }

    /**
     * @param m the message about to be handled
     * @return why the service cannot handle it now, or null when it can
     */
    protected String unavailable(Message m) {
        for (Object[] rule : scripted) {
            @SuppressWarnings("unchecked")
            Predicate<Message> when = (Predicate<Message>) rule[0];
            int[] left = (int[]) rule[1];
            if (left[0] > 0 && when.test(m)) {
                left[0]--;
                return name + " unavailable (scripted)";
            }
        }
        double rate = transientRate();
        return rate > 0 && rng.nextDouble() < rate ? name + " unavailable" : null;
    }

    /**
     * Runs the local transaction for a command.
     *
     * @param cmd command
     * @return the reply
     */
    protected abstract Message execute(Message cmd);

    /**
     * Runs the local transaction for an event.
     *
     * @param ev event
     * @return the events to publish (may be empty)
     */
    protected abstract List<Outgoing> react(Message ev);

    /** @return probability of a transient failure per message */
    protected abstract double transientRate();

    /** @return median time to handle one message */
    protected abstract long medianServiceMicros();

    /**
     * Subscribes this participant to choreography events.
     *
     * @param topics event topics
     */
    protected final void listen(String... topics) {
        for (String t : topics) {
            bus.subscribe(t, name, this::onEvent);
        }
    }

    /**
     * Makes the next matching messages fail with "unavailable" (for tests and examples).
     *
     * @param when  which messages
     * @param times how many
     */
    public void scriptUnavailable(Predicate<Message> when, int times) {
        scripted.add(new Object[] {when, new int[] {times}});
    }

    /** @return the participant's name */
    public String name() {
        return name;
    }

    /** @return local transactions executed */
    public long executed() {
        return executed;
    }

    /** @return duplicate messages answered from the inbox instead of executed */
    public long duplicatesSkipped() {
        return duplicatesSkipped;
    }

    /** @return transient failures returned or retried */
    public long transientFailures() {
        return transientFailures;
    }
}
