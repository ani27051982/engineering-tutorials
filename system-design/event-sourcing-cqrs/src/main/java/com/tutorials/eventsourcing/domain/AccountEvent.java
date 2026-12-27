package com.tutorials.eventsourcing.domain;

/**
 * A fact that happened to a bank account. Events are named in the past tense
 * because they are history: they are never changed or deleted, only appended.
 *
 * <p>The interface is {@code sealed} so that every {@code switch} over events is
 * checked by the compiler: add a new event type and every projection and the
 * aggregate fail to compile until they handle it. That is exactly the safety you
 * want, because a projection silently ignoring a new event type is a classic
 * event-sourcing bug.
 *
 * <p>All money amounts are {@code long} cents: floating point cannot represent
 * 0.10 exactly, and rounding errors in a ledger are not acceptable.
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface AccountEvent permits AccountOpened, MoneyDeposited, MoneyWithdrawn,
        TransferDebited, TransferCredited, TransferCreditCancelled, TransferRefunded {

    /** The account (and event stream) this event belongs to. */
    String accountId();

    /**
     * Stable name of the event type, used in JSON and golden files. It is part of
     * the stored format, so renaming a Java class must not change it.
     *
     * @return for example {@code "AccountOpened"}
     */
    default String type() {
        return switch (this) {
            case AccountOpened e -> "AccountOpened";
            case MoneyDeposited e -> "MoneyDeposited";
            case MoneyWithdrawn e -> "MoneyWithdrawn";
            case TransferDebited e -> "TransferDebited";
            case TransferCredited e -> "TransferCredited";
            case TransferCreditCancelled e -> "TransferCreditCancelled";
            case TransferRefunded e -> "TransferRefunded";
        };
    }
}
