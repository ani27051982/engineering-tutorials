package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.ledger.AccountType;
import com.tutorials.payments.ledger.Entry;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.sharding.ShardMap;
import com.tutorials.payments.sharding.ShardedLedger;
import com.tutorials.payments.support.ManualClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The sharded ledger: slot map, shard-local captures, cross-shard moves, hot accounts.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ShardingTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-11-27T12:00:00Z"));
    private final ShardedLedger ledger = new ShardedLedger(clock, 4);

    private static List<String> merchants(int n) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(Accounts.merchantPayable("m_" + i, "USD"));
        }
        return out;
    }

    private String twoAccountsOnDifferentShards(Set<String> out) {
        String first = null;
        for (String a : merchants(50)) {
            ledger.open(a, AccountType.LIABILITY, "USD");
            if (first == null) {
                first = a;
            } else if (ledger.shardOf(a) != ledger.shardOf(first)) {
                out.add(first);
                out.add(a);
                return a;
            }
        }
        throw new AssertionError("no two shards");
    }

    @Test
    void slotsAreSpreadEvenlyAndAnAccountAlwaysMapsToTheSameShard() {
        ShardMap map = ShardMap.of(4);
        int[] slots = map.slotsPerShard();
        assertEquals(List.of(64, 64, 64, 64), List.of(slots[0], slots[1], slots[2], slots[3]));
        assertEquals(map.shardOf("merchant_payable:m_7:USD"), map.shardOf("merchant_payable:m_7:USD"));
    }

    @Test
    void growingTheSlotMapMovesOnlyTheSlotsTheNewShardTakes() {
        ShardMap four = ShardMap.of(4);
        ShardMap five = four.rebalance(5);
        int moved = four.slotsMovedTo(five);
        assertTrue(moved <= ShardMap.SLOTS / 5 + 4, "moved " + moved);
        // Re-hashing with modulo would move most accounts instead.
        assertTrue(ShardMap.movedByModulo(merchants(10_000), 4, 5) > 7_000);
    }

    @Test
    void aCapturePostsOnOneShardBecausePlatformAccountsAreShardLocal() {
        ledger.capture("pay_1", "ch_1", "m_1", "USD", 10_000, 320);
        assertEquals(1, ledger.transactionsFor("pay_1").size());
        assertEquals(0, ledger.imbalance());
        assertEquals(9_680, ledger.balance(Accounts.merchantPayable("m_1", "USD")));
        assertTrue(ShardedLedger.isShardLocal(Accounts.pspReceivable("USD")));
    }

    @Test
    void anEntryThatSpansTwoShardsIsRejected() {
        Set<String> pair = new HashSet<>();
        twoAccountsOnDifferentShards(pair);
        List<String> two = new ArrayList<>(pair);
        assertThrows(IllegalArgumentException.class, () -> ledger.post(two.get(0), "TRANSFER", "x", "x",
                List.of(Entry.debit(two.get(0), 100), Entry.credit(two.get(1), 100))));
    }

    @Test
    void aCrossShardMoveIsTwoBalancedLegsThroughClearingAndIsIdempotent() {
        Set<String> pair = new HashSet<>();
        twoAccountsOnDifferentShards(pair);
        List<String> two = new ArrayList<>(pair);
        String from = two.get(0);
        String to = two.get(1);
        ledger.capture("pay_1", "ch_1", from.split(":")[1], "USD", 10_000, 320);
        ledger.move("mv-1", from, to, 4_000, "USD");
        ledger.move("mv-1", from, to, 4_000, "USD");
        assertEquals(5_680, ledger.balance(from));
        assertEquals(4_000, ledger.balance(to));
        assertEquals(0, ledger.clearingBalance("USD"));
        assertEquals(0, ledger.imbalance());
        for (int s = 0; s < 4; s++) {
            assertEquals(0, ledger.shardImbalance(s), "every shard balances on its own");
        }
    }

    @Test
    void aCrashBetweenLegsLeavesMoneyInClearingUntilRecoveryPostsTheSecondLeg() {
        Set<String> pair = new HashSet<>();
        twoAccountsOnDifferentShards(pair);
        List<String> two = new ArrayList<>(pair);
        ledger.capture("pay_1", "ch_1", two.get(0).split(":")[1], "USD", 10_000, 320);
        ledger.crashBetweenLegs(id -> id.equals("mv-2"));
        assertThrows(ShardedLedger.SimulatedCrash.class, () -> ledger.move("mv-2", two.get(0), two.get(1), 1_000,
                "USD"));
        assertEquals(1_000, ledger.clearingBalance("USD"), "in flight: still balanced, money in clearing");
        assertEquals(0, ledger.imbalance());
        assertEquals(1, ledger.inFlightMoves().size());
        assertEquals(1, ledger.completeInFlightMoves());
        assertEquals(0, ledger.completeInFlightMoves());
        assertEquals(0, ledger.clearingBalance("USD"));
        assertEquals(1_000, ledger.balance(two.get(1)));
    }

    @Test
    void hotAccountSubAccountsSpreadCapturesAndTheRollUpKeepsTheBooksBalanced() {
        String hot = ledger.merchantAccount("m_hot", "USD");
        ledger.splitHotAccount(hot, 8);
        long expected = 0;
        Set<Integer> shardsUsed = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            ledger.capture("pay_" + i, "ch_" + i, "m_hot", "USD", 1_000 + i, 59);
            expected += 1_000 + i - 59;
        }
        for (int i = 0; i < 8; i++) {
            shardsUsed.add(ledger.shardOf(ShardedLedger.subAccount(hot, i)));
        }
        assertTrue(shardsUsed.size() > 1, "sub-accounts live on several shards");
        assertEquals(0, ledger.balance(hot), "main account untouched until the roll-up");
        assertEquals(expected, ledger.exactBalance(hot));
        assertEquals(expected, ledger.rollUp(hot));
        assertEquals(expected, ledger.balance(hot));
        assertEquals(expected, ledger.exactBalance(hot));
        assertEquals(0, ledger.imbalance());
        assertEquals(0, ledger.clearingBalance("USD"));
    }

    @Test
    void readingOnlyTheMainAccountOfASplitMerchantIsStaleUntilTheRollUp() {
        // The consistency choice: credits go to sub-accounts, so a payout that reads the
        // main row alone underpays. exactBalance (main + subs) or a roll-up first fixes it.
        String hot = ledger.merchantAccount("m_hot", "USD");
        ledger.splitHotAccount(hot, 4);
        ledger.capture("pay_1", "ch_1", "m_hot", "USD", 10_000, 320);
        assertNotEquals(ledger.exactBalance(hot), ledger.balance(hot));
        ledger.rollUp(hot);
        assertEquals(ledger.exactBalance(hot), ledger.balance(hot));
    }

    @Test
    void aRefundAfterTheSplitDebitsTheMainAccountAndTheRollUpHandlesTheDifference() {
        String hot = ledger.merchantAccount("m_hot", "USD");
        ledger.splitHotAccount(hot, 4);
        ledger.capture("pay_1", "ch_1", "m_hot", "USD", 10_000, 320);
        ledger.refund("pay_1", "re_1", "m_hot", "USD", 2_000);
        assertEquals(-2_000, ledger.balance(hot));
        assertEquals(7_680, ledger.exactBalance(hot));
        ledger.rollUp(hot);
        assertEquals(7_680, ledger.balance(hot));
        assertEquals(0, ledger.imbalance());
    }

    @Test
    void growingTheLedgerCarriesBalancesToTheirNewShardsWithoutChangingThem() {
        for (int i = 0; i < 200; i++) {
            ledger.capture("pay_" + i, "ch_" + i, "m_" + i, "USD", 5_000, 175);
        }
        long before = ledger.balances().entrySet().stream()
                .filter(e -> e.getKey().startsWith("merchant_payable:")).mapToLong(e -> e.getValue()).sum();
        int carried = ledger.rebalance(5);
        assertTrue(carried > 0 && carried < 100, "only accounts on moved slots: " + carried);
        assertEquals(5, ledger.shardCount());
        for (int i = 0; i < 200; i++) {
            assertEquals(4_825, ledger.balance(Accounts.merchantPayable("m_" + i, "USD")));
        }
        long after = ledger.balances().entrySet().stream()
                .filter(e -> e.getKey().startsWith("merchant_payable:")).mapToLong(e -> e.getValue()).sum();
        assertEquals(before, after);
        assertEquals(0, ledger.imbalance());
        assertEquals(0, ledger.clearingBalance("USD"));
        ledger.capture("pay_new", "ch_new", "m_3", "USD", 1_000, 59);
        assertEquals(4_825 + 941, ledger.balance(Accounts.merchantPayable("m_3", "USD")));
    }

    @Test
    void aMoveWhoseFirstLegIsRefusedInventsNoMoneyAndCanBeRetried() {
        // Bug: the move counted as in flight before its first leg, and as done before its last: recovery
        // credited money nobody had been debited, and a retry of a refused move did nothing.
        String from = Accounts.merchantPayable("m_1", "USD"); // not opened yet
        String[] to = new String[2]; // one on another shard, one on the same
        for (int i = 2; to[0] == null || to[1] == null; i++) {
            String a = Accounts.merchantPayable("m_" + i, "USD");
            to[ledger.shardOf(a) == ledger.shardOf(from) ? 1 : 0] = a;
        }
        for (String target : to) {
            ledger.open(target, AccountType.LIABILITY, "USD");
            assertThrows(NoSuchElementException.class, () -> ledger.move("mv-" + target, from, target, 1_000, "USD"));
        }
        assertEquals(0, ledger.completeInFlightMoves());
        assertEquals(0, ledger.clearingBalance("USD"));
        ledger.open(from, AccountType.LIABILITY, "USD");
        for (String target : to) {
            assertEquals(0, ledger.balance(target));
            ledger.move("mv-" + target, from, target, 1_000, "USD");
            assertEquals(1_000, ledger.balance(target));
        }
        assertEquals(-2_000, ledger.balance(from));
    }

    @Test
    void aMoveWhoseSecondLegCouldNeverBePostedIsRefusedBeforeItsFirst() {
        // Bug: a move to an account that does not exist debited the payer, failed at the other end, and
        // left the money in clearing for good.
        String hot = hotMerchant(8);
        String from = ledger.merchantAccount("m_1", "USD");
        List<String> elsewhere = merchants(50).stream().filter(a -> ledger.shardOf(a) != ledger.shardOf(from)).toList();
        String missing = elsewhere.get(0);
        String euro = elsewhere.get(1);
        ledger.open(euro, AccountType.LIABILITY, "EUR");
        assertThrows(NoSuchElementException.class, () -> ledger.move("mv-1", from, missing, 1_000, "USD"));
        assertThrows(IllegalArgumentException.class, () -> ledger.move("mv-2", from, euro, 1_000, "USD"));
        assertEquals(0, ledger.balance(from));
        assertEquals(0, ledger.clearingBalance("USD"));
        assertEquals(8 * 941, ledger.rollUp(hot), "nothing is left that recovery would stumble over");
        ledger.open(missing, AccountType.LIABILITY, "USD");
        ledger.move("mv-1", from, missing, 1_000, "USD");
        assertEquals(1_000, ledger.balance(missing));
    }

    @Test
    void growingTheLedgerFinishesTheMovesInFlightFirst() {
        // Bug: the second leg still named the old shard after the target account had moved, was refused, and
        // the money stayed in clearing for good.
        ShardMap five = ledger.shardMap().rebalance(5);
        String from = ledger.merchantAccount("m_1", "USD");
        String to = merchants(500).stream().filter(a -> five.shardOf(a) != ledger.shardOf(a)
                && ledger.shardOf(a) != ledger.shardOf(from)).findFirst().orElseThrow();
        ledger.open(to, AccountType.LIABILITY, "USD");
        ledger.capture("pay_1", "ch_1", "m_1", "USD", 10_000, 320);
        ledger.crashBetweenLegs(id -> id.equals("mv-1"));
        assertThrows(ShardedLedger.SimulatedCrash.class, () -> ledger.move("mv-1", from, to, 5_000, "USD"));
        ledger.rebalance(5);
        ledger.completeInFlightMoves();
        assertEquals(5_000, ledger.balance(to));
        assertEquals(0, ledger.clearingBalance("USD"));
        assertEquals(0, ledger.inFlightMoves().size());
    }

    private String hotMerchant(int captures) {
        String hot = ledger.merchantAccount("m_hot", "USD");
        ledger.splitHotAccount(hot, 8);
        for (int i = 0; i < captures; i++) {
            ledger.capture("pay_" + i, "ch_" + i, "m_hot", "USD", 1_000, 59);
        }
        return hot;
    }

    @Test
    void theExactBalanceCountsARollUpThatStoppedBetweenItsLegs() {
        String hot = hotMerchant(40);
        ledger.crashBetweenLegs(id -> true);
        assertThrows(ShardedLedger.SimulatedCrash.class, () -> ledger.rollUp(hot));
        assertEquals(40 * 941, ledger.exactBalance(hot));
        ledger.crashBetweenLegs(id -> false);
        ledger.rollUp(hot); // finishes the interrupted move, too
        assertEquals(40 * 941, ledger.balance(hot));
        assertEquals(0, ledger.clearingBalance("USD"));
    }

    @Test
    void theExactBalanceCountsARebalanceThatStoppedBetweenItsLegs() {
        // Both signs: the main row of a split merchant is negative after a refund, until the roll-up.
        String hot = hotMerchant(40);
        ledger.refund("pay_0", "re_0", "m_hot", "USD", 1_000);
        long owed = 40 * 941 - 1_000;
        int crashes = 0;
        for (boolean crashed = true; crashed; crashes++) {
            AtomicLong once = new AtomicLong(1);
            ledger.crashBetweenLegs(id -> once.getAndDecrement() == 1);
            try {
                ledger.rebalance(ShardMap.SLOTS);
                crashed = false;
            } catch (ShardedLedger.SimulatedCrash e) {
                assertEquals(owed, ledger.exactBalance(hot), e.getMessage());
            }
        }
        assertTrue(crashes > 2, "every row that moves was caught between its legs");
        assertEquals(owed, ledger.exactBalance(hot));
    }

    @Test
    void anExactReadDuringARollUpWaitsForItInsteadOfMissingTheMoneyOnItsWay() throws Exception {
        String hot = hotMerchant(40);
        AtomicLong seen = new AtomicLong(-1);
        Thread reader = new Thread(() -> seen.set(ledger.exactBalance(hot)));
        ledger.crashBetweenLegs(id -> { // not a crash: a look at the ledger between two legs
            if (reader.getState() == Thread.State.NEW) {
                reader.start();
                while (reader.getState() == Thread.State.RUNNABLE) {
                    Thread.onSpinWait(); // until it has its answer or waits for ours
                }
                assertEquals(-1, seen.get(), "no answer while money is between two rows");
            }
            return false;
        });
        assertEquals(40 * 941, ledger.rollUp(hot));
        reader.join();
        assertEquals(40 * 941, seen.get());
    }

    @Test
    void twoRollUpsAtOnceMoveEveryBalanceOnce() throws Exception {
        // Bug: both read the same sub-balance and both moved it, so the main row, which a payout reads
        // after a roll-up, was too high. A race: the old code failed here within a few rounds.
        String hot = hotMerchant(0);
        long owed = 0;
        for (int round = 0; round < 300; round++) {
            for (int i = 0; i < 16; i++) {
                ledger.capture("pay_" + round + "_" + i, "ch_" + round + "_" + i, "m_hot", "USD", 1_000, 59);
            }
            owed += 16 * 941;
            AtomicLong moved = new AtomicLong();
            CountDownLatch bothRunning = new CountDownLatch(2);
            Runnable rollUp = () -> {
                bothRunning.countDown();
                while (bothRunning.getCount() > 0) {
                    Thread.onSpinWait();
                }
                moved.addAndGet(ledger.rollUp(hot));
            };
            Thread other = new Thread(rollUp);
            other.start();
            rollUp.run();
            other.join();
            assertEquals(16 * 941, moved.get(), "moved once, round " + round);
            assertEquals(owed, ledger.balance(hot), "main row after the roll-ups, round " + round);
        }
    }

    @Test
    void aSplitAccountCannotBeSplitIntoFewerSubAccounts() {
        // Bug: the sub-accounts above the new number, and their money, were no longer counted or rolled up.
        String hot = hotMerchant(40);
        assertThrows(IllegalArgumentException.class, () -> ledger.splitHotAccount(hot, 4));
        ledger.splitHotAccount(hot, 16);
        assertEquals(40 * 941, ledger.exactBalance(hot));
        assertEquals(40 * 941, ledger.rollUp(hot));
    }
}
