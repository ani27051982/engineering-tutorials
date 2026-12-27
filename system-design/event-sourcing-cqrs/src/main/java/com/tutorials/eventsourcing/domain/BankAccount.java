package com.tutorials.eventsourcing.domain;

import com.tutorials.eventsourcing.snapshot.Snapshot;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Example 1: the bank account aggregate.
 *
 * <p>An aggregate is the consistency boundary of the write side: every rule that
 * must hold immediately ("no withdrawal beyond the balance") is checked here,
 * against the state rebuilt from this account's own events.
 *
 * <p>The class separates two steps, which is the core of event sourcing:
 * <ul>
 *   <li><b>decide</b>: {@link #open}, {@link #deposit}, {@link #withdraw} check the
 *       rules and return the events that <i>would</i> happen. They do not change
 *       state, so a rejected command leaves no trace and a decision can be
 *       retried safely after a concurrency conflict;</li>
 *   <li><b>evolve</b>: {@link #apply} changes state from an event and never
 *       fails or validates, because an event is a fact that already happened.
 *       Replaying old events must always work, even after the rules change.</li>
 * </ul>
 *
 * <p>{@link #version()} is the number of events applied. It is the "expected
 * version" the repository passes to the event store for optimistic concurrency.
 * Not thread-safe: an instance belongs to one command at a time.
 *
 * @author Animesh Kumar Dubey
 */
public final class BankAccount {

    private final String id;
    private String owner;
    private long balanceCents;
    private long version;
    private boolean opened;
    private final Set<String> transferRefs = new HashSet<>();

    private BankAccount(String id) {
        this.id = Objects.requireNonNull(id, "id");
    }

    /**
     * A blank account with no history (version 0), the starting point of a replay.
     *
     * @param id account id
     * @return an account that is not yet opened
     */
    public static BankAccount empty(String id) {
        return new BankAccount(id);
    }

    /**
     * Example 3: rebuild the current state by replaying every event in order.
     *
     * @param id     account id
     * @param events the full history of the stream, oldest first
     * @return the account as it is after the last event
     */
    public static BankAccount replay(String id, List<? extends AccountEvent> events) {
        BankAccount account = empty(id);
        events.forEach(account::apply);
        return account;
    }

    /**
     * Restores the state captured in a snapshot. Events after
     * {@code snapshot.version()} still need to be applied.
     *
     * @param snapshot a snapshot taken by {@link #toSnapshot()}
     * @return an account at the snapshot's version
     */
    public static BankAccount fromSnapshot(Snapshot snapshot) {
        BankAccount account = empty(snapshot.accountId());
        account.owner = snapshot.owner();
        account.balanceCents = snapshot.balanceCents();
        account.version = snapshot.version();
        // Not "version > 0": a cancelled transfer can be the first event of an account
        // that was never opened. An open account always has an owner.
        account.opened = snapshot.owner() != null;
        account.transferRefs.addAll(snapshot.transferRefs());
        return account;
    }

    /**
     * Captures the current state so that a later load can skip replaying history.
     *
     * @return the snapshot at {@link #version()}
     */
    public Snapshot toSnapshot() {
        return new Snapshot(id, version, owner, balanceCents, transferRefs);
    }

    // ---- decide: validate a command and return the resulting events ----

    /**
     * Decides whether the account can be opened.
     *
     * @param owner account holder, not blank
     * @return a single {@link AccountOpened}
     * @throws DomainException if the account is already open or owner is blank
     */
    public List<AccountEvent> open(String owner) {
        if (opened) {
            throw new DomainException(DomainException.Reason.ALREADY_EXISTS, "account " + id + " already exists");
        }
        if (owner == null || owner.isBlank()) {
            throw new DomainException(DomainException.Reason.INVALID_ARGUMENT, "owner must not be blank");
        }
        return List.of(new AccountOpened(id, owner));
    }

    /**
     * Decides a deposit.
     *
     * @param amountCents positive amount in cents
     * @return a single {@link MoneyDeposited}
     * @throws DomainException if the account is not open, the amount is not positive or the
     *                         balance would no longer fit in a {@code long}
     */
    public List<AccountEvent> deposit(long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        requireRoomFor(amountCents);
        return List.of(new MoneyDeposited(id, amountCents));
    }

    /**
     * Decides a withdrawal. Withdrawing the exact balance is allowed.
     *
     * @param amountCents positive amount in cents
     * @return a single {@link MoneyWithdrawn}
     * @throws DomainException if the account is not open, the amount is not positive
     *                         or the balance is too low
     */
    public List<AccountEvent> withdraw(long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        // ">" and not ">=": emptying the account is legal. See the regression
        // test withdrawingExactBalanceIsAllowed.
        if (amountCents > balanceCents) {
            throw new DomainException(DomainException.Reason.INSUFFICIENT_FUNDS,
                    "balance " + balanceCents + " is less than " + amountCents);
        }
        return List.of(new MoneyWithdrawn(id, amountCents));
    }

    // ---- transfers: one step each, driven by the TransferProcessManager ----
    //
    // Each step is idempotent: the process manager may send the same command twice
    // (it crashed after sending, or the event that triggered it was redelivered), so
    // the account remembers which transfer steps it already applied and answers a
    // repeat with no events instead of moving the money again.

    /**
     * Decides the debit that starts a transfer.
     *
     * @param transferId  correlation and idempotency key
     * @param toAccountId the target account (must differ from this one)
     * @param amountCents positive amount in cents
     * @return one {@link TransferDebited}, or no events if this debit was already applied
     * @throws DomainException if not open, invalid amount or target, or insufficient funds
     */
    public List<AccountEvent> debitForTransfer(String transferId, String toAccountId, long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        if (transferRefs.contains("debit:" + transferId)) {
            return List.of();
        }
        if (toAccountId == null || toAccountId.equals(id)) {
            throw new DomainException(DomainException.Reason.INVALID_ARGUMENT, "cannot transfer to the same account");
        }
        if (amountCents > balanceCents) {
            throw new DomainException(DomainException.Reason.INSUFFICIENT_FUNDS,
                    "balance " + balanceCents + " is less than " + amountCents);
        }
        return List.of(new TransferDebited(id, transferId, toAccountId, amountCents));
    }

    /**
     * Decides the credit that completes a transfer.
     *
     * @param transferId    correlation and idempotency key
     * @param fromAccountId the source account
     * @param amountCents   positive amount in cents
     * @return one {@link TransferCredited}, or no events if this credit was already applied
     * @throws DomainException if this account does not exist, cannot hold the amount or the
     *                         credit was cancelled (the process manager then compensates)
     */
    public List<AccountEvent> creditForTransfer(String transferId, String fromAccountId, long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        if (transferRefs.contains("credit:" + transferId)) {
            return List.of();
        }
        if (transferRefs.contains("cancel:" + transferId)) {
            throw new DomainException(DomainException.Reason.INVALID_ARGUMENT,
                    "the credit of transfer " + transferId + " was cancelled");
        }
        requireRoomFor(amountCents);
        return List.of(new TransferCredited(id, transferId, fromAccountId, amountCents));
    }

    /**
     * Decides that a transfer's credit will never happen, which must be certain before the
     * source is refunded. The manager may not know whether an earlier credit was written
     * (its answer got lost), but this stream does: if the credit is here, there is nothing
     * to cancel and {@link TransferCredited} is the outcome; if not, the new event makes
     * {@link #creditForTransfer} refuse it from now on.
     *
     * <p>The account need not be open: a transfer to an unknown account is cancelled too.
     *
     * @param transferId the transfer to give up on
     * @param reason     why, for the audit trail
     * @return one {@link TransferCreditCancelled}, or no events if this transfer was already
     *         credited or cancelled here
     */
    public List<AccountEvent> cancelCredit(String transferId, String reason) {
        if (transferRefs.contains("credit:" + transferId) || transferRefs.contains("cancel:" + transferId)) {
            return List.of();
        }
        return List.of(new TransferCreditCancelled(id, transferId, reason));
    }

    /**
     * Decides the compensation of a failed transfer: give the debited money back.
     *
     * @param transferId  the failed transfer
     * @param amountCents the amount that was debited
     * @return one {@link TransferRefunded}, or no events if already refunded
     * @throws DomainException if this account never debited that transfer
     */
    public List<AccountEvent> refundTransfer(String transferId, long amountCents) {
        requireOpen();
        requirePositive(amountCents);
        if (transferRefs.contains("refund:" + transferId)) {
            return List.of();
        }
        if (!transferRefs.contains("debit:" + transferId)) {
            throw new DomainException(DomainException.Reason.INVALID_ARGUMENT,
                    "transfer " + transferId + " was never debited from " + id);
        }
        requireRoomFor(amountCents);
        return List.of(new TransferRefunded(id, transferId, amountCents));
    }

    private void requireOpen() {
        if (!opened) {
            throw new DomainException(DomainException.Reason.NOT_FOUND, "account " + id + " does not exist");
        }
    }

    private static void requirePositive(long amountCents) {
        if (amountCents <= 0) {
            throw new DomainException(DomainException.Reason.INVALID_ARGUMENT, "amount must be positive");
        }
    }

    /**
     * A {@code long} wraps around silently: without this check two huge deposits would add
     * up to a negative balance. It belongs here and not in {@link #apply}, which must accept
     * every event that was ever stored.
     */
    private void requireRoomFor(long amountCents) {
        if (amountCents > Long.MAX_VALUE - balanceCents) {
            throw new DomainException(DomainException.Reason.INVALID_ARGUMENT,
                    "the balance cannot hold " + amountCents + " more");
        }
    }

    // ---- evolve: apply a fact; never validates, never fails ----

    /**
     * Applies one event to the in-memory state and bumps the version.
     *
     * @param event an event of this account's stream
     */
    public void apply(AccountEvent event) {
        if (!event.accountId().equals(id)) {
            // Not a business rule but a programming error: wrong stream wiring.
            throw new IllegalArgumentException("event for " + event.accountId() + " applied to " + id);
        }
        switch (event) {
            case AccountOpened e -> {
                opened = true;
                owner = e.owner();
            }
            case MoneyDeposited e -> balanceCents += e.amountCents();
            case MoneyWithdrawn e -> balanceCents -= e.amountCents();
            case TransferDebited e -> {
                balanceCents -= e.amountCents();
                transferRefs.add("debit:" + e.transferId());
            }
            case TransferCredited e -> {
                balanceCents += e.amountCents();
                transferRefs.add("credit:" + e.transferId());
            }
            case TransferCreditCancelled e -> transferRefs.add("cancel:" + e.transferId());
            case TransferRefunded e -> {
                balanceCents += e.amountCents();
                transferRefs.add("refund:" + e.transferId());
            }
        }
        version++;
    }

    /** @return account id (also the event stream id) */
    public String id() {
        return id;
    }

    /** @return owner name, or {@code null} before the account is opened */
    public String owner() {
        return owner;
    }

    /** @return current balance in cents */
    public long balanceCents() {
        return balanceCents;
    }

    /** @return number of events applied so far */
    public long version() {
        return version;
    }

    /** @return the transfer steps already applied, such as {@code debit:t1} */
    public Set<String> transferRefs() {
        return Set.copyOf(transferRefs);
    }

    /** @return true once {@link AccountOpened} has been applied */
    public boolean isOpen() {
        return opened;
    }
}
