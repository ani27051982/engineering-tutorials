package com.tutorials.saga.participants;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.Outcome;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Books shipments: a retriable step after the pivot. It never refuses for a business
 * reason, only "unavailable, try again": during an outage window, at random, and forever
 * for the address {@code nowhere} (a poison saga that only the stuck-saga sweeper and a
 * person can deal with).
 *
 * <p>Like a charge, a booking is not naturally idempotent: each execution books a truck.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShippingService extends Participant {

    /** The address that can never be booked. */
    public static final String POISON_ADDRESS = "nowhere";

    private final Map<String, Integer> bookingsBySaga = new HashMap<>();
    private long bookings;

    /**
     * @param scheduler clock
     * @param bus       bus
     * @param config    faults and switches
     * @param rng       random source
     */
    public ShippingService(Scheduler scheduler, MessageBus bus, SagaConfig config, SplittableRandom rng) {
        super("shipping", scheduler, bus, config, rng);
        listen(Kind.PAYMENT_CHARGED.name());
    }

    private String book(String sagaId) {
        bookings++;
        int n = bookingsBySaga.merge(sagaId, 1, Integer::sum);
        return "booked shp_" + sagaId + (n > 1 ? "#" + n : "");
    }

    @Override
    protected String unavailable(Message m) {
        if (POISON_ADDRESS.equals(m.order().address())) {
            return "address cannot be routed";
        }
        long now = scheduler.now();
        if (now >= config.shippingOutageFrom && now < config.shippingOutageTo) {
            return "shipping outage";
        }
        return super.unavailable(m);
    }

    @Override
    protected Message execute(Message cmd) {
        if (cmd.kind() != Kind.BOOK_SHIPPING) {
            throw new IllegalArgumentException("shipping cannot handle " + cmd.kind());
        }
        return Message.reply(cmd, Outcome.OK, book(cmd.sagaId()));
    }

    @Override
    protected List<Outgoing> react(Message ev) {
        if (ev.kind() != Kind.PAYMENT_CHARGED) {
            return List.of();
        }
        String reason = book(ev.sagaId());
        return List.of(new Outgoing(Kind.SHIPPING_BOOKED.name(),
                Message.event(Kind.SHIPPING_BOOKED, ev.sagaId(), ev.partition(), ev.order(), reason)));
    }

    @Override
    protected double transientRate() {
        return config.shippingTransient;
    }

    @Override
    protected long medianServiceMicros() {
        return config.shippingService;
    }

    /**
     * @param sagaId saga
     * @return shipments booked for it
     */
    public int bookingsFor(String sagaId) {
        return bookingsBySaga.getOrDefault(sagaId, 0);
    }

    /** @return shipments booked */
    public long bookings() {
        return bookings;
    }
}
