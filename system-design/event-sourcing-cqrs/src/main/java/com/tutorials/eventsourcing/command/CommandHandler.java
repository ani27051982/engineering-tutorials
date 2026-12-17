package com.tutorials.eventsourcing.command;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.StoredEvent;
import java.util.List;
import java.util.Objects;

/**
 * Example 5 (command side): load, decide, append, with optimistic-concurrency retry.
 *
 * <p>The write path of CQRS for every command is the same three steps:
 * <ol>
 *   <li>load the aggregate (snapshot + replay);</li>
 *   <li>let it decide which events happen (or reject the command);</li>
 *   <li>append the events with the version from step 1 as the expected version.</li>
 * </ol>
 * If step 3 fails because another command got in first, nothing was written, so
 * the whole thing can simply run again against the new state. A withdrawal that
 * was fine a moment ago may now be rejected for insufficient funds, which is
 * exactly why we re-decide instead of re-sending the old events.
 *
 * <p>The handler is stateless and thread-safe; concurrency control lives entirely
 * in the event store.
 *
 * @author Animesh Kumar Dubey
 */
public final class CommandHandler {

    private final AccountRepository repository;
    private final int maxAttempts;

    /**
     * Creates a handler.
     *
     * @param repository  loads and saves accounts
     * @param maxAttempts how many times to try a command without an explicit
     *                    expected version before giving up (at least 1)
     */
    public CommandHandler(AccountRepository repository, int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        this.repository = Objects.requireNonNull(repository, "repository");
        this.maxAttempts = maxAttempts;
    }

    /**
     * Executes a command.
     *
     * @param command the command
     * @return the result, including the new version
     * @throws DomainException      if a business rule rejects the command
     * @throws ConcurrencyException if the client's expected version is stale, or
     *                              conflicts persisted for {@code maxAttempts} tries
     */
    public CommandResult handle(Command command) {
        boolean clientChecksVersion = command.expectedVersion() != null;
        int attempts = clientChecksVersion ? 1 : maxAttempts;
        for (int attempt = 1; ; attempt++) {
            BankAccount account = repository.load(command.accountId());
            if (clientChecksVersion && account.version() != command.expectedVersion()) {
                // For OpenAccount the expected version is 0, so an existing account
                // is reported as ALREADY_EXISTS rather than a version conflict.
                if (command instanceof Command.OpenAccount && account.isOpen()) {
                    throw new DomainException(DomainException.Reason.ALREADY_EXISTS,
                            "account " + command.accountId() + " already exists");
                }
                throw new ConcurrencyException(command.accountId(), command.expectedVersion(), account.version());
            }
            List<AccountEvent> decided = decide(account, command);
            if (decided.isEmpty()) {
                // An idempotent repeat (a transfer step already applied): nothing to
                // write, and the caller learns the current version.
                return new CommandResult(account.id(), account.version(), List.of(), attempt);
            }
            try {
                List<StoredEvent> stored = repository.save(account, decided);
                return new CommandResult(account.id(), account.version(), stored, attempt);
            } catch (ConcurrencyException conflict) {
                if (command instanceof Command.OpenAccount) {
                    // Two opens raced and the other one won: same outcome as
                    // finding the account already there.
                    throw new DomainException(DomainException.Reason.ALREADY_EXISTS,
                            "account " + command.accountId() + " already exists");
                }
                if (attempt >= attempts) {
                    throw conflict;
                }
                // Someone else appended first; reload and decide again.
            }
        }
    }

    private static List<AccountEvent> decide(BankAccount account, Command command) {
        return switch (command) {
            case Command.OpenAccount c -> account.open(c.owner());
            case Command.Deposit c -> account.deposit(c.amountCents());
            case Command.Withdraw c -> account.withdraw(c.amountCents());
            case Command.DebitForTransfer c -> account.debitForTransfer(c.transferId(), c.toAccountId(), c.amountCents());
            case Command.CreditForTransfer c -> account.creditForTransfer(c.transferId(), c.fromAccountId(),
                    c.amountCents());
            case Command.RefundTransfer c -> account.refundTransfer(c.transferId(), c.amountCents());
        };
    }
}
