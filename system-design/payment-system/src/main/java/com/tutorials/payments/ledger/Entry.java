package com.tutorials.payments.ledger;

/**
 * One line of a transaction.
 *
 * @param account     account name
 * @param direction   debit or credit
 * @param amountMinor amount in minor units (cents), always positive: the direction carries the sign
 *
 * @author Animesh Kumar Dubey
 */
public record Entry(String account, Direction direction, long amountMinor) {

    /**
     * @param account account name
     * @param amount  minor units
     * @return a debit entry
     */
    public static Entry debit(String account, long amount) {
        return new Entry(account, Direction.DEBIT, amount);
    }

    /**
     * @param account account name
     * @param amount  minor units
     * @return a credit entry
     */
    public static Entry credit(String account, long amount) {
        return new Entry(account, Direction.CREDIT, amount);
    }
}
