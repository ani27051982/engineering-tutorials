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
import java.util.Set;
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
}
