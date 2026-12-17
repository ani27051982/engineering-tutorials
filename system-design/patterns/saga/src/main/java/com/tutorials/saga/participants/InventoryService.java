package com.tutorials.saga.participants;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.bus.Outcome;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * Stock per SKU and one reservation per saga.
 *
 * <p>Three countermeasures for a saga's lack of isolation live here:
 * <ul>
 *   <li><b>Semantic lock</b>: a reservation is {@code PENDING} until the saga commits or
 *       releases it. Reports and other sagas can tell reserved-but-unsold units from sold
 *       ones.</li>
 *   <li><b>Commutative, conditional update</b>: {@link #reserve} subtracts from the
 *       available count only if enough is left, in one local transaction. Two sagas never
 *       read a value and write back a value computed from it, so neither can overwrite the
 *       other (the lost update shown by {@link #read}/{@link #write}).</li>
 *   <li><b>Tombstones</b>: a release that finds no reservation (it overtook its reserve on
 *       the bus) remembers the saga as cancelled, so the late reserve is refused instead of
 *       holding stock forever.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class InventoryService extends Participant {

    /** States of a reservation. */
    public enum ReservationState {
        /** Reserved, not yet sold (the semantic lock). */
        PENDING,
        /** Sold. */
        COMMITTED,
        /** Given back by the compensation. */
        RELEASED,
        /** Released before it was ever reserved: a late reserve is refused. */
        TOMBSTONE
    }

    /**
     * One saga's reservation.
     *
     * @param sagaId saga
     * @param sku    product
     * @param qty    units
     * @param state  state
     */
    public record Reservation(String sagaId, String sku, int qty, ReservationState state) {
    }

    /**
     * A plain read of the available count with its version, for the lost-update example.
     *
     * @param available units
     * @param version   increases on every write
     */
    public record StockRead(long available, long version) {
    }

    private final Map<String, Long> initial = new TreeMap<>();
    private final Map<String, Long> available = new TreeMap<>();
    private final Map<String, Long> versions = new HashMap<>();
    private final Map<String, Reservation> reservations = new HashMap<>();
    private long tombstonesWritten;
    private long lateReservesRefused;

    /**
     * @param scheduler clock
     * @param bus       bus
     * @param config    faults and switches
     * @param rng       random source
     */
    public InventoryService(Scheduler scheduler, MessageBus bus, SagaConfig config, SplittableRandom rng) {
        super("inventory", scheduler, bus, config, rng);
        listen(Kind.ORDER_CREATED.name(), Kind.PAYMENT_DECLINED.name(), Kind.SHIPPING_BOOKED.name());
    }

    /**
     * Sets the starting stock of a product.
     *
     * @param sku   product
     * @param units units on hand
     */
    public void stock(String sku, long units) {
        initial.put(sku, units);
        available.put(sku, units);
        versions.put(sku, 0L);
    }

    // ------------------------------------------------------------- local transactions

    /**
     * Reserves units for a saga, if enough are available (conditional, commutative update).
     *
     * @param sagaId saga
     * @param sku    product
     * @param qty    units
     * @return OK (also when already reserved) or REJECTED (out of stock, or cancelled)
     */
    public Result reserve(String sagaId, String sku, int qty) {
        Reservation r = reservations.get(sagaId);
        if (r != null) {
            if (r.state() == ReservationState.RELEASED || r.state() == ReservationState.TOMBSTONE) {
                lateReservesRefused++;
                return new Result(Outcome.REJECTED, "reservation already cancelled");
            }
            return new Result(Outcome.OK, "already reserved");
        }
        long left = available.getOrDefault(sku, 0L);
        if (left < qty) {
            return new Result(Outcome.REJECTED, "out of stock");
        }
        available.put(sku, left - qty);
        versions.merge(sku, 1L, Long::sum);
        reservations.put(sagaId, new Reservation(sagaId, sku, qty, ReservationState.PENDING));
        return new Result(Outcome.OK, "reserved");
    }

    /**
     * Turns a pending reservation into a sale.
     *
     * @param sagaId saga
     * @return OK, or REJECTED when there is no live reservation (a bug elsewhere)
     */
    public Result commit(String sagaId) {
        Reservation r = reservations.get(sagaId);
        if (r == null || r.state() == ReservationState.RELEASED || r.state() == ReservationState.TOMBSTONE) {
            return new Result(Outcome.REJECTED, "no live reservation to commit");
        }
        if (r.state() == ReservationState.PENDING) {
            reservations.put(sagaId, new Reservation(sagaId, r.sku(), r.qty(), ReservationState.COMMITTED));
        }
        return new Result(Outcome.OK, "committed");
    }

    /**
     * Releases a reservation (the compensation of {@link #reserve}).
     *
     * @param sagaId saga
     * @param sku    product
     * @param qty    units
     * @return OK (also when nothing was reserved), or REJECTED when it was already sold
     */
    public Result release(String sagaId, String sku, int qty) {
        Reservation r = reservations.get(sagaId);
        if (r == null) {
            if (config.tombstones) {
                tombstonesWritten++;
                reservations.put(sagaId, new Reservation(sagaId, sku, qty, ReservationState.TOMBSTONE));
                return new Result(Outcome.OK, "nothing reserved: tombstone written");
            }
            return new Result(Outcome.OK, "nothing reserved");
        }
        switch (r.state()) {
            case PENDING -> {
                available.merge(r.sku(), (long) r.qty(), Long::sum);
                versions.merge(r.sku(), 1L, Long::sum);
                reservations.put(sagaId, new Reservation(sagaId, r.sku(), r.qty(), ReservationState.RELEASED));
                return new Result(Outcome.OK, "released");
            }
            case COMMITTED -> {
                return new Result(Outcome.REJECTED, "already committed");
            }
            default -> {
                return new Result(Outcome.OK, "already released");
            }
        }
    }

    @Override
    protected Message execute(Message cmd) {
        OrderDetails o = cmd.order();
        Result r = switch (cmd.kind()) {
            case RESERVE_INVENTORY -> reserve(cmd.sagaId(), o.sku(), o.qty());
            case COMMIT_RESERVATION -> commit(cmd.sagaId());
            case RELEASE_INVENTORY -> release(cmd.sagaId(), o.sku(), o.qty());
            default -> throw new IllegalArgumentException("inventory cannot handle " + cmd.kind());
        };
        return Message.reply(cmd, r.outcome(), r.reason());
    }

    @Override
    protected List<Outgoing> react(Message ev) {
        OrderDetails o = ev.order();
        return switch (ev.kind()) {
            case ORDER_CREATED -> {
                Result r = reserve(ev.sagaId(), o.sku(), o.qty());
                Kind next = r.outcome() == Outcome.OK ? Kind.INVENTORY_RESERVED : Kind.INVENTORY_REJECTED;
                yield List.of(event(next, ev, r.reason()));
            }
            case PAYMENT_DECLINED -> {
                Result r = release(ev.sagaId(), o.sku(), o.qty());
                yield List.of(event(Kind.INVENTORY_RELEASED, ev, r.reason()));
            }
            case SHIPPING_BOOKED -> {
                Result r = commit(ev.sagaId());
                yield r.outcome() == Outcome.OK ? List.of(event(Kind.RESERVATION_COMMITTED, ev, r.reason()))
                        : List.of();
            }
            default -> List.of();
        };
    }

    private static Outgoing event(Kind kind, Message cause, String reason) {
        return new Outgoing(kind.name(), Message.event(kind, cause.sagaId(), cause.partition(), cause.order(), reason));
    }

    @Override
    protected double transientRate() {
        return config.inventoryTransient;
    }

    @Override
    protected long medianServiceMicros() {
        return config.inventoryService;
    }

    // ------------------------------------------------- the anti-pattern: read, then write

    /**
     * A plain read, as a saga step that "checks the stock" would do before writing.
     *
     * @param sku product
     * @return available units and the row's version
     */
    public StockRead read(String sku) {
        return new StockRead(available.getOrDefault(sku, 0L), versions.getOrDefault(sku, 0L));
    }

    /**
     * Writes an available count computed by the caller.
     *
     * @param sku             product
     * @param newAvailable    the new count
     * @param expectedVersion the version read before, or -1 to write blindly (the bug)
     * @return true if written; false if the version changed since the read
     */
    public boolean write(String sku, long newAvailable, long expectedVersion) {
        if (expectedVersion >= 0 && versions.getOrDefault(sku, 0L) != expectedVersion) {
            return false;
        }
        available.put(sku, newAvailable);
        versions.merge(sku, 1L, Long::sum);
        return true;
    }

    // ------------------------------------------------------------------------- queries

    /**
     * @param sagaId saga
     * @return its reservation, or null
     */
    public Reservation reservation(String sagaId) {
        return reservations.get(sagaId);
    }

    /**
     * @param sku product
     * @return units not reserved or sold
     */
    public long available(String sku) {
        return available.getOrDefault(sku, 0L);
    }

    /**
     * @return per SKU: initial, available, pending (reserved, not sold) and committed units
     */
    public Map<String, Map<String, Long>> stockReport() {
        Map<String, long[]> held = new HashMap<>();
        for (Reservation r : reservations.values()) {
            long[] h = held.computeIfAbsent(r.sku(), k -> new long[2]);
            if (r.state() == ReservationState.PENDING) {
                h[0] += r.qty();
            } else if (r.state() == ReservationState.COMMITTED) {
                h[1] += r.qty();
            }
        }
        Map<String, Map<String, Long>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Long> e : initial.entrySet()) {
            long[] h = held.getOrDefault(e.getKey(), new long[2]);
            Map<String, Long> row = new LinkedHashMap<>();
            row.put("initial", e.getValue());
            row.put("available", available.get(e.getKey()));
            row.put("pending", h[0]);
            row.put("committed", h[1]);
            out.put(e.getKey(), row);
        }
        return out;
    }

    /** @return initial minus (available + pending + committed), summed over SKUs; 0 when no unit was lost or invented */
    public long imbalance() {
        long sum = 0;
        for (Map<String, Long> row : stockReport().values()) {
            sum += row.get("initial") - row.get("available") - row.get("pending") - row.get("committed");
        }
        return sum;
    }

    /** @return units in PENDING reservations, over all SKUs */
    public long pendingUnits() {
        return stockReport().values().stream().mapToLong(r -> r.get("pending")).sum();
    }

    /** @return releases that found nothing and left a tombstone */
    public long tombstonesWritten() {
        return tombstonesWritten;
    }

    /** @return reserves refused because the saga had already been compensated */
    public long lateReservesRefused() {
        return lateReservesRefused;
    }
}
