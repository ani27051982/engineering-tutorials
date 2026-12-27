package com.tutorials.architectures.modules.orders.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.Prepared;
import com.tutorials.architectures.modules.orders.TransactionalOrders;
import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.shared.DependencyException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Checkout of the modular monolith: reads, the payment provider call, then ONE local ACID
 * transaction over the inventory, orders and cart schemas (see {@link TransactionalOrders}).
 *
 * @author Animesh Kumar Dubey
 */
public final class TransactionalCheckout implements TransactionalOrders {

    /** Aborts the transaction when the stock is short (rolls back every write in it). */
    private static final class OutOfStock extends RuntimeException {
        private static final long serialVersionUID = 1L;

        OutOfStock() {
            super("out of stock", null, false, false);
        }
    }

    /** Aborts the transaction when the cart no longer holds what was paid for. */
    private static final class CartChanged extends RuntimeException {
        private static final long serialVersionUID = 1L;

        CartChanged() {
            super(OrderBook.CART_CHANGED, null, false, false);
        }
    }

    private final OrderBook book;
    private final Schema schema;
    private final CatalogApi catalog;
    private final CartApi cart;
    private final InventoryApi inventory;
    private final PaymentsApi payments;
    /** Payments without a confirmed order in the last {@link #reconcile} pass (guarded by this). */
    private Set<String> suspects = Set.of();

    /**
     * Creates the module.
     *
     * @param schema    the orders schema
     * @param catalog   catalog API
     * @param cart      cart API
     * @param inventory inventory API
     * @param payments  payments API
     */
    public TransactionalCheckout(Schema schema, CatalogApi catalog, CartApi cart, InventoryApi inventory,
                                 PaymentsApi payments) {
        this.book = new OrderBook(schema);
        this.schema = schema;
        this.catalog = catalog;
        this.cart = cart;
        this.inventory = inventory;
        this.payments = payments;
    }

    @Override
    public String style() {
        return "transactional";
    }

    @Override
    public CheckoutResult checkout(String userId, String checkoutId) {
        // A repeated checkout (same checkout id) answers from the stored order BEFORE reading
        // the cart: the first checkout cleared it, so the cart alone would say "empty".
        Optional<Order> existing = checkoutId == null ? Optional.empty()
                : book.repeated(book.orderId(checkoutId), userId);
        if (existing.isPresent()) {
            return repeated(existing.get());
        }
        Prepared p = prepare(userId, checkoutId);
        if (p.lines().isEmpty()) {
            return new CheckoutResult(p.orderId(), CheckoutOutcome.EMPTY_CART, 0, p.steps(), List.of(), null);
        }
        PaymentResult paid;
        try {
            paid = pay(p);
        } catch (DependencyException e) {
            return paymentFailed(p, e);
        }
        return commit(p, paid);
    }

    @Override
    public Prepared prepare(String userId, String checkoutId) {
        String orderId = book.orderId(checkoutId);
        List<String> steps = new ArrayList<>();
        Cart c = cart.cart(userId);
        steps.add("cart: read " + OrderBook.units(c.lines()));
        if (c.isEmpty()) {
            return new Prepared(orderId, userId, List.of(), Map.of(), 0, steps);
        }
        Map<String, Long> prices = catalog.prices(OrderBook.quantities(c.lines()).keySet());
        long amount = OrderBook.total(c.lines(), prices);
        steps.add("catalog: priced " + prices.size() + " SKUs, total " + amount + " cents");
        return new Prepared(orderId, userId, c.lines(), prices, amount, steps);
    }

    @Override
    public PaymentResult pay(Prepared p) {
        return payments.charge(p.orderId(), p.userId(), p.amountCents());
    }

    @Override
    public CheckoutResult paymentFailed(Prepared p, RuntimeException error) {
        Order order = giveUp(p, OrderStatus.CANCELLED, error.getMessage());
        if (order.status() == OrderStatus.CONFIRMED) {
            return repeated(order);
        }
        List<String> steps = new ArrayList<>(p.steps());
        steps.add("payments: " + error.getMessage());
        List<String> comp = new ArrayList<>();
        try {
            comp.add("payments: " + payments.refundIfCharged(p.orderId()) + " (the provider call had no answer)");
        } catch (RuntimeException e) {
            comp.add("payments: void failed (" + e.getMessage() + "), left PENDING for reconciliation");
        }
        return new CheckoutResult(p.orderId(), CheckoutOutcome.FAILED, p.amountCents(), steps, comp,
                error.getMessage());
    }

    @Override
    public CheckoutResult commit(Prepared p, PaymentResult paid) {
        List<String> steps = new ArrayList<>(p.steps());
        steps.add("payments: " + paid.status() + (paid.duplicate() ? " (repeated request)" : ""));
        if (paid.status() != PaymentStatus.APPROVED) {
            giveUp(p, OrderStatus.REJECTED, "payment " + paid.status());
            steps.add("orders: order REJECTED (one row, nothing else written)");
            CheckoutOutcome o = paid.status() == PaymentStatus.DECLINED
                    ? CheckoutOutcome.PAYMENT_DECLINED : CheckoutOutcome.FAILED;
            return new CheckoutResult(p.orderId(), o, p.amountCents(), steps, List.of(), null);
        }
        Optional<Order> decided;
        try {
            // ONE transaction: every write below commits together or not at all. The modules'
            // own inTransaction calls join it because their schemas live in this database.
            decided = schema.inTransaction(5, () -> {
                // The payment took time. If this id has an order by now, a parallel repeat of this
                // checkout or the reconciliation was faster, and its order stands.
                Optional<Order> other = book.get(p.orderId());
                if (other.isPresent()) {
                    return other;
                }
                ReserveResult r = inventory.reserve(p.orderId(), OrderBook.quantities(p.lines()));
                if (r != ReserveResult.RESERVED) {
                    throw new OutOfStock();
                }
                inventory.commit(p.orderId());
                book.put(new Order(p.orderId(), p.userId(), p.lines(), p.amountCents(), OrderStatus.CONFIRMED,
                        null));
                // The cart was read before the payment. Clearing what was paid for checks it again:
                // two parallel checkouts of one cart must not both sell it.
                if (!cart.clear(p.orderId(), p.userId(), p.lines())) {
                    throw new CartChanged();
                }
                return Optional.<Order>empty();
            });
        } catch (OutOfStock e) {
            return refused(p, steps, CheckoutOutcome.OUT_OF_STOCK, OrderBook.OUT_OF_STOCK);
        } catch (CartChanged e) {
            return refused(p, steps, CheckoutOutcome.CART_CHANGED, OrderBook.CART_CHANGED);
        } catch (RuntimeException e) {
            Order order = giveUp(p, OrderStatus.CANCELLED, e.getMessage());
            if (order.status() == OrderStatus.CONFIRMED) {
                return repeated(order);
            }
            steps.add("transaction: failed and rolled back (" + e.getMessage() + ")");
            return new CheckoutResult(p.orderId(), CheckoutOutcome.FAILED, p.amountCents(), steps,
                    List.of(refund(p.orderId())), e.getMessage());
        }
        if (decided.isPresent()) {
            return repeated(decided.get());
        }
        steps.add("transaction: stock sold + order CONFIRMED + cart cleared, one commit");
        return new CheckoutResult(p.orderId(), CheckoutOutcome.CONFIRMED, p.amountCents(), steps, List.of(), null);
    }

    /**
     * Stores why this checkout ends without a sale, BEFORE its payment is refunded. A parallel
     * repeat of the same checkout uses the same payment: either it finds this row in its
     * transaction and sells nothing, or its order was confirmed first and the payment must stay.
     *
     * @return the order that is stored now; refund nothing if it is CONFIRMED
     */
    private Order giveUp(Prepared p, OrderStatus status, String reason) {
        return book.putIfAbsent(new Order(p.orderId(), p.userId(), p.lines(), p.amountCents(), status, reason));
    }

    private CheckoutResult refused(Prepared p, List<String> steps, CheckoutOutcome outcome, String reason) {
        Order order = giveUp(p, OrderStatus.REJECTED, reason);
        if (order.status() == OrderStatus.CONFIRMED) {
            return repeated(order);
        }
        steps.add("transaction: " + reason + ", rolled back (no stock, order or cart row changed)");
        return new CheckoutResult(p.orderId(), outcome, p.amountCents(), steps, List.of(refund(p.orderId())), null);
    }

    private String refund(String orderId) {
        try {
            return "payments: " + payments.refundIfCharged(orderId);
        } catch (RuntimeException e) {
            return "payments: refund failed (" + e.getMessage() + "), left for reconciliation";
        }
    }

    @Override
    public synchronized int reconcile() {
        Set<String> seen = new HashSet<>();
        int settled = 0;
        for (Payment paid : payments.unsettled()) {
            String id = paid.id();
            if (confirmed(id)) {
                continue;
            }
            if (!suspects.contains(id)) {
                seen.add(id); // probably a checkout between its payment and its commit
                continue;
            }
            // As in giveUp: the order row decides, so a checkout that is still running sells nothing.
            Order order = book.putIfAbsent(new Order(id, paid.userId(), List.of(), paid.amountCents(),
                    OrderStatus.CANCELLED, "paid but never finished"));
            if (order.status() == OrderStatus.CONFIRMED) {
                continue;
            }
            try {
                payments.refundIfCharged(id);
                settled++;
            } catch (DependencyException e) {
                seen.add(id); // the provider is down: the next pass tries again
            }
        }
        suspects = seen;
        return settled;
    }

    private boolean confirmed(String orderId) {
        return book.get(orderId).map(o -> o.status() == OrderStatus.CONFIRMED).orElse(false);
    }

    private static CheckoutResult repeated(Order o) {
        return new CheckoutResult(o.id(), OrderBook.outcomeOf(o), o.amountCents(),
                List.of("orders: " + o.id() + " already exists (repeated checkout), nothing done again"), List.of(),
                null);
    }

    @Override
    public Optional<Order> order(String orderId) {
        return book.get(orderId);
    }

    @Override
    public List<Order> orders() {
        return book.all();
    }
}
