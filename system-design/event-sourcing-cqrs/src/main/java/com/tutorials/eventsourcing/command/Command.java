package com.tutorials.eventsourcing.command;

/**
 * A request to change state, named in the imperative. Unlike an event, a command
 * can be rejected.
 *
 * <p>{@code expectedVersion} is optional. When a client sets it (for example from
 * an HTTP {@code If-Match} header) it says "only do this if the account is still
 * at the version I looked at", and a mismatch is reported back as a conflict.
 * When it is {@code null}, the handler retries automatically on a conflict,
 * because the decision is re-checked against fresh state anyway.
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface Command permits Command.OpenAccount, Command.Deposit, Command.Withdraw,
        Command.DebitForTransfer, Command.CreditForTransfer, Command.CancelCredit,
        Command.RefundTransfer {

    /** @return the target account id */
    String accountId();

    /** @return the version the client saw, or {@code null} for "whatever is current" */
    Long expectedVersion();

    /**
     * Open a new account.
     *
     * @param accountId new account id
     * @param owner     owner name
     */
    record OpenAccount(String accountId, String owner) implements Command {
        @Override
        public Long expectedVersion() {
            // Not 0: the stream of an account that was never opened may already hold a
            // cancelled transfer. The aggregate refuses a second opening, and the store
            // refuses an append that was decided on an older version.
            return null;
        }
    }

    /**
     * Deposit money.
     *
     * @param accountId       target account
     * @param amountCents     amount in cents
     * @param expectedVersion optional version check
     */
    record Deposit(String accountId, long amountCents, Long expectedVersion) implements Command {
        /**
         * Deposit without a version check.
         *
         * @param accountId   target account
         * @param amountCents amount in cents
         */
        public Deposit(String accountId, long amountCents) {
            this(accountId, amountCents, null);
        }
    }

    /**
     * Withdraw money.
     *
     * @param accountId       target account
     * @param amountCents     amount in cents
     * @param expectedVersion optional version check
     */
    record Withdraw(String accountId, long amountCents, Long expectedVersion) implements Command {
        /**
         * Withdraw without a version check.
         *
         * @param accountId   target account
         * @param amountCents amount in cents
         */
        public Withdraw(String accountId, long amountCents) {
            this(accountId, amountCents, null);
        }
    }

    /**
     * Step 1 of a transfer, sent by the process manager: debit the source account.
     * Idempotent by {@code transferId}; retried on conflicts like any command without a
     * client version.
     *
     * @param accountId   the source account
     * @param transferId  correlation and idempotency key
     * @param toAccountId the target account
     * @param amountCents amount in cents
     */
    record DebitForTransfer(String accountId, String transferId, String toAccountId, long amountCents)
            implements Command {
        @Override
        public Long expectedVersion() {
            return null;
        }
    }

    /**
     * Step 2 of a transfer: credit the target account.
     *
     * @param accountId     the target account
     * @param transferId    correlation and idempotency key
     * @param fromAccountId the source account
     * @param amountCents   amount in cents
     */
    record CreditForTransfer(String accountId, String transferId, String fromAccountId, long amountCents)
            implements Command {
        @Override
        public Long expectedVersion() {
            return null;
        }
    }

    /**
     * First half of the compensation: make sure that the target account never gets the
     * credit. A no-op if the credit was written after all.
     *
     * @param accountId  the target account
     * @param transferId the transfer to give up on
     * @param reason     why the manager gives up
     */
    record CancelCredit(String accountId, String transferId, String reason) implements Command {
        @Override
        public Long expectedVersion() {
            return null;
        }
    }

    /**
     * Second half of the compensation: refund the source account of a transfer whose
     * credit was cancelled.
     *
     * @param accountId   the source account
     * @param transferId  the failed transfer
     * @param amountCents the amount that was debited
     */
    record RefundTransfer(String accountId, String transferId, long amountCents) implements Command {
        @Override
        public Long expectedVersion() {
            return null;
        }
    }
}
