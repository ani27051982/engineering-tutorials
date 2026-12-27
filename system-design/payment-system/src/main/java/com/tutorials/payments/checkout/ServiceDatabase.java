package com.tutorials.payments.checkout;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * One service's own database, reduced to what the outbox pattern needs: a local
 * transaction, an <b>outbox</b> table and an <b>inbox</b> table.
 *
 * <p>The <b>transactional outbox</b>: a service never publishes to the message bus
 * directly. It writes the message into its own outbox table <em>in the same local
 * transaction</em> as the state change that caused it, so the two commit together or not
 * at all. A separate relay later reads unsent rows and publishes them. The "dual write"
 * this replaces (commit, then publish) loses the message when the process dies between the
 * two steps, or sends a message about a change that was rolled back.
 *
 * <p>The <b>inbox</b> (idempotent consumer): the relay can publish a row twice (it crashed
 * after publishing and before marking the row sent), so delivery is at-least-once. A
 * consumer records each message id it has handled in the same transaction as the handler's
 * effects, and skips an id it has seen.
 *
 * <p>Here a transaction is a lock: messages staged with {@link Tx#send} are appended to the
 * outbox only when the work returns normally. Work that throws commits no message and no
 * inbox entry, so the redelivery is handled again instead of being skipped as a copy;
 * handlers make their checks first and change state last, so a throw also leaves state
 * unchanged.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceDatabase {

    /** One outbox row. */
    static final class OutboxRow {
        final Message message;
        boolean sent;

        OutboxRow(Message message) {
            this.message = message;
        }
    }

    /** The handle a transaction's work receives. */
    public final class Tx {
        private final List<Message> staged = new ArrayList<>();
        private final List<String> received = new ArrayList<>();

        private Tx() {
        }

        /**
         * Stages a message for the outbox; it is written only if the transaction commits.
         *
         * @param type    message type
         * @param orderId the saga
         * @param data    payload
         * @return the message (with its id)
         */
        public Message send(String type, String orderId, Map<String, Object> data) {
            Message m = new Message(name + "-" + (++sequence), type, orderId, new LinkedHashMap<>(data));
            staged.add(m);
            return m;
        }

        /**
         * Records that this database's service handled {@code message}, if the transaction
         * commits.
         *
         * @param message an incoming message
         * @return true the first time, false for a redelivery (skip it)
         */
        public boolean firstDelivery(Message message) {
            if (!inbox.add(message.id())) {
                duplicates++;
                return false;
            }
            received.add(message.id());
            return true;
        }
    }

    private final String name;
    private final ReentrantLock lock = new ReentrantLock();
    private final List<OutboxRow> outbox = new ArrayList<>();
    private final Set<String> inbox = new HashSet<>();
    private long sequence;
    private long duplicates;

    /** @param name the service's name, used as the message id prefix */
    public ServiceDatabase(String name) {
        this.name = name;
    }

    /** @return the service's name */
    public String name() {
        return name;
    }

    /**
     * Runs {@code work} as one local transaction.
     *
     * @param work the work
     * @param <T>  its result
     * @return the work's result
     */
    public <T> T transaction(Function<Tx, T> work) {
        lock.lock();
        try {
            Tx tx = new Tx();
            T result;
            try {
                result = work.apply(tx);
            } catch (RuntimeException | Error rolledBack) {
                tx.received.forEach(inbox::remove);
                throw rolledBack;
            }
            for (Message m : tx.staged) {
                outbox.add(new OutboxRow(m));
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    /** @return unsent outbox messages, oldest first */
    public List<Message> unsent() {
        lock.lock();
        try {
            List<Message> out = new ArrayList<>();
            for (OutboxRow r : outbox) {
                if (!r.sent) {
                    out.add(r.message);
                }
            }
            return out;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Marks an outbox row as published.
     *
     * @param messageId the row's message id
     */
    public void markSent(String messageId) {
        lock.lock();
        try {
            for (OutboxRow r : outbox) {
                if (r.message.id().equals(messageId)) {
                    r.sent = true;
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** @return outbox rows not yet published (the relay's backlog) */
    public int pending() {
        return unsent().size();
    }

    /** @return every message ever written to the outbox, oldest first */
    public List<Message> outboxHistory() {
        lock.lock();
        try {
            return outbox.stream().map(r -> r.message).toList();
        } finally {
            lock.unlock();
        }
    }

    /** @return redelivered messages the inbox skipped */
    public long duplicatesSkipped() {
        lock.lock();
        try {
            return duplicates;
        } finally {
            lock.unlock();
        }
    }
}
