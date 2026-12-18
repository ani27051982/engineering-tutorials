package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.core.RetryPolicy;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Step;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The configuration object: production defaults, and a copy that carries every field but shares
 * no mutable state with the original.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SagaConfigTest {

    @Test
    void defaultsHaveEverySafetySwitchOn() {
        SagaConfig c = SagaConfig.defaults();
        assertTrue(c.dedupe && c.fencing && c.durableLog && c.tombstones && c.reuseCommandId && c.semanticLock);
        assertEquals(RetryPolicy.DEFAULT, c.retry);
        assertEquals(1_000_000L, c.stepTimeout.get(Step.CHARGE));
        assertEquals(0.0, c.drop);
    }

    @Test
    void copyCarriesEveryFieldAndOwnsItsTimeoutMap() {
        SagaConfig c = SagaConfig.defaults();
        c.seed = 7;
        c.partitions = 3;
        c.instances = 2;
        c.leaseTtl = 11;
        c.retry = new RetryPolicy(1, 2, false);
        c.stepTimeout.put(Step.SHIP, 42L);
        c.maxReserveAttempts = 9;
        c.sweepInterval = 12;
        c.stuckAfter = 13;
        c.dedupe = false;
        c.fencing = false;
        c.durableLog = false;
        c.tombstones = false;
        c.reuseCommandId = false;
        c.semanticLock = false;
        c.drop = 0.1;
        c.duplicate = 0.2;
        c.minDelay = 14;
        c.medianDelay = 15;
        c.delaySigma = 0.3;
        c.maxDelay = 16;
        c.inventoryTransient = 0.4;
        c.paymentTransient = 0.5;
        c.shippingTransient = 0.6;
        c.declineRate = 0.7;
        c.shippingOutageFrom = 17;
        c.shippingOutageTo = 18;
        c.inventoryService = 19;
        c.paymentService = 20;
        c.shippingService = 21;
        c.serviceSigma = 0.8;
        c.trace = false;

        SagaConfig d = c.copy();
        assertEquals(7, d.seed);
        assertEquals(3, d.partitions);
        assertEquals(2, d.instances);
        assertEquals(11, d.leaseTtl);
        assertEquals(new RetryPolicy(1, 2, false), d.retry);
        assertEquals(c.stepTimeout, d.stepTimeout);
        assertEquals(9, d.maxReserveAttempts);
        assertEquals(12, d.sweepInterval);
        assertEquals(13, d.stuckAfter);
        assertFalse(d.dedupe || d.fencing || d.durableLog || d.tombstones || d.reuseCommandId || d.semanticLock);
        assertEquals(0.1, d.drop);
        assertEquals(0.2, d.duplicate);
        assertEquals(14, d.minDelay);
        assertEquals(15, d.medianDelay);
        assertEquals(0.3, d.delaySigma);
        assertEquals(16, d.maxDelay);
        assertEquals(0.4, d.inventoryTransient);
        assertEquals(0.5, d.paymentTransient);
        assertEquals(0.6, d.shippingTransient);
        assertEquals(0.7, d.declineRate);
        assertEquals(17, d.shippingOutageFrom);
        assertEquals(18, d.shippingOutageTo);
        assertEquals(19, d.inventoryService);
        assertEquals(20, d.paymentService);
        assertEquals(21, d.shippingService);
        assertEquals(0.8, d.serviceSigma);
        assertFalse(d.trace);

        // The timeout map is a fresh map: changing the copy leaves the original alone.
        assertNotSame(c.stepTimeout, d.stepTimeout);
        d.stepTimeout.put(Step.SHIP, 1L);
        assertEquals(42L, c.stepTimeout.get(Step.SHIP));
    }
}
