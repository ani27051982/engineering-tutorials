package com.tutorials.payments.ledger;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;

/**
 * A double-entry ledger in integer minor units (example 2).
 *
 * <p>Every movement of money is a transaction of two or more entries whose debits equal
 * its credits. The rule makes errors visible: money cannot appear or vanish, only move
 * between accounts, so the sum of all debits always equals the sum of all credits (the
 * <em>trial balance</em>), and every account's balance can be explained entry by entry.
 *
 * <p>Rules enforced by {@link #post}, all-or-nothing:
 * <ul>
 *   <li>at least two entries, every amount positive (the direction carries the sign);</li>
 *   <li>every account exists and has the transaction's currency;</li>
 *   <li>sum of debits = sum of credits, computed with {@link Math#addExact} so an overflow
 *       is an error, not a wrap-around that happens to balance.</li>
 * </ul>
 * Posted transactions are never edited or deleted: a mistake is corrected by posting the
 * opposite transaction ({@link #reverse}), so history stays auditable.
 *
 * @author Animesh Kumar Dubey
 */
public final class Ledger {

    private final Clock clock;
    private final Map<String, Account> accounts = new TreeMap<>();
    private final Map<String, Long> debitTotals = new TreeMap<>();
    private final Map<String, Long> creditTotals = new TreeMap<>();
    private final List<LedgerTransaction> journal = new ArrayList<>();
    private final Set<String> reversed = new HashSet<>();

    /** @param clock injected clock (posting times) */
    public Ledger(Clock clock) {
        this.clock = clock;
    }

    /**
     * Opens an account, or returns it if it already exists with the same type and currency.
     *
     * @param name     unique name
     * @param type     account type
     * @param currency ISO 4217 code
     * @return the account
     */
    public synchronized Account open(String name, AccountType type, String currency) {
        Account existing = accounts.get(name);
        if (existing != null) {
            if (existing.type() != type || !existing.currency().equals(currency)) {
                throw new IllegalArgumentException("account " + name + " exists as " + existing);
            }
            return existing;
        }
        Account a = new Account(name, type, currency);
        accounts.put(name, a);
        debitTotals.put(name, 0L);
        creditTotals.put(name, 0L);
        return a;
    }

    /**
     * Posts a balanced transaction.
     *
     * @param kind       what it records
     * @param reference  our id (payment id)
     * @param externalId provider id, or null
     * @param entries    the entries
     * @return the posted transaction
     * @throws UnbalancedTransactionException if any rule is broken (nothing is posted)
     */
    public synchronized LedgerTransaction post(String kind, String reference, String externalId,
                                               List<Entry> entries) {
        if (entries.size() < 2) {
            throw new UnbalancedTransactionException("a transaction needs at least two entries");
        }
        String currency = null;
        long debits = 0;
        long credits = 0;
        for (Entry e : entries) {
            Account a = accounts.get(e.account());
            if (a == null) {
                throw new UnbalancedTransactionException("unknown account " + e.account());
            }
            if (e.amountMinor() <= 0) {
                throw new UnbalancedTransactionException("amounts must be positive, got " + e.amountMinor());
            }
            if (currency == null) {
                currency = a.currency();
            } else if (!currency.equals(a.currency())) {
                throw new UnbalancedTransactionException("mixed currencies " + currency + " and " + a.currency());
            }
            try {
                if (e.direction() == Direction.DEBIT) {
                    debits = Math.addExact(debits, e.amountMinor());
                } else {
                    credits = Math.addExact(credits, e.amountMinor());
                }
            } catch (ArithmeticException overflow) {
                throw new UnbalancedTransactionException("amounts overflow");
            }
        }
        if (debits != credits) {
            throw new UnbalancedTransactionException("debits " + debits + " != credits " + credits);
        }
        LedgerTransaction tx = new LedgerTransaction("tx-" + (journal.size() + 1), kind, reference, externalId,
                currency, clock.instant(), List.copyOf(entries));
        for (Entry e : entries) {
            Map<String, Long> totals = e.direction() == Direction.DEBIT ? debitTotals : creditTotals;
            totals.merge(e.account(), e.amountMinor(), Math::addExact);
        }
        journal.add(tx);
        return tx;
    }

    /**
     * Posts the mirror image of a transaction (every debit becomes a credit and back).
     *
     * @param transactionId the transaction to undo
     * @return the reversal
     * @throws IllegalStateException if it was already reversed
     */
    public synchronized LedgerTransaction reverse(String transactionId) {
        LedgerTransaction original = journal.stream().filter(t -> t.id().equals(transactionId)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("no transaction " + transactionId));
        if (!reversed.add(transactionId)) {
            throw new IllegalStateException(transactionId + " was already reversed");
        }
        List<Entry> mirror = new ArrayList<>();
        for (Entry e : original.entries()) {
            mirror.add(new Entry(e.account(), e.direction() == Direction.DEBIT ? Direction.CREDIT : Direction.DEBIT,
                    e.amountMinor()));
        }
        return post("REVERSAL", original.reference(), original.id(), mirror);
    }

    /**
     * The balance on the account's normal side: positive when an asset holds money or a
     * liability is owed.
     *
     * @param account account name
     * @return balance in minor units
     */
    public synchronized long balance(String account) {
        Account a = accounts.get(account);
        if (a == null) {
            throw new NoSuchElementException("no account " + account);
        }
        long net = debitTotals.get(account) - creditTotals.get(account);
        return a.type().debitNormal() ? net : -net;
    }

    /** @return every account's balance on its normal side, by name */
    public synchronized Map<String, Long> balances() {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String name : accounts.keySet()) {
            out.put(name, balance(name));
        }
        return out;
    }

    /** @return {total debits, total credits} over every entry ever posted: always equal */
    public synchronized long[] trialBalance() {
        long d = debitTotals.values().stream().mapToLong(Long::longValue).sum();
        long c = creditTotals.values().stream().mapToLong(Long::longValue).sum();
        return new long[] {d, c};
    }

    /** @return accounts by name */
    public synchronized Map<String, Account> accounts() {
        return Collections.unmodifiableMap(new TreeMap<>(accounts));
    }

    /** @return every transaction, oldest first */
    public synchronized List<LedgerTransaction> journal() {
        return List.copyOf(journal);
    }

    /**
     * @param reference a payment id
     * @return its transactions, oldest first
     */
    public synchronized List<LedgerTransaction> transactionsFor(String reference) {
        return journal.stream().filter(t -> reference.equals(t.reference())).toList();
    }
}
