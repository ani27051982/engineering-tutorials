package com.tutorials.saga;

import com.tutorials.saga.core.RetryPolicy;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Step;
import com.tutorials.saga.http.SagaHttpServer;
import com.tutorials.saga.metrics.Metrics;
import com.tutorials.saga.system.RealTimeDriver;
import com.tutorials.saga.system.SagaSystem;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * Starts the saga service on port 18101 (or the port given as the first argument):
 * {@code java -cp target/classes com.tutorials.saga.SagaApplication}.
 *
 * <p>In-process: the bus, inventory, payment and shipping, the order service with its
 * choreography tracker, four orchestrator instances sharing 16 partitions by lease, and
 * the saga log, all on one clock kept by a {@link RealTimeDriver}. The bus starts quiet (no drops,
 * no duplicates); {@code POST /faults} turns faults on. One JSON log line per request and
 * per saga event goes to standard output.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaApplication {

    /** The running pieces, so tests and the HTTP load run can start and stop them. */
    public record Running(SagaSystem system, RealTimeDriver driver, SagaHttpServer server) {

        /** Stops the server and the driver. */
        public void stop() {
            server.stop();
            driver.stop();
        }
    }

    private SagaApplication() {
    }

    /**
     * @return the settings of the demo service: 16 partitions, 4 instances, 2 s leases,
     *         sub-millisecond bus and services so a saga takes a few milliseconds, and step
     *         timeouts scaled down to match (50 ms reserve, 200 ms charge, 100 ms ship;
     *         back-off from 20 ms)
     */
    public static SagaConfig demoConfig() {
        SagaConfig c = SagaConfig.defaults();
        c.seed = 18101;
        c.partitions = 16;
        c.instances = 4;
        c.minDelay = 200;
        c.medianDelay = 400;
        c.delaySigma = 0.5;
        c.inventoryService = 200;
        c.paymentService = 1_500;
        c.shippingService = 800;
        c.stepTimeout.put(Step.RESERVE, 50_000L);
        c.stepTimeout.put(Step.CHARGE, 200_000L);
        c.stepTimeout.put(Step.SHIP, 100_000L);
        c.stepTimeout.put(Step.COMMIT, 50_000L);
        c.stepTimeout.put(Step.RELEASE, 50_000L);
        c.retry = new RetryPolicy(20_000, 1_000_000, true);
        return c;
    }

    /**
     * Builds and starts everything.
     *
     * @param port   TCP port, 0 for any free one
     * @param config settings
     * @param log    receives JSON log lines
     * @return the running pieces
     * @throws IOException if the port cannot be bound
     */
    public static Running start(int port, SagaConfig config, Consumer<String> log) throws IOException {
        SagaSystem system = new SagaSystem(config, log);
        for (int i = 1; i <= 20; i++) {
            system.inventory().stock("sku-" + i, 1_000_000);
        }
        system.inventory().stock("sku-limited", 5);
        Metrics metrics = new Metrics();
        system.registerMetrics(metrics);
        RealTimeDriver driver = new RealTimeDriver(system);
        synchronized (system) {
            system.start();
        }
        driver.start();
        SagaHttpServer server = new SagaHttpServer(port, system, driver, metrics, log);
        server.start();
        return new Running(system, driver, server);
    }

    /**
     * Entry point.
     *
     * @param args optional port
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 18101;
        Running r = start(port, demoConfig(), System.out::println);
        System.out.println("saga service listening on http://127.0.0.1:" + r.server().port());
    }
}
