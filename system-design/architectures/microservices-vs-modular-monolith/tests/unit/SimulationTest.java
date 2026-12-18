package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.sim.Capacity;
import com.tutorials.architectures.sim.CostModel;
import com.tutorials.architectures.sim.Engine;
import com.tutorials.architectures.sim.Links;
import com.tutorials.architectures.sim.Pool;
import com.tutorials.architectures.sim.Simulation.Architecture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The building blocks of the load simulation: the event scheduler, resource pools, the
 * simulated network and the capacity calculator.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SimulationTest {

    @Test
    void eventsRunInTimeOrderAndTiesInScheduleOrder() {
        Engine e = new Engine();
        List<String> seen = new ArrayList<>();
        e.at(20, () -> seen.add("b"));
        e.at(10, () -> seen.add("a"));
        e.at(20, () -> seen.add("c"));
        e.at(10, () -> e.after(5, () -> seen.add("a+5")));
        e.runUntil(100);
        assertEquals(List.of("a", "a+5", "b", "c"), seen);
        assertEquals(100, e.now());
    }

    @Test
    void aFullPoolQueuesThenRefuses() {
        Engine e = new Engine();
        Pool p = new Pool(e, 1, 1);
        List<String> got = new ArrayList<>();
        assertTrue(p.acquire(() -> got.add("first")));
        assertTrue(p.acquire(() -> got.add("second")), "queued");
        assertFalse(p.acquire(() -> got.add("third")), "the queue is full: refused");
        assertEquals(List.of("first"), got);
        e.at(7, p::release);
        e.runUntil(10);
        assertEquals(List.of("first", "second"), got);
        assertEquals(1, p.rejected());
        assertFalse(p.tryAcquire(), "a bulkhead never waits");
    }

    @Test
    void poolIntegratesBusyTime() {
        Engine e = new Engine();
        Pool p = new Pool(e, 2, 0);
        p.acquire(() -> { });
        e.at(10, p::release);
        e.runUntil(20);
        assertEquals(10, p.busyArea());
    }

    @Test
    void linksCountCallsAndInjectTheFailureAnRpcWouldRaise() {
        Links links = new Links();
        CatalogApi real = new CatalogApi() {
            @Override
            public List<com.tutorials.architectures.modules.catalog.Product> products(int limit) {
                return List.of();
            }

            @Override
            public Optional<com.tutorials.architectures.modules.catalog.Product> product(String sku) {
                return Optional.empty();
            }

            @Override
            public Map<String, Long> prices(java.util.Collection<String> skus) {
                return Map.of();
            }

            @Override
            public void upsert(com.tutorials.architectures.modules.catalog.Product p) {
            }
        };
        CatalogApi remote = links.wrap("catalog", CatalogApi.class, real);
        assertEquals(List.of(), remote.products(3));
        links.fail("catalog", DependencyException.Kind.TIMEOUT);
        DependencyException e = assertThrows(DependencyException.class, () -> remote.products(3));
        assertEquals(DependencyException.Kind.TIMEOUT, e.kind());
        links.heal("catalog");
        remote.products(3);
        assertEquals(3, links.calls("catalog"));
    }

    @Test
    void microservicesSpendMoreCpuPerCheckoutThanTheMonolith() {
        CostModel c = CostModel.standard();
        double mono = Capacity.demand(Architecture.MONOLITH, "checkout", c).get("cpu:monolith");
        double micro = 0;
        for (Map.Entry<String, Double> e : Capacity.demand(Architecture.MICROSERVICES, "checkout", c).entrySet()) {
            if (e.getKey().startsWith("cpu:")) {
                micro += e.getValue();
            }
        }
        assertEquals(1.4, mono, 1e-9);
        assertEquals(4.65, micro, 1e-9, "serialisation on both ends of six internal calls");
    }

    @Test
    void capacityPlanScalesOnlyTheHotServices() {
        Map<String, Object> plan = Capacity.plan(Architecture.MICROSERVICES, 6_000, CostModel.standard());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> units = (List<Map<String, Object>>) plan.get("units");
        Map<String, Integer> instances = new java.util.TreeMap<>();
        units.forEach(u -> instances.put((String) u.get("unit"), (Integer) u.get("instances")));
        assertEquals(9, instances.get("catalog"), "the read path dominates");
        assertEquals(2, instances.get("payments"), "payments stays at its minimum");
        assertTrue((Boolean) plan.get("hot_row_ok"));
        assertFalse((Boolean) Capacity.plan(Architecture.MONOLITH, 60_000, CostModel.standard()).get("hot_row_ok"),
                "at 10x the hottest stock row is busier than 100% in the monolith's transaction");
    }
}
