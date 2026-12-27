package com.tutorials.payments.sharding;

import com.tutorials.payments.ledger.Account;
import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.ledger.Ledger;
import com.tutorials.payments.ledger.LedgerTransaction;
import com.tutorials.payments.payment.Accounts;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * A double-entry ledger split into shards by account id, with hot-account sub-accounts.
 *
 * <p><b>Routing.</b> Every merchant account has one home shard ({@link ShardMap}). The
 * platform's own accounts (PSP receivable, fee revenue, cash, PSP fees, inter-shard
 * clearing) are <em>shard-local</em>: every shard has its own copy, and the platform's
 * balance is the sum of the copies. So a capture, which debits the receivable and credits
 * the merchant and our fee, is posted on the merchant's shard as one balanced transaction
 * under one shard lock: no distributed transaction on the hot path.
 *
 * <p><b>Moves across shards.</b> Money moving between two accounts on different shards
 * (a roll-up of a sub-account, a rebalance carry-over) is two balanced legs linked by a
 * move id: {@code Dr from / Cr inter_shard_clearing} on the first shard, then
 * {@code Dr inter_shard_clearing / Cr to} on the second. Each leg balances, so the trial
 * balance holds at every instant; the clearing accounts sum to zero once both legs are
 * posted, and to the money in flight before that. A crash between the legs leaves a
 * visible, recoverable state ({@link #inFlightMoves}, {@link #completeInFlightMoves});
 * every leg is idempotent by its move id. The order matters: a move is in flight only once
 * its first leg is posted, and completed only once its last one is, so a leg that is refused
 * neither invents money at the other end nor uses the move id up. (The list of moves in
 * flight is kept in memory here; production reads it from the first legs in the ledger.)
 *
 * <p><b>Hot accounts.</b> A merchant receiving thousands of payments a second would make
 * its one account row the bottleneck (every capture locks it). {@link #splitHotAccount}
 * gives it {@code k} sub-accounts with their own home shards; a capture credits the
 * sub-account chosen by the payment id, and {@link #rollUp} periodically moves the
 * sub-balances into the main account. {@link #exactBalance} (main plus subs, read at one
 * instant) is always right; reading the main account alone is stale by up to one roll-up
 * interval.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardedLedger {

    /** Thrown by the crash hook between the two legs of a move (tests only). */
    public static final class SimulatedCrash extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** @param message what crashed */
        public SimulatedCrash(String message) {
            super(message);
        }
    }

    /**
     * One posted transaction and the shard it was posted on.
     *
     * @param shard the shard
     * @param tx    the transaction
     */
    public record Posting(int shard, LedgerTransaction tx) {
    }

    /**
     * A move whose first leg is posted and second is not (money in flight). Each leg is one
     * balanced two-entry transaction; the clearing account is on one side of each.
     *
     * @param moveId      the move
     * @param fromShard   shard of the first leg
     * @param toShard     shard of the second leg
     * @param amountMinor amount
     * @param currency    currency
     * @param outDebit    debited by the first leg
     * @param outCredit   credited by the first leg
     * @param inDebit     debited by the second leg
     * @param inCredit    credited by the second leg
     */
    public record Move(String moveId, int fromShard, int toShard, long amountMinor, String currency,
                       String outDebit, String outCredit, String inDebit, String inCredit) {
    }

    private static final String[] LOCAL_PREFIXES = {"psp_receivable:", "fee_revenue:", "cash:", "psp_fees:",
        "inter_shard_clearing:"};

    private final Clock clock;
    private final ReentrantReadWriteLock topology = new ReentrantReadWriteLock();
    private final List<Ledger> shards = new ArrayList<>();
    private final Map<String, Account> registry = new ConcurrentHashMap<>();
    private final Map<String, Integer> hot = new ConcurrentHashMap<>();
    private final Map<String, Move> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Boolean> completedMoves = new ConcurrentHashMap<>();
    /** One lock per group of move ids: the steps of one move never run twice at the same time. */
    private final Object[] moveLocks = Stream.generate(Object::new).limit(64).toArray();
    /** One roll-up at a time: two would read the same sub-balance and move it twice. */
    private final Object rollUpLock = new Object();
    private volatile ShardMap map;
    private volatile Predicate<String> crashBetweenLegs = id -> false;
    private long rollUps;

    /**
     * @param clock  injected clock (posting times)
     * @param shards number of shards, 1 to {@link ShardMap#SLOTS}
     */
    public ShardedLedger(Clock clock, int shards) {
        this.clock = clock;
        this.map = ShardMap.of(shards);
        for (int i = 0; i < shards; i++) {
            this.shards.add(new Ledger(clock));
        }
    }

    /**
     * @param account an account name
     * @return true for the platform accounts every shard keeps its own copy of
     */
    public static boolean isShardLocal(String account) {
        for (String p : LOCAL_PREFIXES) {
            if (account.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param currency ISO code
     * @return the clearing account that carries money between two legs of a move
     */
    public static String clearing(String currency) {
        return "inter_shard_clearing:" + currency;
    }

    /**
     * Registers an account. Shard-local accounts need no registration.
     *
     * @param name     account name
     * @param type     account type
     * @param currency ISO code
     */
    public void open(String name, AccountType type, String currency) {
        Account a = new Account(name, type, currency);
        Account old = registry.putIfAbsent(name, a);
        if (old != null && !old.equals(a)) {
            throw new IllegalArgumentException("account " + name + " exists as " + old);
        }
    }

    private Account accountFor(String name, String currency) {
        Account a = registry.get(name);
        if (a != null) {
            return a;
        }
        if (name.startsWith("psp_receivable:") || name.startsWith("cash:")) {
            return new Account(name, AccountType.ASSET, currency);
        }
        if (name.startsWith("psp_fees:")) {
            return new Account(name, AccountType.EXPENSE, currency);
        }
        if (name.startsWith("fee_revenue:")) {
            return new Account(name, AccountType.REVENUE, currency);
        }
        if (name.startsWith("inter_shard_clearing:")) {
            return new Account(name, AccountType.LIABILITY, currency);
        }
        throw new NoSuchElementException("no account " + name);
    }

    /**
     * @param account a registered (not shard-local) account
     * @return its home shard under the current map
     */
    public int shardOf(String account) {
        return map.shardOf(account);
    }

    /** @return the current number of shards */
    public int shardCount() {
        return map.shards();
    }

    /** @return the current routing table */
    public ShardMap shardMap() {
        return map;
    }

    /**
     * Posts a transaction on the home shard of {@code homeAccount}. Every other account in
     * it must be shard-local or homed on the same shard: a transaction never spans shards.
     *
     * @param homeAccount the account that decides the shard
     * @param kind        CAPTURE, REFUND, ...
     * @param reference   our id
     * @param externalId  provider id, or null
     * @param entries     balanced entries
     * @return the posting
     */
    public Posting post(String homeAccount, String kind, String reference, String externalId, List<Entry> entries) {
        topology.readLock().lock();
        try {
            return postOn(map.shardOf(homeAccount), kind, reference, externalId, entries);
        } finally {
            topology.readLock().unlock();
        }
    }

    private Posting postOn(int shard, String kind, String reference, String externalId, List<Entry> entries) {
        Ledger ledger = shards.get(shard);
        for (Entry e : entries) {
            String name = e.account();
            if (!isShardLocal(name) && map.shardOf(name) != shard && !kind.startsWith("CARRY")) {
                throw new IllegalArgumentException(name + " lives on shard " + map.shardOf(name) + ", not " + shard
                        + ": a transaction never spans shards");
            }
        }
        String currency = registry.containsKey(entries.get(0).account())
                ? registry.get(entries.get(0).account()).currency() : currencyOf(entries.get(0).account());
        for (Entry e : entries) {
            Account a = accountFor(e.account(), currency);
            ledger.open(a.name(), a.type(), a.currency());
        }
        return new Posting(shard, ledger.post(kind, reference, externalId, entries));
    }

    private static String currencyOf(String localAccount) {
        return localAccount.substring(localAccount.lastIndexOf(':') + 1);
    }

    // ------------------------------------------------------------------ payments

    /**
     * Books a capture on the merchant's shard (or on one of its sub-accounts' shards when
     * the merchant is hot): {@code Dr psp_receivable / Cr merchant (amount - fee), Cr fee_revenue}.
     *
     * @param paymentId   our payment id (also picks the sub-account)
     * @param chargeId    the provider's charge id
     * @param merchantId  the merchant
     * @param currency    ISO code
     * @param amountMinor amount captured
     * @param feeMinor    our fee
     * @return the posting
     */
    public Posting capture(String paymentId, String chargeId, String merchantId, String currency, long amountMinor,
                           long feeMinor) {
        String merchant = merchantAccount(merchantId, currency);
        String credited = creditTarget(merchant, paymentId);
        List<Entry> entries = new ArrayList<>(List.of(
                Entry.debit(Accounts.pspReceivable(currency), amountMinor),
                Entry.credit(credited, amountMinor - feeMinor)));
        if (feeMinor != 0) {
            entries.add(Entry.credit(Accounts.feeRevenue(currency), feeMinor));
        }
        return post(credited, "CAPTURE", paymentId, chargeId, entries);
    }

    /**
     * Books a refund on the merchant's main account: {@code Dr merchant / Cr psp_receivable}.
     *
     * @param paymentId   our payment id
     * @param refundId    the provider's refund id
     * @param merchantId  the merchant
     * @param currency    ISO code
     * @param amountMinor amount refunded
     * @return the posting
     */
    public Posting refund(String paymentId, String refundId, String merchantId, String currency, long amountMinor) {
        String merchant = merchantAccount(merchantId, currency);
        return post(merchant, "REFUND", paymentId, refundId, List.of(
                Entry.debit(merchant, amountMinor),
                Entry.credit(Accounts.pspReceivable(currency), amountMinor)));
    }

    /**
     * Opens (if needed) and returns a merchant's payable account.
     *
     * @param merchantId the merchant
     * @param currency   ISO code
     * @return the account name
     */
    public String merchantAccount(String merchantId, String currency) {
        String name = Accounts.merchantPayable(merchantId, currency);
        open(name, AccountType.LIABILITY, currency);
        return name;
    }

    private String creditTarget(String account, String key) {
        Integer k = hot.get(account);
        if (k == null) {
            return account;
        }
        return subAccount(account, Math.floorMod(ShardMap.hash(key), k));
    }

    // ------------------------------------------------------------------ hot accounts

    /**
     * @param account a main account
     * @param i       sub-account index
     * @return the sub-account's name
     */
    public static String subAccount(String account, int i) {
        return account + "#" + i;
    }

    /**
     * Spreads future credits to {@code account} over {@code k} sub-accounts, each with its
     * own home shard, so captures stop queueing on one row. A split account may be split
     * again into more sub-accounts, never into fewer: the money on the ones dropped would no
     * longer be counted or rolled up.
     *
     * @param account an open account
     * @param k       number of sub-accounts, at least 2 and at least the current number
     */
    public void splitHotAccount(String account, int k) {
        if (k < 2) {
            throw new IllegalArgumentException("a split needs at least 2 sub-accounts");
        }
        Account a = registry.get(account);
        if (a == null) {
            throw new NoSuchElementException("no account " + account);
        }
        for (int i = 0; i < k; i++) {
            open(subAccount(account, i), a.type(), a.currency());
        }
        hot.merge(account, k, (now, wanted) -> {
            if (wanted < now) {
                throw new IllegalArgumentException(account + " already has " + now + " sub-accounts");
            }
            return wanted;
        });
    }

    /**
     * @param account a main account
     * @return its number of sub-accounts, or 0 when it is not split
     */
    public int subAccounts(String account) {
        return hot.getOrDefault(account, 0);
    }

    /**
     * Moves every sub-account balance into the main account (one move per non-empty
     * sub-account), after completing any move an earlier crash left in flight. Run it
     * periodically; between runs the main account alone is stale.
     *
     * @param account a split main account
     * @return the amount moved, in minor units
     */
    public long rollUp(String account) {
        int k = hot.getOrDefault(account, 0);
        String currency = registry.get(account).currency();
        synchronized (rollUpLock) {
            completeInFlightMoves();
            long seq = ++rollUps;
            long moved = 0;
            for (int i = 0; i < k; i++) {
                String sub = subAccount(account, i);
                long bal = balance(sub);
                if (bal == 0) {
                    continue;
                }
                String id = "rollup:" + account + ":" + seq + ":" + i;
                if (bal > 0) {
                    move(id, sub, account, bal, currency);
                } else {
                    move(id, account, sub, -bal, currency);
                }
                moved += bal;
            }
            return moved;
        }
    }

    // ------------------------------------------------------------------ moves

    /**
     * Installs a hook that "crashes" (throws {@link SimulatedCrash}) after the first leg of
     * the moves it matches, leaving them in flight. Tests only.
     *
     * @param crash which move ids crash
     */
    public void crashBetweenLegs(Predicate<String> crash) {
        this.crashBetweenLegs = crash;
    }

    /**
     * Moves money: debits {@code debitAccount} and credits {@code creditAccount}. One
     * transaction when both live on one shard, otherwise two balanced legs through the
     * clearing accounts. Idempotent by {@code moveId}: a repeated call posts nothing new.
     *
     * @param moveId        unique id of this move
     * @param debitAccount  account to debit (for a liability, the one whose balance drops)
     * @param creditAccount account to credit
     * @param amountMinor   positive amount
     * @param currency      ISO code, the currency of both accounts
     */
    public void move(String moveId, String debitAccount, String creditAccount, long amountMinor, String currency) {
        for (String name : List.of(debitAccount, creditAccount)) {
            // Checked before the first leg: a second leg that can never be posted leaves the money in
            // clearing, and recovery would stumble over it before every roll-up.
            if (!accountFor(name, currency).currency().equals(currency)) {
                throw new IllegalArgumentException(name + " is not a " + currency + " account");
            }
        }
        topology.readLock().lock();
        try {
            int from = map.shardOf(debitAccount);
            int to = map.shardOf(creditAccount);
            moveBetween(moveId, from, debitAccount, to, creditAccount, amountMinor, currency, "MOVE");
        } finally {
            topology.readLock().unlock();
        }
    }

    private void moveBetween(String moveId, int from, String debitAccount, int to, String creditAccount,
                             long amountMinor, String currency, String kind) {
        String clear = clearing(currency);
        twoLegs(new Move(moveId, from, to, amountMinor, currency, debitAccount, clear, clear, creditAccount), kind);
    }

    private void twoLegs(Move m, String kind) {
        synchronized (moveLock(m.moveId())) {
            if (completedMoves.containsKey(m.moveId()) || inFlight.containsKey(m.moveId())) {
                return; // done, or waiting for recovery to post its second leg
            }
            if (m.fromShard() == m.toShard() && m.outCredit().equals(m.inDebit())) {
                postOn(m.fromShard(), kind, m.moveId(), m.moveId(), List.of(
                        Entry.debit(m.outDebit(), m.amountMinor()), Entry.credit(m.inCredit(), m.amountMinor())));
                completedMoves.put(m.moveId(), true);
                return;
            }
            postOn(m.fromShard(), kind + "_OUT", m.moveId(), m.moveId() + ":out", List.of(
                    Entry.debit(m.outDebit(), m.amountMinor()), Entry.credit(m.outCredit(), m.amountMinor())));
            inFlight.put(m.moveId(), m);
            if (crashBetweenLegs.test(m.moveId())) {
                throw new SimulatedCrash("crashed after the first leg of " + m.moveId());
            }
            secondLeg(m, kind);
        }
    }

    /** @return true if this call posted it, false if somebody else had */
    private boolean secondLeg(Move m, String kind) {
        synchronized (moveLock(m.moveId())) {
            if (!inFlight.containsKey(m.moveId())) {
                return false;
            }
            postOn(m.toShard(), kind + "_IN", m.moveId(), m.moveId() + ":in", List.of(
                    Entry.debit(m.inDebit(), m.amountMinor()), Entry.credit(m.inCredit(), m.amountMinor())));
            completedMoves.put(m.moveId(), true);
            inFlight.remove(m.moveId());
            return true;
        }
    }

    private Object moveLock(String moveId) {
        return moveLocks[Math.floorMod(ShardMap.hash(moveId), moveLocks.length)];
    }

    /** @return moves whose first leg is posted and second is not, by id */
    public Map<String, Move> inFlightMoves() {
        return new TreeMap<>(inFlight);
    }

    /**
     * Posts the missing second leg of every move in flight (what a recovery job does after
     * a crash: the first leg's clearing entry is the durable record of the intent).
     *
     * @return how many moves were completed
     */
    public int completeInFlightMoves() {
        topology.readLock().lock();
        try {
            int done = 0;
            for (Move m : new ArrayList<>(inFlight.values())) {
                String kind = m.moveId().startsWith("carry:") ? "CARRY" : "MOVE";
                if (secondLeg(m, kind)) {
                    done++;
                }
            }
            return done;
        } finally {
            topology.readLock().unlock();
        }
    }

    // ------------------------------------------------------------------ rebalance

    /**
     * Grows to {@code newShards} shards: the fewest slots move, and every account on a
     * moved slot is carried to its new home with two balanced legs ({@code CARRY_OUT} on
     * the old shard, {@code CARRY_IN} on the new). Posting stops for the switch (topology
     * write lock); production systems copy in the background and fence only the switch.
     * Moves in flight are completed first: their second leg names a shard of the old map.
     *
     * @param newShards the new shard count, at least the current one
     * @return how many accounts were carried over
     */
    public int rebalance(int newShards) {
        topology.writeLock().lock();
        try {
            if (newShards < map.shards()) {
                throw new IllegalArgumentException("this ledger only grows");
            }
            completeInFlightMoves();
            ShardMap next = map.rebalance(newShards);
            while (shards.size() < newShards) {
                shards.add(new Ledger(clock));
            }
            int carried = 0;
            for (Account a : new TreeMap<>(registry).values()) {
                int home = next.shardOf(a.name());
                for (int s = 0; s < shards.size(); s++) {
                    if (s == home || !shards.get(s).accounts().containsKey(a.name())) {
                        continue;
                    }
                    long normal = shards.get(s).balance(a.name());
                    if (normal == 0) {
                        continue;
                    }
                    // Raw net debit on the old shard; carry it so the old copy ends at zero.
                    long netDebit = a.type().debitNormal() ? normal : -normal;
                    String id = "carry:" + a.name() + ":" + s + "->" + home + ":" + newShards;
                    String clear = clearing(a.currency());
                    long amount = Math.abs(netDebit);
                    // A credit balance leaves the old copy by a debit; a debit balance by a credit.
                    Move m = netDebit < 0
                            ? new Move(id, s, home, amount, a.currency(), a.name(), clear, clear, a.name())
                            : new Move(id, s, home, amount, a.currency(), clear, a.name(), a.name(), clear);
                    twoLegs(m, "CARRY");
                    carried++;
                }
            }
            map = next;
            return carried;
        } finally {
            topology.writeLock().unlock();
        }
    }

    // ------------------------------------------------------------------ queries

    /**
     * @param account any account
     * @return its balance on its normal side, summed over every shard that holds a copy
     */
    public long balance(String account) {
        long sum = 0;
        for (Ledger l : snapshotShards()) {
            if (l.accounts().containsKey(account)) {
                sum += l.balance(account);
            }
        }
        return sum;
    }

    /**
     * What the merchant is really owed: the main balance, every sub-account, and a roll-up
     * or rebalance that stopped between its legs. It is read at one instant, with postings held off, as a
     * database would read it in one snapshot; adding up the rows while a roll-up moves money
     * between them would miss or double what is on its way.
     *
     * @param account a main account
     * @return the exact balance
     */
    public long exactBalance(String account) {
        topology.writeLock().lock();
        try {
            Set<String> own = new HashSet<>(Set.of(account));
            for (int i = 0; i < hot.getOrDefault(account, 0); i++) {
                own.add(subAccount(account, i));
            }
            long sum = 0;
            for (String row : own) {
                sum += balance(row);
            }
            for (Move m : inFlight.values()) {
                if (own.contains(m.outDebit()) && own.contains(m.inCredit())) {
                    sum += m.amountMinor();
                } else if (own.contains(m.outCredit()) && own.contains(m.inDebit())) {
                    sum -= m.amountMinor(); // a negative row on its way to its new shard
                }
            }
            return sum;
        } finally {
            topology.writeLock().unlock();
        }
    }

    /** @return {total debits, total credits} over every shard: always equal */
    public long[] trialBalance() {
        long d = 0;
        long c = 0;
        for (Ledger l : snapshotShards()) {
            long[] tb = l.trialBalance();
            d += tb[0];
            c += tb[1];
        }
        return new long[] {d, c};
    }

    /** @return total debits minus total credits: 0 unless the books are broken */
    public long imbalance() {
        long[] tb = trialBalance();
        return tb[0] - tb[1];
    }

    /**
     * @param shard a shard
     * @return that shard's own debits minus credits (each shard balances on its own)
     */
    public long shardImbalance(int shard) {
        long[] tb = snapshotShards().get(shard).trialBalance();
        return tb[0] - tb[1];
    }

    /** @return transactions posted per shard */
    public int[] postingsPerShard() {
        List<Ledger> s = snapshotShards();
        int[] out = new int[s.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = s.get(i).journal().size();
        }
        return out;
    }

    /**
     * @param shard a shard
     * @return that shard's ledger (read it, do not post to it directly)
     */
    public Ledger shard(int shard) {
        return snapshotShards().get(shard);
    }

    /**
     * @param reference a payment id
     * @return its transactions on every shard, in shard order
     */
    public List<Posting> transactionsFor(String reference) {
        List<Posting> out = new ArrayList<>();
        List<Ledger> s = snapshotShards();
        for (int i = 0; i < s.size(); i++) {
            for (LedgerTransaction tx : s.get(i).transactionsFor(reference)) {
                out.add(new Posting(i, tx));
            }
        }
        return out;
    }

    /** @return every account's total balance across shards (main and sub-accounts), by name */
    public Map<String, Long> balances() {
        Map<String, Long> out = new TreeMap<>();
        for (Ledger l : snapshotShards()) {
            l.balances().forEach((k, v) -> out.merge(k, v, Long::sum));
        }
        return out;
    }

    /**
     * @param currency ISO code
     * @return money in flight between the two legs of moves (0 when none is in flight)
     */
    public long clearingBalance(String currency) {
        return balance(clearing(currency));
    }

    /** @return {@link #clearingBalance} for every currency an account was opened in */
    public Map<String, Long> clearingBalances() {
        Map<String, Long> out = new TreeMap<>();
        for (Account a : registry.values()) {
            out.computeIfAbsent(a.currency(), this::clearingBalance);
        }
        return out;
    }

    /** @return per-shard summary rows for views: shard, postings, debits, credits */
    public List<Map<String, Object>> shardSummary() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<Ledger> s = snapshotShards();
        for (int i = 0; i < s.size(); i++) {
            long[] tb = s.get(i).trialBalance();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("shard", i);
            row.put("postings", s.get(i).journal().size());
            row.put("debits", tb[0]);
            row.put("credits", tb[1]);
            out.add(row);
        }
        return out;
    }

    private List<Ledger> snapshotShards() {
        topology.readLock().lock();
        try {
            return List.copyOf(shards);
        } finally {
            topology.readLock().unlock();
        }
    }
}
