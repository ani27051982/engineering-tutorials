package com.tutorials.outbox.consumer;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import java.util.HashMap;
import java.util.Map;

/**
 * The consumer this lesson warns against: it applies every message it receives, with no
 * inbox and no sequence check. Fed the same deliveries as {@link InboxConsumer}, it shows
 * what at-least-once delivery does to an effect that is not idempotent: every duplicate is
 * applied again (a second e-mail, a second loyalty credit) and an early message is applied
 * before its predecessor (a SHIPPED order later overwritten by PAID).
 *
 * @author Animesh Kumar Dubey
 */
public final class NaiveConsumer {

    private final Map<Integer, Long> offsets = new HashMap<>();
    private final Map<String, Long> seen = new HashMap<>();
    private final Map<String, Long> lastSeq = new HashMap<>();
    private long applied;
    private long duplicateApplies;
    private long outOfOrderApplies;

    /**
     * Applies one message blindly.
     *
     * @param m the message
     */
    public synchronized void handle(Message m) {
        applied++;
        if (seen.merge(m.aggregateId() + "#" + m.aggregateSeq(), 1L, Long::sum) > 1) {
            duplicateApplies++;
        }
        long prev = lastSeq.getOrDefault(m.aggregateId(), 0L);
        if (m.aggregateSeq() != prev + 1 && m.aggregateSeq() > prev) {
            outOfOrderApplies++; // applied before its predecessor
        } else if (m.aggregateSeq() < prev && seen.get(m.aggregateId() + "#" + m.aggregateSeq()) == 1) {
            outOfOrderApplies++; // a late predecessor overwrites newer state
        }
        lastSeq.put(m.aggregateId(), m.aggregateSeq());
    }

    /**
     * Reads everything new from every partition (same order as the broker stores it).
     *
     * @param broker the broker
     */
    public synchronized void drain(MessageBroker broker) {
        for (int p = 0; p < broker.partitions(); p++) {
            long offset = offsets.getOrDefault(p, 0L);
            for (Message m : broker.fetch(p, offset, Integer.MAX_VALUE)) {
                handle(m);
                offset++;
            }
            offsets.put(p, offset);
        }
    }

    /** @return messages applied */
    public synchronized long applied() {
        return applied;
    }

    /** @return the same (aggregate, sequence) applied more than once */
    public synchronized long duplicateApplies() {
        return duplicateApplies;
    }

    /** @return effects applied out of order */
    public synchronized long outOfOrderApplies() {
        return outOfOrderApplies;
    }
}
