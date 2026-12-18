package com.tutorials.architectures.modules.orders.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.ProcessCrash;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.orders.SagaRun;
import com.tutorials.architectures.modules.orders.SagaStep;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.support.TimeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Checkout of the microservices as an orchestrated saga (see {@link SagaOrders}).
 *
 * <p>The saga log ({@code orders.sagas}) is written in the same local transaction as the order
 * row, and every step is logged BEFORE its remote call. After a crash, {@link #recover} reads
 * the log: a saga that had not taken the money is compensated (backward recovery), one that
 * had is completed (forward recovery). Every remote call carries the order id as its
 * idempotency key, so a retry or a recovery that repeats a call is harmless.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaCheckout implements SagaOrders {

    /** One row of the saga log. */
    record SagaLog(String orderId, String userId, List<CartLine> lines, long amountCents, SagaStep step,
                   String failure, long updatedAtMicros) {
        SagaLog {
            lines = List.copyOf(lines);
        }
    }

    private static final String SAGAS = "sagas";

    private final OrderBook book;
    private final Schema schema;
    private final CatalogApi catalog;
    private final CartApi cart;
    private final InventoryApi inventory;
    private final PaymentsApi payments;
    private final SagaOptions options;
    private final TimeSource clock;

    /**
     * Creates the module.
     *
     * @param schema    the orders schema (the orders service's own database)
     * @param catalog   catalog API
     * @param cart      cart API
     * @param inventory inventory API
     * @param payments  payments API
     * @param options   saga options
     * @param clock     time of saga log updates (recovery skips sagas updated recently: they are in flight)
     */
    public SagaCheckout(Schema schema, CatalogApi catalog, CartApi cart, InventoryApi inventory, PaymentsApi payments,
                        SagaOptions options, TimeSource clock) {
        this.book = new OrderBook(schema);
        this.schema = schema;
        this.catalog = catalog;
        this.cart = cart;
        this.inventory = inventory;
        this.payments = payments;
        this.options = options;
        this.clock = clock;
    }

    @Override
    public String style() {
        return "saga";
    }

    @Override
    public CheckoutResult checkout(String userId, String checkoutId) {
        SagaRun run = start(userId, checkoutId);
        if (run.failed()) {
            return compensate(run);
        }
        if (run.step() != SagaStep.STARTED) {
            return result(run, run.failure() == null ? CheckoutOutcome.PENDING : run.failure());
        }
        run = reserve(run);
        if (run.failed()) {
            return compensate(run);
        }
        run = charge(run);
        if (run.failed()) {
            return compensate(run);
        }
        return complete(run);
    }

    @Override
    public SagaRun start(String userId, String checkoutId) {
        String orderId = book.orderId(checkoutId);
        List<String> steps = new ArrayList<>();
        Optional<Order> existing = book.get(orderId);
        if (existing.isPresent()) {
            Order o = existing.get();
            steps.add("orders: " + orderId + " already exists (repeated checkout), nothing done again");
            CheckoutOutcome out = switch (o.status()) {
                case CONFIRMED -> CheckoutOutcome.CONFIRMED;
                case PENDING -> null;
                case REJECTED -> "out of stock".equals(o.reason()) ? CheckoutOutcome.OUT_OF_STOCK
                        : "empty cart".equals(o.reason()) ? CheckoutOutcome.EMPTY_CART
                        : CheckoutOutcome.PAYMENT_DECLINED;
                case CANCELLED -> o.reason() != null && o.reason().contains("DECLINED")
                        ? CheckoutOutcome.PAYMENT_DECLINED : CheckoutOutcome.FAILED;
            };
            return new SagaRun(orderId, o.userId(), o.lines(), o.amountCents(), SagaStep.DONE, out,
                    out == CheckoutOutcome.CONFIRMED ? null : o.reason(), steps, List.of());
        }
        Cart c;
        Map<String, Long> prices;
        try {
            c = cart.cart(userId);
            steps.add("cart: read " + OrderBook.units(c.lines()));
            if (c.isEmpty()) {
                return new SagaRun(orderId, userId, List.of(), 0, SagaStep.STARTED, CheckoutOutcome.EMPTY_CART,
                        "empty cart", steps, List.of());
            }
            prices = catalog.prices(OrderBook.quantities(c.lines()).keySet());
        } catch (DependencyException e) {
            steps.add("read failed: " + e.getMessage());
            return new SagaRun(orderId, userId, List.of(), 0, SagaStep.STARTED, CheckoutOutcome.FAILED,
                    e.getMessage(), steps, List.of());
        }
        long amount = OrderBook.total(c.lines(), prices);
        steps.add("catalog: priced " + prices.size() + " SKUs, total " + amount + " cents");
        Order order = new Order(orderId, userId, c.lines(), amount, OrderStatus.PENDING, null);
        schema.inTransaction(5, () -> {
            book.put(order);
            log(new SagaLog(orderId, userId, c.lines(), amount, SagaStep.STARTED, null, clock.micros()));
            return null;
        });
        steps.add("orders: order PENDING" + (options.durableLog() ? " + saga log STARTED (one local commit)" : ""));
        SagaRun run = new SagaRun(orderId, userId, c.lines(), amount, SagaStep.STARTED, null, null, steps, List.of());
        crashPoint(SagaStep.STARTED);
        return run;
    }

    @Override
    public SagaRun reserve(SagaRun run) {
        run = advance(run, SagaStep.RESERVING, null);
        ReserveResult r;
        try {
            r = inventory.reserve(run.orderId(), OrderBook.quantities(run.lines()));
        } catch (DependencyException e) {
            return run.fail(CheckoutOutcome.FAILED, e.getMessage(), "inventory: " + e.getMessage());
        }
        if (r != ReserveResult.RESERVED) {
            return run.fail(CheckoutOutcome.OUT_OF_STOCK, "out of stock", "inventory: " + r);
        }
        run = advance(run, SagaStep.RESERVED, "inventory: RESERVED");
        crashPoint(SagaStep.RESERVED);
        return run;
    }

    @Override
    public SagaRun charge(SagaRun run) {
        run = advance(run, SagaStep.CHARGING, null);
        crashPoint(SagaStep.CHARGING);
        PaymentResult paid;
        try {
            paid = payments.charge(run.orderId(), run.userId(), run.amountCents());
        } catch (DependencyException e) {
            return run.fail(CheckoutOutcome.FAILED, e.getMessage(), "payments: " + e.getMessage());
        }
        if (paid.status() != PaymentStatus.APPROVED) {
            return run.fail(paid.status() == PaymentStatus.DECLINED ? CheckoutOutcome.PAYMENT_DECLINED
                    : CheckoutOutcome.FAILED, "payment " + paid.status(), "payments: " + paid.status());
        }
        run = advance(run, SagaStep.CHARGED, "payments: APPROVED" + (paid.duplicate() ? " (repeated request)" : ""));
        crashPoint(SagaStep.CHARGED);
        return run;
    }

    @Override
    public CheckoutResult complete(SagaRun run) {
        run = advance(run, SagaStep.COMPLETING, null);
        try {
            inventory.commit(run.orderId());
            run = run.forward(SagaStep.COMPLETING, "inventory: committed (stock sold)");
        } catch (DependencyException e) {
            run = run.forward(SagaStep.COMPLETING, "inventory: " + e.getMessage() + "; recovery will finish");
            return result(run, CheckoutOutcome.PENDING);
        }
        String orderId = run.orderId();
        schema.inTransaction(5, () -> {
            book.get(orderId).ifPresent(o -> book.put(o.with(OrderStatus.CONFIRMED, null)));
            log(logOf(runFor(orderId), SagaStep.DONE));
            return null;
        });
        run = run.forward(SagaStep.DONE, "orders: CONFIRMED" + (options.durableLog() ? ", saga log DONE" : ""));
        try {
            cart.clear(run.userId());
            run = run.forward(SagaStep.DONE, "cart: cleared");
        } catch (DependencyException e) {
            run = run.forward(SagaStep.DONE, "cart: clear failed (" + e.getMessage() + "), harmless: the order is "
                    + "confirmed");
        }
        return result(run, CheckoutOutcome.CONFIRMED);
    }

    @Override
    public CheckoutResult compensate(SagaRun run) {
        CheckoutOutcome outcome = run.failure() == null ? CheckoutOutcome.FAILED : run.failure();
        if (run.step() == SagaStep.DONE || run.lines().isEmpty()) {
            return result(run, outcome); // a repeated checkout, an empty cart or failed reads: nothing written
        }
        SagaStep reached = run.step();
        String why = run.reason();
        run = run.undo(SagaStep.COMPENSATING, null);
        logStep(run.orderId(), SagaStep.COMPENSATING, why);
        // Newest step first. Each compensation is tried even if an earlier one failed, so a
        // payments outage does not keep the stock held; what failed stays in the log.
        boolean complete = true;
        if (reached.ordinal() >= SagaStep.CHARGING.ordinal()) {
            try {
                run = run.undo(SagaStep.COMPENSATING, "payments: " + payments.refundIfCharged(run.orderId()));
            } catch (DependencyException e) {
                complete = false;
                run = run.undo(SagaStep.COMPENSATING, "payments: void failed (" + e.getMessage()
                        + "), left in the saga log for recovery");
            }
        }
        if (reached.ordinal() >= SagaStep.RESERVING.ordinal()) {
            try {
                boolean released = inventory.release(run.orderId());
                run = run.undo(SagaStep.COMPENSATING, "inventory: " + (released ? "released" : "nothing held"));
            } catch (DependencyException e) {
                complete = false;
                run = run.undo(SagaStep.COMPENSATING, "inventory: release failed (" + e.getMessage()
                        + "), left in the saga log for recovery");
            }
        }
        boolean nothingTaken = reached.ordinal() < SagaStep.RESERVED.ordinal()
                || outcome == CheckoutOutcome.OUT_OF_STOCK;
        OrderStatus end = nothingTaken && outcome != CheckoutOutcome.FAILED ? OrderStatus.REJECTED
                : OrderStatus.CANCELLED;
        String orderId = run.orderId();
        SagaStep logged = complete ? SagaStep.COMPENSATED : SagaStep.COMPENSATING;
        schema.inTransaction(5, () -> {
            book.get(orderId).ifPresent(o -> book.put(o.with(end, why)));
            log(logOf(runFor(orderId), logged));
            return null;
        });
        run = run.undo(logged, "orders: " + end + (complete ? "" : ", saga log COMPENSATING"));
        return result(run, outcome);
    }

    @Override
    public int recover() {
        return recoverOlderThan(-1);
    }

    @Override
    public int recoverOlderThan(long ageMicros) {
        if (!options.durableLog()) {
            return 0;
        }
        int finished = 0;
        long now = clock.micros();
        for (SagaLog l : schema.scan(SAGAS, SagaLog.class)) {
            if (l.step().terminal() || (ageMicros >= 0 && now - l.updatedAtMicros() < ageMicros)) {
                continue;
            }
            SagaRun run = new SagaRun(l.orderId(), l.userId(), l.lines(), l.amountCents(), l.step(), null, null,
                    List.of("recovery: found saga at " + l.step()), List.of());
            if (l.step() == SagaStep.CHARGED || l.step() == SagaStep.COMPLETING) {
                complete(run); // the money is taken: finish forward
            } else {
                // Not paid (or compensation unfinished): undo everything that may have happened.
                // Every compensation is idempotent, so undoing a step that never ran is harmless.
                SagaStep from = l.step() == SagaStep.COMPENSATING ? SagaStep.CHARGING : l.step();
                compensate(new SagaRun(l.orderId(), l.userId(), l.lines(), l.amountCents(), from,
                        CheckoutOutcome.FAILED, l.failure() == null ? "recovered after a crash" : l.failure(),
                        run.steps(), List.of()));
            }
            SagaLog after = schema.get(SAGAS, l.orderId(), SagaLog.class);
            if (after != null && after.step().terminal()) {
                finished++;
            }
        }
        return finished;
    }

    /** @return the saga log rows that are not finished (tests and stats) */
    public List<String> unfinished() {
        List<String> out = new ArrayList<>();
        for (SagaLog l : schema.scan(SAGAS, SagaLog.class)) {
            if (!l.step().terminal()) {
                out.add(l.orderId() + "@" + l.step());
            }
        }
        return out;
    }

    @Override
    public Optional<Order> order(String orderId) {
        return book.get(orderId);
    }

    @Override
    public List<Order> orders() {
        return book.all();
    }

    private SagaRun advance(SagaRun run, SagaStep next, String note) {
        logStep(run.orderId(), next, null);
        return run.forward(next, note);
    }

    private void logStep(String orderId, SagaStep step, String failure) {
        if (!options.durableLog()) {
            return;
        }
        schema.inTransaction(5, () -> {
            SagaLog l = schema.get(SAGAS, orderId, SagaLog.class);
            if (l != null) {
                schema.put(SAGAS, orderId, new SagaLog(orderId, l.userId(), l.lines(), l.amountCents(), step,
                        failure != null ? failure : l.failure(), clock.micros()));
            }
            return null;
        });
    }

    private void log(SagaLog l) {
        if (options.durableLog() && l != null) {
            schema.put(SAGAS, l.orderId(), l);
        }
    }

    private SagaLog runFor(String orderId) {
        return options.durableLog() ? schema.get(SAGAS, orderId, SagaLog.class) : null;
    }

    private SagaLog logOf(SagaLog l, SagaStep step) {
        return l == null ? null : new SagaLog(l.orderId(), l.userId(), l.lines(), l.amountCents(), step, l.failure(),
                clock.micros());
    }

    private void crashPoint(SagaStep step) {
        if (options.crashAfter() == step) {
            throw new ProcessCrash("orders crashed after logging " + step);
        }
    }

    private static CheckoutResult result(SagaRun run, CheckoutOutcome outcome) {
        return new CheckoutResult(run.orderId(), outcome, run.amountCents(), run.steps(), run.compensations(),
                outcome == CheckoutOutcome.CONFIRMED || outcome == CheckoutOutcome.PENDING ? null : run.reason());
    }
}
