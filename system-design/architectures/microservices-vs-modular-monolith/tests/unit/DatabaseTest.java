package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.db.ConflictException;
import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.db.SchemaOwnershipException;
import com.tutorials.architectures.db.Tx;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The in-memory database: a schema per module that only its owner can claim, local ACID
 * transactions, and optimistic concurrency control (read versions checked at commit).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatabaseTest {

    @Test
    void aSchemaBelongsToOneModule() {
        Database db = new Database("shop-db");
        Schema s = db.claimSchema("inventory", "inventory");
        assertEquals("inventory", s.owner());
        assertEquals(s.name(), db.claimSchema("inventory", "inventory").name(), "the owner may claim it again");
        assertThrows(SchemaOwnershipException.class, () -> db.claimSchema("inventory", "orders"),
                "orders must call inventory's API, not read its tables");
    }

    @Test
    void schemasDoNotSeeEachOthersTables() {
        Database db = new Database("shop-db");
        Schema a = db.claimSchema("cart", "cart");
        Schema b = db.claimSchema("orders", "orders");
        a.inTransaction(() -> {
            a.put("rows", "k", "cart value");
            return null;
        });
        assertNull(b.get("rows", "k", String.class), "same table name, different schema: no cross-module reads");
        assertEquals("cart value", a.get("rows", "k", String.class));
    }

    @Test
    void aTransactionAcrossSchemasCommitsOrRollsBackAsOne() {
        Database db = new Database("shop-db");
        Schema a = db.claimSchema("inventory", "inventory");
        Schema b = db.claimSchema("orders", "orders");
        assertThrows(IllegalStateException.class, () -> a.inTransaction(() -> {
            a.put("stock", "sku-001", 9);
            b.inTransaction(() -> {
                b.put("orders", "o1", "CONFIRMED");
                return null;
            });
            throw new IllegalStateException("fail after both writes");
        }));
        assertNull(a.get("stock", "sku-001", Integer.class));
        assertNull(b.get("orders", "o1", String.class));
        assertEquals(1, db.rollbacks());
        a.inTransaction(() -> {
            a.put("stock", "sku-001", 9);
            b.inTransaction(() -> {
                b.put("orders", "o1", "CONFIRMED");
                return null;
            });
            return null;
        });
        assertEquals(9, a.get("stock", "sku-001", Integer.class));
        assertEquals("CONFIRMED", b.get("orders", "o1", String.class));
        assertEquals(1, db.commits(), "the inner call joined the outer transaction");
    }

    @Test
    void optimisticConcurrencyRejectsTheSecondWriterOfARowBothRead() {
        Database db = new Database("shop-db");
        Schema s = db.claimSchema("inventory", "inventory");
        s.inTransaction(() -> {
            s.put("stock", "sku-001", 1);
            return null;
        });
        Tx t1 = db.begin();
        Tx t2 = db.begin();
        db.bind(t1, () -> {
            s.put("stock", "sku-001", s.get("stock", "sku-001", Integer.class) - 1);
            return null;
        });
        db.bind(t2, () -> {
            s.put("stock", "sku-001", s.get("stock", "sku-001", Integer.class) - 1);
            return null;
        });
        db.commit(t1);
        assertThrows(ConflictException.class, () -> db.commit(t2));
        assertEquals(0, s.get("stock", "sku-001", Integer.class));
    }

    @Test
    void aRowDeletedAndInsertedAgainIsAnotherVersion() {
        Database db = new Database("shop-db");
        Schema s = db.claimSchema("cart", "cart");
        s.put("carts", "ann", "kettle");
        Tx slow = db.begin();
        db.bind(slow, () -> {
            s.put("carts", "ann", s.get("carts", "ann", String.class) + " and mug");
            return null;
        });
        s.delete("carts", "ann");
        s.put("carts", "ann", "lamp");
        assertThrows(ConflictException.class, () -> db.commit(slow), "it read a cart that no longer exists");
        assertEquals("lamp", s.get("carts", "ann", String.class));
    }

    @Test
    void withoutReadValidationBothCommitAndOneDecrementIsLost() {
        Database db = new Database("shop-db", false);
        Schema s = db.claimSchema("inventory", "inventory");
        s.inTransaction(() -> {
            s.put("stock", "sku-001", 2);
            return null;
        });
        Tx t1 = db.begin();
        Tx t2 = db.begin();
        for (Tx t : new Tx[] {t1, t2}) {
            db.bind(t, () -> {
                s.put("stock", "sku-001", s.get("stock", "sku-001", Integer.class) - 1);
                return null;
            });
        }
        db.commit(t1);
        db.commit(t2);
        assertEquals(1, s.get("stock", "sku-001", Integer.class), "two sales, one decrement: the lost update");
    }

    @Test
    void retriedTransactionsSucceedAfterAConflict() {
        Database db = new Database("shop-db");
        Schema s = db.claimSchema("inventory", "inventory");
        s.inTransaction(() -> {
            s.put("stock", "sku-001", 5);
            return null;
        });
        int[] attempts = {0};
        int left = s.inTransaction(3, () -> {
            int v = s.get("stock", "sku-001", Integer.class);
            if (attempts[0]++ == 0) {
                Tx other = db.begin(); // another writer sneaks in between our read and our commit
                Thread t = new Thread(() -> db.bind(other, () -> {
                    s.put("stock", "sku-001", 4);
                    return null;
                }));
                t.start();
                try {
                    t.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                db.commit(other);
            }
            s.put("stock", "sku-001", v - 1);
            return v - 1;
        });
        assertEquals(2, attempts[0]);
        assertEquals(3, left, "the retry read 4 and wrote 3");
        assertTrue(db.stats().get("conflicts") >= 1, db.stats().toString());
    }
}
