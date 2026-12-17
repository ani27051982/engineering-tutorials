package unit;

import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.system.SagaSystem;

/**
 * Small helpers shared by the unit tests: a quiet configuration (fixed delays), a system
 * built from it with some stock, and shortcuts to start sagas and run the clock.
 *
 * @author Animesh Kumar Dubey
 */
final class World {

    private World() {
    }

    /** @return fixed 1.3 ms hops; inventory 1 ms, payment 30 ms, shipping 10 ms; 1 instance, 4 partitions */
    static SagaConfig quiet() {
        SagaConfig c = SagaConfig.defaults();
        c.instances = 1;
        c.partitions = 4;
        c.delaySigma = 0;
        c.serviceSigma = 0;
        return c;
    }

    /**
     * @param c configuration
     * @return a started system with sku-1 (100 units) and sku-rare (1 unit)
     */
    static SagaSystem system(SagaConfig c) {
        SagaSystem s = new SagaSystem(c, null);
        s.inventory().stock("sku-1", 100);
        s.inventory().stock("sku-rare", 1);
        s.start();
        return s;
    }

    static OrderDetails order(String id) {
        return new OrderDetails(id, "sku-1", 1, 1_000, null, null);
    }

    static OrderDetails order(String id, String sku, int qty, String card, String address) {
        return new OrderDetails(id, sku, qty, 1_000, card, address);
    }

    static SagaRecord run(SagaSystem s, Mode mode, OrderDetails o, long ms) {
        s.startSaga(mode, o);
        s.scheduler().runFor(Scheduler.ms(ms));
        return s.saga("saga-" + o.orderId());
    }
}
