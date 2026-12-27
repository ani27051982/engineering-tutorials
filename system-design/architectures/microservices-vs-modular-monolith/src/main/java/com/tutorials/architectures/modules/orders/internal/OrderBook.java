package com.tutorials.architectures.modules.orders.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.OrderStatus;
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
    /** Why an order was refused: a repeated checkout is answered from the stored reason. */
    static final String OUT_OF_STOCK = "out of stock";
    static final String CART_CHANGED = "cart changed";
    static final String DECLINED = "payment DECLINED";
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
        // "ordn-", not "ord-": the client chooses what follows "ord-", so with one prefix it could
        // take a number that this sequence hands to the next customer.
        return String.format("ordn-%06d", n);
    }

    Optional<Order> get(String id) {
        return Optional.ofNullable(schema.get(ORDERS, id, Order.class));
    }

    /**
     * The stored order of a repeated checkout.
     *
     * @throws IllegalStateException if it is another customer's: ids are chosen by clients, so two
     *                               can pick the same one, and one must not see the other's order
     */
    Optional<Order> repeated(String id, String userId) {
        Optional<Order> o = get(id);
        if (o.isPresent() && !o.get().userId().equals(userId)) {
            throw new IllegalStateException("order " + id + " belongs to another customer; use a new checkoutId");
        }
        return o;
    }

    /** What a repeated checkout is told: what the first one ended with. */
    static CheckoutOutcome outcomeOf(Order o) {
        if (o.status() == OrderStatus.CONFIRMED) {
            return CheckoutOutcome.CONFIRMED;
        }
        if (o.status() == OrderStatus.PENDING) {
            return CheckoutOutcome.PENDING;
        }
        return switch (o.reason() == null ? "" : o.reason()) {
            case OUT_OF_STOCK -> CheckoutOutcome.OUT_OF_STOCK;
            case CART_CHANGED -> CheckoutOutcome.CART_CHANGED;
            case DECLINED -> CheckoutOutcome.PAYMENT_DECLINED;
            default -> CheckoutOutcome.FAILED;
        };
    }

    void put(Order o) {
        schema.put(ORDERS, o.id(), o);
    }

    /** Writes the order unless this id already has one; the first writer decides. Returns the stored one. */
    Order putIfAbsent(Order o) {
        return schema.inTransaction(5, () -> {
            Optional<Order> stored = get(o.id());
            if (stored.isEmpty()) {
                put(o);
            }
            return stored.orElse(o);
        });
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
