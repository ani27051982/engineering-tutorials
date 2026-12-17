package com.tutorials.saga.http;

import com.tutorials.saga.orchestration.OrchestratorInstance;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.participants.InventoryService.Reservation;
import com.tutorials.saga.system.ConsistencyReport;
import com.tutorials.saga.system.SagaSystem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * JSON views (maps) of the saga system's objects, shared by the HTTP API and the worked
 * examples. Callers hold the system's monitor.
 *
 * @author Animesh Kumar Dubey
 */
public final class Views {

    private Views() {
    }

    /**
     * @param sys the system
     * @param r   a saga row
     * @return its view, with what every service did for it
     */
    public static Map<String, Object> saga(SagaSystem sys, SagaRecord r) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("sagaId", r.sagaId);
        v.put("orderId", r.order.orderId());
        v.put("mode", r.mode.name().toLowerCase(Locale.ROOT));
        v.put("partition", r.partition);
        if (r.mode == com.tutorials.saga.core.Mode.ORCHESTRATION) {
            OrchestratorInstance owner = sys.cluster().liveOwner(r.partition);
            v.put("owner", owner == null ? null : owner.id());
            v.put("fencingToken", r.token);
            v.put("lastWriter", r.writer);
        }
        v.put("state", r.state.name());
        v.put("stuck", r.stuck);
        v.put("attempts", r.attempts);
        v.put("reason", r.reason);
        v.put("durationMs", r.endedAt < 0 ? null : ms(r.durationMicros()));
        v.put("messages", sys.bus().deliveriesFor(r.sagaId));
        OrderService.Order o = sys.orders().get(r.order.orderId());
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("status", o.status().name());
        order.put("cancelRequested", o.cancelRequested());
        order.put("sku", r.order.sku());
        order.put("qty", r.order.qty());
        order.put("amountMinor", r.order.amountMinor());
        v.put("order", order);
        Map<String, Object> effects = new LinkedHashMap<>();
        Reservation res = sys.inventory().reservation(r.sagaId);
        effects.put("reservation", res == null ? null : res.state().name());
        effects.put("charges", sys.payment().chargesFor(r.sagaId));
        effects.put("shipments", sys.shipping().bookingsFor(r.sagaId));
        v.put("effects", effects);
        String problem = sys.problem(r);
        v.put("consistent", problem == null);
        if (problem != null) {
            v.put("problem", problem);
        }
        v.put("history", r.history == null ? List.of() : r.history);
        return v;
    }

    /**
     * @param sys the system
     * @return every instance: up, session, partitions and counters
     */
    public static List<Object> instances(SagaSystem sys) {
        List<Object> out = new ArrayList<>();
        for (OrchestratorInstance i : sys.cluster().instances()) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", i.id());
            v.put("up", !i.crashed());
            v.put("session", i.session());
            List<Object> parts = new ArrayList<>();
            if (!i.crashed()) {
                i.owned().forEach((p, l) -> parts.add(Map.of("partition", p, "token", l.token())));
            }
            v.put("partitions", parts);
            v.put("inFlight", i.inFlight());
            v.put("resumed", i.resumed());
            v.put("retries", i.retries());
            v.put("timeouts", i.timeouts());
            v.put("fencedWrites", i.fencedWrites());
            out.add(v);
        }
        return out;
    }

    /**
     * @param rep a consistency report
     * @return its view
     */
    public static Map<String, Object> consistency(ConsistencyReport rep) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("sagas", rep.sagas());
        v.put("completed", rep.completed());
        v.put("compensated", rep.compensated());
        v.put("failed", rep.failed());
        v.put("open", rep.open());
        v.put("stuck", rep.stuck());
        v.put("inconsistent", rep.inconsistent());
        v.put("stockImbalance", rep.stockImbalance());
        v.put("examples", rep.examples());
        return v;
    }

    /**
     * @param micros microseconds
     * @return milliseconds rounded to 0.1
     */
    public static double ms(long micros) {
        return Math.round(micros / 100.0) / 10.0;
    }
}
