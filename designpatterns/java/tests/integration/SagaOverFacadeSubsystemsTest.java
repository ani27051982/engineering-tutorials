package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import microservices.saga.SagaOrchestrator;
import microservices.saga.SagaResult;
import microservices.saga.SagaStatus;
import microservices.saga.SagaStep;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import structural.facade.Inventory;
import structural.facade.PaymentService;
import structural.facade.ShippingService;

/**
 * The facade's subsystems treated as three separate "services" and coordinated by a saga.
 * A failing payment must compensate the stock reservation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SagaOverFacadeSubsystemsTest {

    private Inventory inventory;
    private PaymentService payments;
    private ShippingService shipping;

    @BeforeEach
    void setUp() {
        inventory = new Inventory();
        inventory.addStock("LAMP", 4);
        payments = new PaymentService();
        shipping = new ShippingService();
    }

    private SagaOrchestrator orderSaga(String customer, int qty, String address) {
        String[] txId = new String[1]; // filled by the charge step, read by its compensation
        return new SagaOrchestrator(List.of(
                SagaStep.of("reserve_stock",
                        () -> inventory.reserve("LAMP", qty),
                        () -> inventory.release("LAMP", qty)),
                SagaStep.of("charge_card",
                        () -> txId[0] = payments.charge(customer, 2500L * qty),
                        () -> payments.refund(txId[0])),
                SagaStep.of("ship",
                        () -> shipping.ship("order-1", address),
                        () -> {
                            // last step: never compensated, because a failing last step did not complete
                        })));
    }

    @Test
    void successfulOrderChangesEverySubsystem() {
        SagaResult r = orderSaga("ann", 2, "1 Main St").run();
        assertEquals(SagaStatus.COMPLETED, r.status());
        assertEquals(2, inventory.available("LAMP"));
        assertEquals(5000, payments.totalChargedCents());
        assertEquals(1, shipping.shipmentCount());
    }

    @Test
    void failingPaymentRestoresStock() {
        payments.declineCustomer("mallory");
        SagaResult r = orderSaga("mallory", 3, "1 Main St").run();
        assertEquals(SagaStatus.COMPENSATED, r.status());
        assertEquals(List.of("do:reserve_stock", "fail:charge_card", "undo:reserve_stock"), r.log());
        assertEquals(4, inventory.available("LAMP"));
        assertEquals(0, payments.totalChargedCents());
        assertEquals(0, shipping.shipmentCount());
    }

    @Test
    void failingShipmentRefundsAndRestoresStock() {
        SagaResult r = orderSaga("ann", 1, "").run();
        assertEquals(List.of("do:reserve_stock", "do:charge_card", "fail:ship", "undo:charge_card",
                "undo:reserve_stock"), r.log());
        assertEquals(4, inventory.available("LAMP"));
        assertEquals(0, payments.totalChargedCents());
    }
}
