package com.tutorials.payments.ledger;

/**
 * The five kinds of account in double-entry bookkeeping (example 2). The type decides on
 * which side a balance grows: debits increase assets and expenses, credits increase
 * liabilities, equity and revenue.
 *
 * @author Animesh Kumar Dubey
 */
public enum AccountType {
    /** Something the business owns or is owed (cash, money the PSP owes us). Debit-normal. */
    ASSET(true),
    /** Something the business owes (money owed to merchants). Credit-normal. */
    LIABILITY(false),
    /** The owners' stake. Credit-normal. */
    EQUITY(false),
    /** Income earned (our fees). Credit-normal. */
    REVENUE(false),
    /** Cost incurred (fees the PSP charged us). Debit-normal. */
    EXPENSE(true);

    private final boolean debitNormal;

    AccountType(boolean debitNormal) {
        this.debitNormal = debitNormal;
    }

    /** @return true if debits increase the balance */
    public boolean debitNormal() {
        return debitNormal;
    }
}
