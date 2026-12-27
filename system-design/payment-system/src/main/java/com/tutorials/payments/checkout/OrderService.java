package com.tutorials.payments.checkout;

import com.tutorials.payments.idempotency.IdempotencyKeyReusedException;
import com.tutorials.payments.payment.PaymentRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The order service and the saga's orchestrator.
 *
 * <p>The checkout saga, one local transaction per step, each step's message written to the
 * outbox in that same transaction:
 * <ol>
 *   <li><b>order</b>: reserve stock, create the order, send {@code ChargeRequested};</li>
 *   <li><b>payment</b> (another service): risk check, charge through the router, post the
 *       capture to the ledger, send {@code PaymentCaptured}, {@code PaymentFailed} or
 *       {@code PaymentHeld};</li>
 *   <li><b>order</b>: confirm and send {@code SendNotification}; or, on failure,
 *       <em>compensate</em> step 1 by releasing the stock;</li>
 *   <li><b>notification</b> (a third service): email the customer, exactly once.</li>
 * </ol>
 * A capture that arrives for an order that was cancelled meanwhile (it expired while the
 * payment's outcome was unknown) is compensated by a refund: {@code RefundRequested}, then
 * {@code PaymentRefunded}. There is no rollback across services, only forward steps that
 * undo earlier ones.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderService {

    /** An order and its history. */
    public static final class Order {
        private final String orderId;
        private final String merchantId;
        private final long amountMinor;
        private final String currency;
        private final String cardToken;
        private final String sku;
        private final Instant placedAt;
        private volatile OrderStatus status;
        private boolean stockReserved;
        private final List<String> history = new CopyOnWriteArrayList<>(); // read while the saga appends

        Order(String orderId, String merchantId, long amountMinor, String currency, String cardToken, String sku,
              Instant placedAt) {
            this.orderId = orderId;
            this.merchantId = merchantId;
            this.amountMinor = amountMinor;
            this.currency = currency;
            this.cardToken = cardToken;
            this.sku = sku;
            this.placedAt = placedAt;
        }

        /** @return the order id */
        public String orderId() {
            return orderId;
        }

        /** @return the merchant */
        public String merchantId() {
            return merchantId;
        }

        /** @return amount */
        public long amountMinor() {
            return amountMinor;
        }

        /** @return currency */
        public String currency() {
            return currency;
        }

        /** @return the status */
        public OrderStatus status() {
            return status;
        }

        /** @return true while stock is held for it */
        public boolean stockReserved() {
            return stockReserved;
        }

        /** @return every status change with its reason, oldest first */
        public List<String> history() {
            return List.copyOf(history);
        }

        boolean sameRequest(Order other) {
            return merchantId.equals(other.merchantId) && amountMinor == other.amountMinor
                    && currency.equals(other.currency) && cardToken.equals(other.cardToken) && sku.equals(other.sku);
        }

        void moveTo(OrderStatus s, String reason) {
            history.add((status == null ? "" : status + " -> ") + s + ": " + reason);
            status = s;
        }
    }

    private final ServiceDatabase db;
    private final Clock clock;
    private final Map<String, Order> orders = new LinkedHashMap<>();
    private final Map<String, Long> stock = new TreeMap<>();

    /**
     * @param db    this service's database (orders, stock, outbox, inbox)
     * @param clock injected clock
     * @param bus   where its incoming events arrive
     */
    public OrderService(ServiceDatabase db, Clock clock, MessageBus bus) {
        this.db = db;
        this.clock = clock;
        for (String type : List.of("PaymentCaptured", "PaymentFailed", "PaymentHeld", "PaymentRefunded")) {
            bus.subscribe(type, this::handle);
        }
    }

    /**
     * Limits the stock of an item (items without a limit are unlimited).
     *
     * @param sku   the item
     * @param units units available
     */
    public void setStock(String sku, long units) {
        db.transaction(tx -> stock.put(sku, units));
    }

    /**
     * @param sku the item
     * @return units available, or {@code Long.MAX_VALUE} when unlimited
     */
    public long stock(String sku) {
        return db.transaction(tx -> stock.getOrDefault(sku, Long.MAX_VALUE));
    }

    /**
     * Step 1. Idempotent by order id: placing the same order again returns it unchanged
     * and requests no second charge (a double-clicked checkout). The same id for a different
     * order is refused, and so is an order that could be charged but not booked (an amount
     * below our own fee, a currency that is none): both before anything happens.
     *
     * @param orderId    the client's order id
     * @param merchantId the merchant
     * @param amountMinor amount
     * @param currency   ISO code
     * @param cardToken  card token
     * @param sku        the item bought
     * @return the order
     * @throws IllegalArgumentException      if a field breaks the rules of {@link PaymentRequest}
     * @throws IdempotencyKeyReusedException if the id belongs to a different order
     */
    public Order place(String orderId, String merchantId, long amountMinor, String currency, String cardToken,
                       String sku) {
        new PaymentRequest(merchantId, amountMinor, currency, cardToken); // throws on a bad field
        Order o = new Order(orderId, merchantId, amountMinor, currency, cardToken, sku, clock.instant());
        return db.transaction(tx -> {
            Order existing = orders.get(orderId);
            if (existing != null) {
                if (!existing.sameRequest(o)) {
                    throw new IdempotencyKeyReusedException(orderId);
                }
                return existing;
            }
            long left = stock.getOrDefault(sku, Long.MAX_VALUE);
            if (left <= 0) {
                o.moveTo(OrderStatus.REJECTED, "out of stock");
                orders.put(orderId, o);
                return o;
            }
            if (left != Long.MAX_VALUE) {
                stock.put(sku, left - 1);
            }
            o.stockReserved = true;
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("merchantId", merchantId);
            data.put("amountMinor", amountMinor);
            data.put("currency", currency);
            data.put("cardToken", cardToken);
            tx.send("ChargeRequested", orderId, data);
            o.moveTo(OrderStatus.PAYMENT_PENDING, "stock reserved, payment requested");
            orders.put(orderId, o);
            return o;
        });
    }

    private void handle(Message m) {
        db.transaction(tx -> {
            if (!tx.firstDelivery(m)) {
                return null;
            }
            Order o = orders.get(m.orderId());
            if (o == null) {
                throw new NoSuchElementException("no order " + m.orderId());
            }
            OrderStatus s = o.status;
            boolean open = s == OrderStatus.PAYMENT_PENDING || s == OrderStatus.IN_REVIEW;
            switch (m.type()) {
                case "PaymentCaptured" -> {
                    if (open) {
                        notify(tx, o, "order_confirmed");
                        o.moveTo(OrderStatus.CONFIRMED, "paid via " + m.stringField("psp"));
                    } else if (s == OrderStatus.CANCELLED) {
                        // Compensation of the payment step: the order is gone, give the money back.
                        tx.send("RefundRequested", o.orderId, Map.of("reason", "order cancelled before capture"));
                        o.history.add("captured after cancellation: refund requested");
                    }
                }
                case "PaymentFailed" -> {
                    if (open) {
                        release(o);
                        notify(tx, o, "payment_failed");
                        o.moveTo(OrderStatus.CANCELLED, m.stringField("reason") + "; stock released");
                    }
                }
                case "PaymentHeld" -> {
                    if (s == OrderStatus.PAYMENT_PENDING) {
                        notify(tx, o, "order_in_review");
                        o.moveTo(OrderStatus.IN_REVIEW, m.stringField("reason"));
                    }
                }
                case "PaymentRefunded" -> {
                    if (s == OrderStatus.CANCELLED) {
                        notify(tx, o, "payment_refunded");
                        o.moveTo(OrderStatus.CANCELLED_REFUNDED, "refund " + m.stringField("refundId"));
                    }
                }
                default -> throw new IllegalArgumentException("unexpected " + m.type());
            }
            return null;
        });
    }

    private static void notify(ServiceDatabase.Tx tx, Order o, String template) {
        tx.send("SendNotification", o.orderId, Map.of("template", template));
    }

    private void release(Order o) {
        if (o.stockReserved) {
            Long left = stock.get(o.sku);
            if (left != null) {
                stock.put(o.sku, left + 1);
            }
            o.stockReserved = false;
        }
    }

    /**
     * Cancels orders still waiting for their payment after {@code maxAge} (for example,
     * the payment's outcome is unknown and the customer was told it failed). Stock is
     * released; if the charge later turns out to have succeeded, the capture triggers a
     * refund.
     *
     * @param maxAge how long an order may wait
     * @return orders cancelled
     */
    public int expire(Duration maxAge) {
        Instant now = clock.instant();
        return db.transaction(tx -> {
            int n = 0;
            for (Order o : orders.values()) {
                if (o.status == OrderStatus.PAYMENT_PENDING && !o.placedAt.plus(maxAge).isAfter(now)) {
                    release(o);
                    notify(tx, o, "order_expired");
                    o.moveTo(OrderStatus.CANCELLED, "payment not settled within " + maxAge.toSeconds() + " s");
                    n++;
                }
            }
            return n;
        });
    }

    /**
     * @param orderId an order
     * @return the order
     */
    public Order order(String orderId) {
        return db.transaction(tx -> {
            Order o = orders.get(orderId);
            if (o == null) {
                throw new NoSuchElementException("no order " + orderId);
            }
            return o;
        });
    }

    /** @return orders by status */
    public Map<OrderStatus, Long> countByStatus() {
        return db.transaction(tx -> {
            Map<OrderStatus, Long> out = new TreeMap<>();
            for (OrderStatus s : OrderStatus.values()) {
                out.put(s, 0L);
            }
            orders.values().forEach(o -> out.merge(o.status, 1L, Long::sum));
            return out;
        });
    }

    /** @return every order id, in placement order */
    public List<String> orderIds() {
        return db.transaction(tx -> List.copyOf(orders.keySet()));
    }
}
