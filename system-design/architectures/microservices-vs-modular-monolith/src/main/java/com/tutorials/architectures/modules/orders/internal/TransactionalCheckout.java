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
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.shared.DependencyException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    private final OrderBook book;
    private final Schema schema;
    private final CatalogApi catalog;
    private final CartApi cart;
    private final InventoryApi inventory;
    private final PaymentsApi payments;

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
        Optional<Order> existing = checkoutId == null ? Optional.empty() : book.get(book.orderId(checkoutId));
        if (existing.isPresent()) {
            return repeated(existing.get(), List.of());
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
            book.put(new Order(p.orderId(), p.userId(), p.lines(), p.amountCents(), OrderStatus.REJECTED,
                    "payment " + paid.status()));
            steps.add("orders: order REJECTED (one row, nothing else written)");
            CheckoutOutcome o = paid.status() == PaymentStatus.DECLINED
                    ? CheckoutOutcome.PAYMENT_DECLINED : CheckoutOutcome.FAILED;
            return new CheckoutResult(p.orderId(), o, p.amountCents(), steps, List.of(), null);
        }
        try {
            // ONE transaction: every write below commits together or not at all. The modules'
            // own inTransaction calls join it because their schemas live in this database.
            schema.inTransaction(5, () -> {
                ReserveResult r = inventory.reserve(p.orderId(), OrderBook.quantities(p.lines()));
                if (r != ReserveResult.RESERVED) {
                    throw new OutOfStock();
                }
                inventory.commit(p.orderId());
                book.put(new Order(p.orderId(), p.userId(), p.lines(), p.amountCents(), OrderStatus.CONFIRMED,
                        null));
                cart.clear(p.userId());
                return null;
            });
        } catch (OutOfStock e) {
            steps.add("transaction: out of stock, rolled back (no stock, order or cart row changed)");
            List<String> comp = List.of("payments: " + payments.refundIfCharged(p.orderId()));
            book.put(new Order(p.orderId(), p.userId(), p.lines(), p.amountCents(), OrderStatus.REJECTED,
                    "out of stock"));
            return new CheckoutResult(p.orderId(), CheckoutOutcome.OUT_OF_STOCK, p.amountCents(), steps, comp, null);
        } catch (RuntimeException e) {
            steps.add("transaction: failed and rolled back (" + e.getMessage() + ")");
            List<String> comp = new ArrayList<>();
            try {
                comp.add("payments: " + payments.refundIfCharged(p.orderId()));
            } catch (RuntimeException again) {
                comp.add("payments: refund failed (" + again.getMessage() + ")");
            }
            return new CheckoutResult(p.orderId(), CheckoutOutcome.FAILED, p.amountCents(), steps, comp,
                    e.getMessage());
        }
        steps.add("transaction: stock sold + order CONFIRMED + cart cleared, one commit");
        return new CheckoutResult(p.orderId(), CheckoutOutcome.CONFIRMED, p.amountCents(), steps, List.of(), null);
    }

    private static CheckoutResult repeated(Order o, List<String> steps) {
        List<String> s = new ArrayList<>(steps);
        s.add("orders: " + o.id() + " already exists (repeated checkout), nothing done again");
        CheckoutOutcome outcome = switch (o.status()) {
            case CONFIRMED -> CheckoutOutcome.CONFIRMED;
            case PENDING -> CheckoutOutcome.PENDING;
            case REJECTED -> "out of stock".equals(o.reason()) ? CheckoutOutcome.OUT_OF_STOCK
                    : CheckoutOutcome.PAYMENT_DECLINED;
            case CANCELLED -> CheckoutOutcome.FAILED;
        };
        return new CheckoutResult(o.id(), outcome, o.amountCents(), s, List.of(), null);
    }

    static CheckoutResult repeatedResult(Order o, List<String> steps) {
        return repeated(o, steps);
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
