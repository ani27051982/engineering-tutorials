package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.Carts;
import com.tutorials.architectures.modules.catalog.Catalog;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.inventory.Inventory;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReservationState;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import com.tutorials.architectures.modules.payments.PaymentProvider;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.Payments;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.modules.payments.ProviderCharge;
import com.tutorials.architectures.psp.FakePaymentProvider;
import com.tutorials.architectures.shared.DependencyException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Each module through its public API, the same code both deployments run.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ModulesTest {

    private final Database db = new Database("shop-db");
    private final CatalogApi catalog = Catalog.create(db.claimSchema(Catalog.MODULE, Catalog.MODULE));
    private final InventoryApi inventory = Inventory.create(db.claimSchema(Inventory.MODULE, Inventory.MODULE));
    private final FakePaymentProvider psp = new FakePaymentProvider();
    private final PaymentsApi payments = Payments.create(db.claimSchema(Payments.MODULE, Payments.MODULE), psp);
    private final CartApi cart = Carts.create(db.claimSchema(Carts.MODULE, Carts.MODULE), catalog);

    ModulesTest() {
        catalog.upsert(new Product("sku-001", "Kettle", 2_500));
        catalog.upsert(new Product("sku-002", "Mug", 800));
        inventory.setStock("sku-001", 3);
        inventory.setStock("sku-002", 10);
    }

    @Test
    void catalogListsAndPrices() {
        assertEquals(List.of("sku-001", "sku-002"), catalog.products(10).stream().map(Product::sku).toList());
        assertEquals(Map.of("sku-001", 2_500L), catalog.prices(List.of("sku-001", "sku-404")));
        assertThrows(IllegalArgumentException.class, () -> new Product("sku-003", "Free", 0));
    }

    @Test
    void cartValidatesTheSkuThroughTheCatalogAndMergesLines() {
        cart.add("alice", "sku-001", 1);
        cart.add("alice", "sku-001", 2);
        cart.add("alice", "sku-002", 1);
        assertEquals(2, cart.cart("alice").lines().size());
        assertEquals(3, cart.cart("alice").lines().get(0).qty());
        assertThrows(NoSuchElementException.class, () -> cart.add("alice", "sku-404", 1));
        assertThrows(IllegalArgumentException.class, () -> cart.add("alice", "sku-002", 101));
        assertTrue(cart.clear("ord-1", "alice", cart.cart("alice").lines()));
        assertTrue(cart.cart("alice").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> cart.clear("ord/1", "alice", List.of()));
    }

    @Test
    void reserveIsAllOrNothingAndIdempotent() {
        assertEquals(ReserveResult.INSUFFICIENT, inventory.reserve("o1", Map.of("sku-001", 4, "sku-002", 1)));
        assertEquals(10, inventory.available("sku-002"), "nothing held when one line is short");
        assertEquals(ReserveResult.RESERVED, inventory.reserve("o2", Map.of("sku-001", 2)));
        assertEquals(ReserveResult.RESERVED, inventory.reserve("o2", Map.of("sku-001", 2)), "a retry");
        assertEquals(1, inventory.available("sku-001"), "held once");
        assertTrue(inventory.commit("o2"));
        assertFalse(inventory.commit("o2"), "commit is idempotent too");
        assertEquals(ReservationState.COMMITTED, inventory.reservation("o2").orElseThrow());
        assertThrows(IllegalStateException.class, () -> inventory.release("o2"), "sold stock is not released");
        assertEquals(1, inventory.available("sku-001"));
    }

    @Test
    void releaseBeforeReserveLeavesATombstoneThatRefusesTheLateReserve() {
        assertFalse(inventory.release("o9"), "nothing held yet (the reserve call is still on the wire)");
        assertEquals(ReserveResult.ALREADY_RELEASED, inventory.reserve("o9", Map.of("sku-001", 1)));
        assertEquals(3, inventory.available("sku-001"), "the late reserve did not leak a unit");
    }

    @Test
    void chargeIsIdempotentByPaymentId() {
        PaymentResult first = payments.charge("ord-1", "alice", 2_500);
        PaymentResult again = payments.charge("ord-1", "alice", 2_500);
        assertEquals(PaymentStatus.APPROVED, first.status());
        assertFalse(first.duplicate());
        assertTrue(again.duplicate());
        assertEquals(1, psp.approvedCharges(), "charged once");
        assertEquals(PaymentStatus.DECLINED, payments.charge("ord-2", "declined-bob", 800).status());
    }

    @Test
    void refundIfChargedVoidsAnUnknownPaymentSoALateChargeIsRefused() {
        assertEquals(PaymentStatus.VOIDED, payments.refundIfCharged("ord-3"));
        PaymentResult late = payments.charge("ord-3", "alice", 2_500);
        assertTrue(late.duplicate());
        assertEquals(PaymentStatus.VOIDED, late.status());
        assertEquals(0, psp.moneyKept());
        payments.charge("ord-4", "alice", 2_500);
        assertEquals(PaymentStatus.REFUNDED, payments.refundIfCharged("ord-4"));
        assertEquals(0, psp.moneyKept());
    }

    @Test
    void aChargeThatRacesWithTheVoidOfAnUnknownPaymentIsNotRecordedAsTaken() {
        // Found in review: the void asked the provider first and stored the tombstone afterwards.
        // A charge in between was refunded at the provider, but stayed APPROVED in our table.
        PaymentsApi[] racing = new PaymentsApi[1];
        racing[0] = Payments.create(new Database("payments-db").claimSchema(Payments.MODULE, Payments.MODULE),
                new PaymentProvider() {
                    @Override
                    public ProviderCharge charge(String key, String userId, long amountCents) {
                        return psp.charge(key, userId, amountCents);
                    }

                    @Override
                    public boolean refund(String key) {
                        racing[0].charge(key, "alice", 100);
                        return psp.refund(key);
                    }
                });
        racing[0].refundIfCharged("ord-6");
        assertEquals(PaymentStatus.VOIDED, racing[0].payment("ord-6").orElseThrow().status());
        assertEquals(0, psp.moneyKept());
        assertEquals(List.of(), racing[0].unsettled());
    }

    @Test
    void aProviderTimeoutLeavesThePaymentPendingAndTheVoidFixesIt() {
        psp.setTimeoutMs(5);
        psp.setLatencyMs(20);
        DependencyException e = assertThrows(DependencyException.class, () -> payments.charge("ord-5", "alice", 100));
        assertEquals(DependencyException.Kind.TIMEOUT, e.kind());
        assertEquals(PaymentStatus.PENDING, payments.payment("ord-5").orElseThrow().status());
        psp.setLatencyMs(0);
        assertEquals(1, psp.moneyKept() > 0 ? 1 : 0, "the provider did take the money");
        payments.refundIfCharged("ord-5");
        assertEquals(0, psp.moneyKept(), "and gave it back");
    }
}
