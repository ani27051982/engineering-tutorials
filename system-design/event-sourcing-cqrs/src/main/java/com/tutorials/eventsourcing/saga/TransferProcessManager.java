package com.tutorials.eventsourcing.saga;

import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.TransferCreditCancelled;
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
 *   start                   -> DebitForTransfer(source)   REQUESTED
 *   TransferDebited         -> CreditForTransfer(target)  DEBITED
 *   TransferCredited        -> done                       COMPLETED
 *   credit rejected or given up -> CancelCredit(target)   CANCELLING
 *   TransferCreditCancelled -> RefundTransfer(source)     COMPENSATING  (compensation)
 *   TransferRefunded        -> done                       COMPENSATED
 * </pre>
 * Between the debit and the credit the money is in neither account's balance. That
 * window is visible to readers, which is the price of not locking two aggregates.
 *
 * <p>Reliability rules this class follows. Together they keep one invariant: for every
 * debit there is, in the end, exactly one credit or one refund.
 * <ul>
 *   <li><b>At-least-once in, idempotent out.</b> Events arrive through a
 *       {@code CatchUpSubscription}, so the same event can come twice; every command
 *       carries the transfer id and the account ignores a step it already applied.</li>
 *   <li><b>A timeout is not a "no".</b> The step may have been written and only its answer
 *       lost. So a debit without an answer is sent again, never forgotten, and a credit
 *       without an answer is never followed by a refund directly: the manager first writes
 *       {@code TransferCreditCancelled} to the target. That stream holds either the credit
 *       or the cancellation, whichever was appended first, and the manager follows the event
 *       it gets to see.</li>
 *   <li><b>Save the request before the first send; after that, send, then save.</b> No event
 *       reminds the manager of a transfer whose debit was never written, so {@link #start}
 *       stores it first. Every later step follows from an event or a stored retry time: a
 *       crash between send and save makes the manager send again, which is harmless.</li>
 *   <li><b>Transient failures retry with backoff; business rejections compensate.</b> A
 *       step that times out is retried by {@link #tick} after 1, 2, 4... retry delays (at
 *       most 64). A credit is given up after {@code maxCreditAttempts}, or at once when a
 *       rule rejects it (the target account does not exist). Debit, cancellation and refund
 *       are retried until they get an answer.</li>
 *   <li><b>Only forward.</b> Each status moves one way; a late or repeated event that does
 *       not fit the current status is ignored.</li>
 * </ul>
 *
 * <p>The state map is the manager's durable storage (a table in production); a restarted
 * manager is given the same map. It is also only a view of the event log: a manager with an
 * empty map whose subscription starts at position 0 sees every debit again, repeats steps the
 * accounts ignore, and ends in the same state. Only a transfer whose debit was never written
 * is missing then, and that one moved no money.
 *
 * @author Animesh Kumar Dubey
 */
public final class TransferProcessManager implements Consumer<StoredEvent> {

    /** Where a transfer stands. */
    public enum Status {
        /** The debit was sent or is waiting for a retry. */
        REQUESTED,
        /** The source was debited; the credit was sent or is waiting for a retry. */
        DEBITED,
        /** The target was credited. Final. */
        COMPLETED,
        /** The credit was given up; its cancellation was sent to the target or is waiting for a retry. */
        CANCELLING,
        /** The credit can no longer happen; the refund was sent or is waiting for a retry. */
        COMPENSATING,
        /** The source got its money back. Final. */
        COMPENSATED,
        /** The debit was rejected, nothing moved. Final, unless an earlier debit still arrives: that is given back. */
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
     * @param maxCreditAttempts credit attempts without an answer before the credit is given up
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
     * Starts a transfer by debiting the source. Starting the same transfer again returns
     * the existing one. If the debit gets no answer the transfer stays {@code REQUESTED} and
     * {@link #tick} sends the debit again.
     *
     * @param id          transfer id (the client's idempotency key): one id, one transfer, for ever
     * @param from        source account
     * @param to          target account
     * @param amountCents amount
     * @return the transfer's state
     * @throws IllegalArgumentException if the id already belongs to a different transfer
     */
    public synchronized Transfer start(String id, String from, String to, long amountCents) {
        Transfer existing = transfers.get(id);
        if (existing != null) {
            if (!existing.from().equals(from) || !existing.to().equals(to) || existing.amountCents() != amountCents) {
                throw new IllegalArgumentException("transfer id " + id + " was already used for another transfer");
            }
            return existing;
        }
        Transfer t = new Transfer(id, from, to, amountCents, Status.REQUESTED, 0,
                clock.instant().plus(retryDelay), null);
        transfers.put(id, t); // before the send: if this process dies now, tick() sends the debit
        sendDebit(t);
        return transfers.get(id);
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
                if (t == null) {
                    // The state was lost: the event has everything that is needed to go on.
                    t = new Transfer(e.transferId(), e.accountId(), e.toAccountId(), e.amountCents(),
                            Status.REQUESTED, 0, null, null);
                }
                if (t.status() == Status.REQUESTED) {
                    note(t.id(), "saw TransferDebited at position " + stored.globalPosition());
                    sendCredit(t.with(Status.DEBITED, 0, null, null));
                } else if (t.status() == Status.FAILED) {
                    // A debit sent earlier arrived after a later one was refused. The client
                    // was told "failed", so the money goes back.
                    sendCancel(t, "debited after it had failed");
                }
            }
            case TransferCredited e -> {
                Transfer t = transfers.get(e.transferId());
                if (inFlight(t)) {
                    transfers.put(t.id(), t.with(Status.COMPLETED, 0, null, null));
                    note(t.id(), "saw TransferCredited: completed");
                }
            }
            case TransferCreditCancelled e -> {
                Transfer t = transfers.get(e.transferId());
                if (inFlight(t) && t.status() != Status.COMPENSATING) {
                    note(t.id(), "saw TransferCreditCancelled at position " + stored.globalPosition());
                    sendRefund(t.with(Status.COMPENSATING, 0, null, e.reason()));
                }
            }
            case TransferRefunded e -> {
                Transfer t = transfers.get(e.transferId());
                if (inFlight(t)) {
                    transfers.put(t.id(), t.with(Status.COMPENSATED, 0, null, t.reason()));
                    note(t.id(), "saw TransferRefunded: compensated");
                }
            }
            default -> {
                // Deposits, withdrawals and openings are not this manager's business.
            }
        }
    }

    private static boolean inFlight(Transfer t) {
        return t != null && switch (t.status()) {
            case REQUESTED, DEBITED, CANCELLING, COMPENSATING -> true;
            case COMPLETED, COMPENSATED, FAILED -> false;
        };
    }

    /** Retries every step whose retry time has come (call it periodically). */
    public synchronized void tick() {
        Instant now = clock.instant();
        for (Transfer t : transfers.values().stream().sorted((a, b) -> a.id().compareTo(b.id())).toList()) {
            if (t.nextAttemptAt() == null || now.isBefore(t.nextAttemptAt())) {
                continue;
            }
            switch (t.status()) {
                case REQUESTED -> sendDebit(t);
                case DEBITED -> sendCredit(t);
                case CANCELLING -> sendCancel(t, t.reason());
                case COMPENSATING -> sendRefund(t);
                default -> {
                    // Final states have no retry time and never get here.
                }
            }
        }
    }

    private void sendDebit(Transfer t) {
        try {
            commands.apply(new Command.DebitForTransfer(t.from(), t.id(), t.to(), t.amountCents()));
            sent(t);
            note(t.id(), "debit " + t.from() + " " + t.amountCents());
        } catch (DomainException rejected) {
            transfers.put(t.id(), t.with(Status.FAILED, 0, null, rejected.reason().name()));
            note(t.id(), "debit rejected: " + rejected.reason());
        } catch (RuntimeException noAnswer) {
            // Maybe written, maybe not. Forgetting the transfer here would lose the money.
            retryLater(t, "debit", noAnswer);
        }
    }

    private void sendCredit(Transfer t) {
        try {
            commands.apply(new Command.CreditForTransfer(t.to(), t.id(), t.from(), t.amountCents()));
            sent(t);
            note(t.id(), "credit " + t.to() + " " + t.amountCents());
        } catch (DomainException rejected) {
            note(t.id(), "credit rejected: " + rejected.reason());
            sendCancel(t, "credit rejected: " + rejected.reason());
        } catch (RuntimeException noAnswer) {
            if (t.attempts() + 1 < maxCreditAttempts) {
                retryLater(t, "credit", noAnswer);
            } else {
                note(t.id(), "credit attempt " + (t.attempts() + 1) + " failed: " + noAnswer.getMessage());
                sendCancel(t, "credit failed " + (t.attempts() + 1) + " times");
            }
        }
    }

    private void sendCancel(Transfer t, String reason) {
        // A repeated cancellation keeps its attempt count, a new one starts at 0.
        Transfer c = t.status() == Status.CANCELLING ? t : t.with(Status.CANCELLING, 0, null, reason);
        try {
            commands.apply(new Command.CancelCredit(c.to(), c.id(), reason));
            // Not refunded yet: the answer does not say whether the credit was there first,
            // the next event of this transfer does.
            sent(c);
            note(c.id(), "cancel credit at " + c.to());
        } catch (RuntimeException noAnswer) {
            retryLater(c, "cancel", noAnswer);
        }
    }

    private void sendRefund(Transfer t) {
        try {
            commands.apply(new Command.RefundTransfer(t.from(), t.id(), t.amountCents()));
            sent(t);
            note(t.id(), "refund " + t.from() + " " + t.amountCents());
        } catch (RuntimeException failure) {
            retryLater(t, "refund", failure); // the refund must eventually happen
        }
    }

    /** The step got its answer: nothing to retry, the next event moves the transfer on. */
    private void sent(Transfer t) {
        transfers.put(t.id(), t.with(t.status(), t.attempts(), null, t.reason()));
    }

    /** Keeps the status and lets {@link #tick} send the step again after a doubling delay. */
    private void retryLater(Transfer t, String step, RuntimeException failure) {
        int attempts = t.attempts() + 1;
        Instant next = clock.instant().plus(retryDelay.multipliedBy(1L << Math.min(attempts - 1, 6)));
        transfers.put(t.id(), t.with(t.status(), attempts, next, t.reason()));
        note(t.id(), step + " attempt " + attempts + " failed: " + failure.getMessage());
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

    /**
     * @return what this instance did, in order (for tests and the golden file; it is never
     *         trimmed, so a real service would write these lines to its log instead)
     */
    public synchronized List<String> journal() {
        return List.copyOf(journal);
    }
}
