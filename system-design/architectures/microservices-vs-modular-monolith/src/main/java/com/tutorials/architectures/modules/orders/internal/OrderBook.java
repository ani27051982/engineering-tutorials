package com.tutorials.architectures.modules.orders.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.orders.Order;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The orders tables shared by both checkout styles: {@code orders.orders} and an order-number
 * sequence in {@code orders.sequences} (a row incremented under optimistic concurrency, so
 * several instances of the orders service never hand out the same number).
 *
 * @author Animesh Kumar Dubey
 */
final class OrderBook {

    /** The sequence row. */
    record Sequence(long next) {
    }

    static final String ORDERS = "orders";
    private static final String SEQUENCES = "sequences";

    private final Schema schema;

    OrderBook(Schema schema) {
        this.schema = schema;
    }

    Schema schema() {
        return schema;
    }

    String orderId(String checkoutId) {
        if (checkoutId != null) {
            if (!checkoutId.matches("[A-Za-z0-9_-]{1,40}")) {
                throw new IllegalArgumentException("bad checkout id " + checkoutId);
            }
            return "ord-" + checkoutId;
        }
        long n = schema.inTransaction(10, () -> {
            Sequence s = schema.get(SEQUENCES, "order", Sequence.class);
            long next = s == null ? 1 : s.next();
            schema.put(SEQUENCES, "order", new Sequence(next + 1));
            return next;
        });
        return String.format("ord-%06d", n);
    }

    Optional<Order> get(String id) {
        return Optional.ofNullable(schema.get(ORDERS, id, Order.class));
    }

    void put(Order o) {
        schema.put(ORDERS, o.id(), o);
    }

    List<Order> all() {
        return schema.scan(ORDERS, Order.class);
    }

    static long total(List<CartLine> lines, Map<String, Long> prices) {
        long sum = 0;
        for (CartLine l : lines) {
            Long p = prices.get(l.sku());
            if (p == null) {
                throw new IllegalStateException("no price for " + l.sku());
            }
            sum += p * l.qty();
        }
        return sum;
    }

    static Map<String, Integer> quantities(List<CartLine> lines) {
        Map<String, Integer> m = new TreeMap<>();
        for (CartLine l : lines) {
            m.merge(l.sku(), l.qty(), Integer::sum);
        }
        return m;
    }

    static String units(List<CartLine> lines) {
        int u = 0;
        for (CartLine l : lines) {
            u += l.qty();
        }
        return lines.size() + (lines.size() == 1 ? " line, " : " lines, ") + u + (u == 1 ? " unit" : " units");
    }
}
