package com.tutorials.parking.examples;

import com.tutorials.parking.core.Rand;
import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.core.VirtualClock;
import com.tutorials.parking.events.EventBus;
import com.tutorials.parking.payment.FakeProvider;
import com.tutorials.parking.payment.PaymentProvider;
import com.tutorials.parking.payment.PaymentService;
import com.tutorials.parking.payment.Sleeper;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.ServiceConfig;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * A small world for the examples and tests: a site service on a virtual clock with a payment
 * provider whose faults can be scripted call by call ("the next call times out after charging")
 * and a hook that runs inside the next provider call (to interleave a second gate exactly
 * while the first one is paying).
 *
 * @author Animesh Kumar Dubey
 */
public final class Lab {

    /** Monday 2 March 2026, 00:00 UTC. */
    public static final long MONDAY = 1_772_409_600_000L;

    /** The provider the service calls: scripted faults over the fake. */
    public static final class Scripted implements PaymentProvider {
        private final FakeProvider inner;
        private final Deque<String> faults = new ArrayDeque<>();
        private Runnable hook;
        private int calls;

        Scripted(FakeProvider inner) {
            this.inner = inner;
        }

        /**
         * Queues faults for the next calls, in order: {@code after} (charge, then time out),
         * {@code before} (time out without charging), {@code decline}, {@code down} or
         * {@code ok}.
         *
         * @param next faults
         */
        public void next(String... next) {
            faults.addAll(List.of(next));
        }

        /**
         * @param r runs once, inside the next provider call, before it charges
         */
        public void hook(Runnable r) {
            hook = r;
        }

        /** @return calls received */
        public int calls() {
            return calls;
        }

        @Override
        public ProviderResult charge(String providerKey, String intent, long amountMinor)
                throws ProviderTimeoutException, ProviderUnavailableException {
            calls++;
            Runnable h = hook;
            hook = null;
            if (h != null) {
                h.run();
            }
            String f = faults.pollFirst();
            FakeProvider.Faults x = inner.faults();
            if (f != null) {
                switch (f) {
                    case "after" -> x.timeoutAfterCharge = 1.0;
                    case "before" -> x.timeoutBeforeCharge = 1.0;
                    case "decline" -> x.decline = 1.0;
                    case "down" -> x.down = true;
                    default -> { }
                }
            }
            try {
                return inner.charge(providerKey, intent, amountMinor);
            } finally {
                x.clear();
            }
        }
    }

    /** Virtual clock. */
    public final VirtualClock clock;
    /** The fake provider (keeps the charges). */
    public final FakeProvider provider;
    /** Scripted faults in front of it. */
    public final Scripted scripted;
    /** The service. */
    public final ParkingService service;

    /**
     * @param cfg         settings
     * @param startMillis clock start
     * @param sites       sites
     */
    public Lab(ServiceConfig cfg, long startMillis, List<SiteLayout> sites) {
        clock = new VirtualClock(startMillis);
        Sleeper.Virtual sleeper = new Sleeper.Virtual();
        provider = new FakeProvider(new Rand(1), sleeper, 0, 2_000_000);
        scripted = new Scripted(provider);
        PaymentService payments = new PaymentService(scripted, sleeper, new Rand(2), cfg.paymentAttempts,
                cfg.paymentBackoffMicros, cfg.freshKeyPerRetry);
        service = new ParkingService(cfg, clock, sites, new EventBus(), provider, payments);
    }

    /**
     * @param hour   hour of Monday 2 March 2026 (may exceed 24 for Tuesday)
     * @param minute minute
     * @return epoch millis
     */
    public static long at(int hour, int minute) {
        return MONDAY + hour * 3_600_000L + minute * 60_000L;
    }

    /**
     * Moves the clock and lets reservations tick.
     *
     * @param minutes minutes
     */
    public void advanceMinutes(long minutes) {
        clock.advanceSeconds(minutes * 60);
        service.tick();
    }
}
