package com.tutorials.architectures.modules.inventory.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReservationState;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Inventory implementation: {@code inventory.stock} (on hand and reserved per SKU) and
 * {@code inventory.reservations} (one row per reservation id, the idempotency record).
 * Every change runs in one transaction of the module's schema, retried on a conflict.
 *
 * @author Animesh Kumar Dubey
 */
public final class InventoryModule implements InventoryApi {

    /** Stock of one SKU. */
    record Stock(int onHand, int reserved) {
        int available() {
            return onHand - reserved;
        }
    }

    /** One reservation. */
    record Reservation(String id, Map<String, Integer> lines, ReservationState state) {
        Reservation {
            lines = new TreeMap<>(lines);
        }

        Reservation with(ReservationState s) {
            return new Reservation(id, lines, s);
        }
    }

    private static final String STOCK = "stock";
    private static final String RESERVATIONS = "reservations";
    private static final int ATTEMPTS = 5;

    private final Schema schema;

    /**
     * Creates the module.
     *
     * @param schema its schema
     */
    public InventoryModule(Schema schema) {
        this.schema = schema;
    }

    @Override
    public void setStock(String sku, int onHand) {
        if (onHand < 0) {
            throw new IllegalArgumentException("on hand must be >= 0");
        }
        schema.inTransaction(ATTEMPTS, () -> {
            Stock s = stock(sku);
            schema.put(STOCK, sku, new Stock(onHand, s.reserved()));
            return null;
        });
    }

    @Override
    public int available(String sku) {
        return stock(sku).available();
    }

    @Override
    public ReserveResult reserve(String reservationId, Map<String, Integer> lines) {
        checkId(reservationId);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("nothing to reserve");
        }
        return schema.inTransaction(ATTEMPTS, () -> {
            Reservation existing = schema.get(RESERVATIONS, reservationId, Reservation.class);
            if (existing != null) {
                return switch (existing.state()) {
                    case RESERVED, COMMITTED -> ReserveResult.RESERVED;
                    case REFUSED -> ReserveResult.INSUFFICIENT;
                    case RELEASED -> ReserveResult.ALREADY_RELEASED;
                };
            }
            for (Map.Entry<String, Integer> line : new TreeMap<>(lines).entrySet()) {
                if (line.getValue() < 1) {
                    throw new IllegalArgumentException("qty must be >= 1");
                }
                if (stock(line.getKey()).available() < line.getValue()) {
                    schema.put(RESERVATIONS, reservationId,
                            new Reservation(reservationId, lines, ReservationState.REFUSED));
                    return ReserveResult.INSUFFICIENT;
                }
            }
            for (Map.Entry<String, Integer> line : new TreeMap<>(lines).entrySet()) {
                Stock s = stock(line.getKey());
                schema.put(STOCK, line.getKey(), new Stock(s.onHand(), s.reserved() + line.getValue()));
            }
            schema.put(RESERVATIONS, reservationId, new Reservation(reservationId, lines, ReservationState.RESERVED));
            return ReserveResult.RESERVED;
        });
    }

    @Override
    public boolean release(String reservationId) {
        checkId(reservationId);
        return schema.inTransaction(ATTEMPTS, () -> {
            Reservation r = schema.get(RESERVATIONS, reservationId, Reservation.class);
            if (r == null) {
                // The release overtook its reserve (reordered or lost message): remember it.
                schema.put(RESERVATIONS, reservationId,
                        new Reservation(reservationId, Map.of(), ReservationState.RELEASED));
                return false;
            }
            if (r.state() != ReservationState.RESERVED) {
                if (r.state() == ReservationState.COMMITTED) {
                    throw new IllegalStateException("reservation " + reservationId + " is already sold");
                }
                return false;
            }
            for (Map.Entry<String, Integer> line : r.lines().entrySet()) {
                Stock s = stock(line.getKey());
                schema.put(STOCK, line.getKey(), new Stock(s.onHand(), s.reserved() - line.getValue()));
            }
            schema.put(RESERVATIONS, reservationId, r.with(ReservationState.RELEASED));
            return true;
        });
    }

    @Override
    public boolean commit(String reservationId) {
        checkId(reservationId);
        return schema.inTransaction(ATTEMPTS, () -> {
            Reservation r = schema.get(RESERVATIONS, reservationId, Reservation.class);
            if (r != null && r.state() == ReservationState.COMMITTED) {
                return false;
            }
            if (r == null || r.state() != ReservationState.RESERVED) {
                throw new IllegalStateException("reservation " + reservationId + " is not held");
            }
            for (Map.Entry<String, Integer> line : r.lines().entrySet()) {
                Stock s = stock(line.getKey());
                schema.put(STOCK, line.getKey(),
                        new Stock(s.onHand() - line.getValue(), s.reserved() - line.getValue()));
            }
            schema.put(RESERVATIONS, reservationId, r.with(ReservationState.COMMITTED));
            return true;
        });
    }

    @Override
    public Optional<ReservationState> reservation(String reservationId) {
        Reservation r = schema.get(RESERVATIONS, reservationId, Reservation.class);
        return Optional.ofNullable(r == null ? null : r.state());
    }

    private Stock stock(String sku) {
        Stock s = schema.get(STOCK, sku, Stock.class);
        return s == null ? new Stock(0, 0) : s;
    }

    private static void checkId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("bad reservation id " + id);
        }
    }
}
