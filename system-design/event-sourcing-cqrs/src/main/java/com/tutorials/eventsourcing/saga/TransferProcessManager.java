package com.tutorials.eventsourcing.saga;

import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.domain.TransferDebited;
import com.tutorials.eventsourcing.domain.TransferRefunded;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A process manager (saga) for money transfers between two account aggregates.
 *
 * <p>One aggregate is one consistency boundary, so a transfer cannot be one atomic
 * append: the source and target are different streams, possibly in different partitions.
 * Instead the transfer is a sequence of local steps, each atomic in one aggregate, driven
 * by events:
 * <pre>
 *   start          -> DebitForTransfer(source)    REQUESTED
 *   TransferDebited   -> CreditForTransfer(target) DEBITED
 *   TransferCredited  -> done                      COMPLETED
 *   credit rejected   -> RefundTransfer(source)    COMPENSATING   (compensation)
 *   TransferRefunded  -> done                      COMPENSATED
 * </pre>
 * Between the debit and the credit the money is in neither account's balance. That
 * window is visible to readers, which is the price of not locking two aggregates.
 *
 * <p>Reliability rules this class follows:
 * <ul>
 *   <li><b>At-least-once in, idempotent out.</b> Events arrive through a
 *       {@code CatchUpSubscription}, so the same event can come twice; every command
 *       carries the transfer id and the account ignores a step it already applied.</li>
 *   <li><b>Send, then save.</b> The command is sent before the new state is stored: a
 *       crash in between makes the manager send it again (harmless, see above). Saving
 *       first would lose the command for good.</li>
 *   <li><b>Transient failures retry with backoff; business rejections compensate.</b> A
 *       credit that times out is retried by {@link #tick} after 1, 2, 4... retry delays;
 *       after {@code maxCreditAttempts} the transfer is compensated. A credit rejected by
 *       a rule (target account does not exist) compensates at once.</li>
 *   <li><b>Only forward.</b> Each status moves one way; a late or repeated event that does
 *       not fit the current status is ignored.</li>
 * </ul>
 *
 * <p>The state map is the manager's durable storage (a table in production); a restarted
 * manager is given the same map.
 *
 * @author Animesh Kumar Dubey
 */
public final class TransferProcessManager implements Consumer<StoredEvent> {

    /** Where a transfer stands. */
    public enum Status {
        /** The debit was sent. */
        REQUESTED,
        /** The source was debited; the credit was sent or is waiting for a retry. */
        DEBITED,
        /** The target was credited. Final. */
        COMPLETED,
        /** The credit failed; the refund was sent or is waiting for a retry. */
        COMPENSATING,
        /** The source got its money back. Final. */
        COMPENSATED,
        /** The debit was rejected, nothing moved. Final. */
        FAILED
    }

    /**
     * The state of one transfer.
     *
     * @param id            transfer id
     * @param from          source account
     * @param to            target account
     * @param amountCents   amount
     * @param status        where it stands
     * @param attempts      failed attempts of the current step
     * @param nextAttemptAt when {@link #tick} should retry the current step, or null
     * @param reason        why it failed or was compensated, or null
     */
    public record Transfer(String id, String from, String to, long amountCents, Status status, int attempts,
                           Instant nextAttemptAt, String reason) {

        Transfer with(Status s, int a, Instant next, String why) {
            return new Transfer(id, from, to, amountCents, s, a, next, why);
        }
    }

    private final Map<String, Transfer> transfers;
    private final Function<Command, CommandResult> commands;
    private final Clock clock;
    private final int maxCreditAttempts;
    private final Duration retryDelay;
    private final List<String> journal = new ArrayList<>();

    /**
     * Creates a manager.
     *
     * @param transfers         durable state, shared with a restarted manager
     * @param commands          how commands are sent (usually {@code CommandHandler::handle})
     * @param clock             time for retry deadlines
     * @param maxCreditAttempts transient credit failures tolerated before compensating
     * @param retryDelay        first retry delay; doubles on each attempt
     */
    public TransferProcessManager(Map<String, Transfer> transfers, Function<Command, CommandResult> commands,
                                  Clock clock, int maxCreditAttempts, Duration retryDelay) {
        if (maxCreditAttempts < 1) {
            throw new IllegalArgumentException("maxCreditAttempts must be at least 1");
        }
        this.transfers = Objects.requireNonNull(transfers, "transfers");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxCreditAttempts = maxCreditAttempts;
        this.retryDelay = Objects.requireNonNull(retryDelay, "retryDelay");
    }

    /**
     * Starts a transfer by debiting the source. Starting the same id again returns the
     * existing transfer.
     *
     * @param id          transfer id (the client's idempotency key)
     * @param from        source account
     * @param to          target account
     * @param amountCents amount
     * @return the transfer's state
     */
    public synchronized Transfer start(String id, String from, String to, long amountCents) {
        Transfer existing = transfers.get(id);
        if (existing != null) {
            return existing;
        }
        Transfer t = new Transfer(id, from, to, amountCents, Status.REQUESTED, 0, null, null);
        try {
            commands.apply(new Command.DebitForTransfer(from, id, to, amountCents));
            note(id, "debit " + from + " " + amountCents);
        } catch (DomainException rejected) {
            t = t.with(Status.FAILED, 0, null, rejected.reason().name());
            note(id, "debit rejected: " + rejected.reason());
        }
        transfers.put(id, t);
        return t;
    }

    /**
     * Reacts to one event of the global stream (called by a subscription, at least once).
     *
     * @param stored the event
     */
    @Override
    public synchronized void accept(StoredEvent stored) {
        switch (stored.event()) {
            case TransferDebited e -> {
                Transfer t = transfers.get(e.transferId());
                if (t != null && t.status() == Status.REQUESTED) {
                    note(t.id(), "saw TransferDebited at position " + stored.globalPosition());
                    sendCredit(t.with(Status.DEBITED, 0, null, null));
                }
            }
            case TransferCredited e -> {
                Transfer t = transfers.get(e.transferId());
                if (t != null && t.status() == Status.DEBITED) {
                    transfers.put(t.id(), t.with(Status.COMPLETED, 0, null, null));
                    note(t.id(), "saw TransferCredited: completed");
                }
            }
            case TransferRefunded e -> {
                Transfer t = transfers.get(e.transferId());
                if (t != null && t.status() == Status.COMPENSATING) {
                    transfers.put(t.id(), t.with(Status.COMPENSATED, 0, null, t.reason()));
                    note(t.id(), "saw TransferRefunded: compensated");
                }
            }
            default -> {
                // Deposits, withdrawals and openings are not this manager's business.
            }
        }
    }

    /** Retries every step whose retry time has come (call it periodically). */
    public synchronized void tick() {
        Instant now = clock.instant();
        for (Transfer t : transfers.values().stream().sorted((a, b) -> a.id().compareTo(b.id())).toList()) {
            if (t.nextAttemptAt() == null || now.isBefore(t.nextAttemptAt())) {
                continue;
            }
            if (t.status() == Status.DEBITED) {
                sendCredit(t);
            } else if (t.status() == Status.COMPENSATING) {
                sendRefund(t, t.reason());
            }
        }
    }

    private void sendCredit(Transfer t) {
        try {
            commands.apply(new Command.CreditForTransfer(t.to(), t.id(), t.from(), t.amountCents()));
            transfers.put(t.id(), t.with(Status.DEBITED, t.attempts(), null, null));
            note(t.id(), "credit " + t.to() + " " + t.amountCents());
        } catch (DomainException rejected) {
            note(t.id(), "credit rejected: " + rejected.reason());
            sendRefund(t, "credit rejected: " + rejected.reason());
        } catch (RuntimeException transientFailure) {
            int attempts = t.attempts() + 1;
            note(t.id(), "credit attempt " + attempts + " failed: " + transientFailure.getMessage());
            if (attempts >= maxCreditAttempts) {
                sendRefund(t, "credit failed " + attempts + " times");
            } else {
                Instant next = clock.instant().plus(retryDelay.multipliedBy(1L << (attempts - 1)));
                transfers.put(t.id(), t.with(Status.DEBITED, attempts, next, null));
            }
        }
    }

    private void sendRefund(Transfer t, String reason) {
        try {
            commands.apply(new Command.RefundTransfer(t.from(), t.id(), t.amountCents()));
            transfers.put(t.id(), t.with(Status.COMPENSATING, 0, null, reason));
            note(t.id(), "refund " + t.from() + " " + t.amountCents());
        } catch (RuntimeException failure) {
            // The refund must eventually happen: keep retrying it from tick().
            transfers.put(t.id(), t.with(Status.COMPENSATING, t.attempts() + 1,
                    clock.instant().plus(retryDelay), reason));
            note(t.id(), "refund failed, will retry: " + failure.getMessage());
        }
    }

    private void note(String id, String what) {
        journal.add(id + ": " + what);
    }

    /**
     * @param id transfer id
     * @return its state, or null if unknown
     */
    public synchronized Transfer get(String id) {
        return transfers.get(id);
    }

    /** @return what this instance did, in order (for tests, logs and the golden file) */
    public synchronized List<String> journal() {
        return List.copyOf(journal);
    }
}
