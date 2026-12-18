package com.tutorials.parking.sim;

import com.tutorials.parking.alloc.Allocation;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotState;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.payment.FakeProvider;
import com.tutorials.parking.payment.PaymentService;
import com.tutorials.parking.payment.Sleeper;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
import com.tutorials.parking.service.ServiceConfig;
import com.tutorials.parking.ticket.Ticket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The payment provider goes down while a stadium garage empties, on a virtual clock. 250 cars
 * leave between 22:00 and 22:30 through 2 exit lanes; the provider refuses every call from
 * 22:05 to 22:20. Two policies at the exit:
 * <ul>
 *   <li>HOLD: the barrier stays down until the payment goes through; the gate retries every
 *       10 seconds with the same Idempotency-Key, and the lane waits behind it;</li>
 *   <li>DEFER: the car is let out and the amount is recorded against the ticket's payment
 *       intent, to be charged once the provider is back (same intent key, so never twice).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ExitOutageSimulation {

    private static final long SECOND = 1_000_000L;
    private static final long MINUTE = 60 * SECOND;
    private static final long OUTAGE_FROM = 5 * MINUTE;
    private static final long OUTAGE_TO = 20 * MINUTE;
    private static final long BARRIER = 4 * SECOND;
    private static final long RETRY = 10 * SECOND;
    private static final int CARS = 250;

    private final ServiceConfig.OnPaymentFailure policy;
    private final VirtualClock clock = new VirtualClock(RushSimulation.EPOCH_MILLIS + 15 * 3_600_000L + 1_800_000L);
    private final EventLoop loop = new EventLoop(clock);
    private final Rand rand;
    private final Sleeper.Virtual sleeper = new Sleeper.Virtual();
    private final FakeProvider provider;
    private final ParkingService service;
    private final List<Deque<Runnable>> lanes = new ArrayList<>();
    private final boolean[] busy = new boolean[2];
    private final Stats waits = new Stats();
    private int maxQueue;
    private long exits;
    private long exitsDuringOutage;
    private long gateRetries;
    private long collected;

    private ExitOutageSimulation(ServiceConfig.OnPaymentFailure policy, long seed) {
        this.policy = policy;
        rand = new Rand(seed);
        ServiceConfig cfg = new ServiceConfig();
        cfg.onPaymentFailure = policy;
        provider = new FakeProvider(new Rand(seed + 1), sleeper, 250_000, 2_000_000);
        PaymentService payments = new PaymentService(provider, sleeper, new Rand(seed + 2), cfg.paymentAttempts,
                cfg.paymentBackoffMicros, false);
        SiteLayout l = SiteLayout.uniform("stadium", "Stadium Garage", new GeoPoint(52.0, 5.0), 3,
                SiteLayout.standardFloor()).withGates(2, 2);
        service = new ParkingService(cfg, clock, List.of(l), new EventBus(), provider, payments);
        lanes.add(new ArrayDeque<>());
        lanes.add(new ArrayDeque<>());
    }

    /**
     * @param policy HOLD or DEFER
     * @param seed   seed
     * @return the result row
     */
    public static Map<String, Object> run(ServiceConfig.OnPaymentFailure policy, long seed) {
        return new ExitOutageSimulation(policy, seed).go();
    }

    /**
     * @param seed seed
     * @return one row per policy
     */
    public static List<Map<String, Object>> sweep(long seed) {
        return List.of(run(ServiceConfig.OnPaymentFailure.HOLD, seed), run(ServiceConfig.OnPaymentFailure.DEFER, seed));
    }

    private Map<String, Object> go() {
        Garage g = service.garage("stadium");
        List<Ticket> parked = new ArrayList<>();
        for (int i = 0; i < CARS; i++) {
            String id = service.tickets().newId("stadium");
            Vehicle v = Vehicle.car("S" + (i + 1));
            Allocation a = service.allocator().allocate(g, v, id, SpotState.OCCUPIED);
            // in since about 19:15, so each exit owes the night flat rate
            long entered = clock.nowMillis() - (long) (rand.uniform(150, 170) * 60_000);
            parked.add(service.openTicket(g, "E1", v, a.spot(), id, null, 0.0, entered));
        }
        long t = 0;
        for (Ticket tk : parked) {
            t += (long) (rand.exp(CARS / 1_800.0) * SECOND);
            int lane = rand.nextInt(2);
            long at = t;
            loop.at(at, () -> join(lane, tk, at));
        }
        loop.at(OUTAGE_FROM, () -> provider.faults().down = true);
        loop.at(OUTAGE_TO, () -> provider.faults().down = false);
        loop.at(OUTAGE_TO + MINUTE, () -> collected += service.settleDeferred());
        loop.run();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", policy.name());
        m.put("cars", CARS);
        m.put("exits", exits);
        m.put("exitsDuringOutage", exitsDuringOutage);
        m.put("gateRetries", gateRetries);
        m.put("maxQueue", maxQueue);
        m.put("waitP50Min", Math.round(waits.ms(0.50) / 6_000.0) / 10.0);
        m.put("waitP95Min", Math.round(waits.ms(0.95) / 6_000.0) / 10.0);
        m.put("waitMaxMin", Math.round(waits.ms(1.0) / 6_000.0) / 10.0);
        m.put("chargedMinor", provider.chargedMinor());
        m.put("collectedAfterRecoveryMinor", collected);
        m.put("stillOwedMinor", service.deferredMinor());
        m.put("doubleCharges", provider.doubleCharges());
        return m;
    }

    private void join(int lane, Ticket t, long arrived) {
        Runnable job = () -> exit(lane, t, arrived, "x-" + t.id());
        if (busy[lane]) {
            lanes.get(lane).addLast(job);
            maxQueue = Math.max(maxQueue, lanes.get(0).size() + lanes.get(1).size());
        } else {
            busy[lane] = true;
            job.run();
        }
    }

    private void exit(int lane, Ticket t, long arrived, String key) {
        sleeper.take();
        Response r = service.exit("stadium", "X" + (lane + 1), t.id(), 0, key);
        long spent = sleeper.take() + 40_000;
        loop.after(spent, () -> {
            if (r.status() == 503) {
                gateRetries++;
                loop.after(RETRY, () -> exit(lane, t, arrived, key));
                return;
            }
            exits++;
            if (loop.now() >= OUTAGE_FROM && loop.now() < OUTAGE_TO) {
                exitsDuringOutage++;
            }
            waits.add(loop.now() - arrived);
            loop.after(BARRIER, () -> {
                Runnable next = lanes.get(lane).pollFirst();
                if (next == null) {
                    busy[lane] = false;
                } else {
                    next.run();
                }
            });
        });
    }
}
