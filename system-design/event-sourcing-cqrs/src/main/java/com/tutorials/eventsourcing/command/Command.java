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
public sealed interface Command permits Command.OpenAccount, Command.Deposit, Command.Withdraw {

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
            return 0L; // a new stream: must not exist yet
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
}
