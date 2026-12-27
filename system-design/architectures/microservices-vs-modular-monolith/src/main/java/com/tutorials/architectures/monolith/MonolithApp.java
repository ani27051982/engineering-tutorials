package com.tutorials.architectures.monolith;

import com.tutorials.architectures.app.Seed;
import com.tutorials.architectures.app.Shop;
import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.Carts;
import com.tutorials.architectures.modules.catalog.Catalog;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.inventory.Inventory;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.Orders;
import com.tutorials.architectures.modules.orders.TransactionalOrders;
import com.tutorials.architectures.modules.payments.Payments;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.psp.FakePaymentProvider;
import com.tutorials.architectures.shared.DependencyException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The modular monolith: the five modules wired in one process over ONE database with a
 * schema per module. Module calls are plain Java calls; the checkout is one local ACID
 * transaction ({@link TransactionalOrders}).
 *
 * <p>This is the composition root: the only place that knows which implementation of each
 * module API is used. It only uses the modules' public packages (factories and APIs).
 *
 * @author Animesh Kumar Dubey
 */
public final class MonolithApp implements Shop {

    private final Database db;
    private final CatalogApi catalog;
    private final CartApi cart;
    private final InventoryApi inventory;
    private final PaymentsApi payments;
    private final TransactionalOrders orders;
    private final FakePaymentProvider psp;
    private volatile boolean down;
    private ScheduledExecutorService reconciliation;

    /**
     * Creates and seeds a monolith.
     *
     * @param products products to seed
     * @param stock    units per product
     */
    public MonolithApp(int products, int stock) {
        this(products, stock, UnaryOperator.identity());
    }

    /**
     * Creates and seeds a monolith whose payments API can be replaced (the strangler fig
     * migration routes it to an extracted payments service).
     *
     * @param products     products to seed
     * @param stock        units per product
     * @param wrapPayments wraps the in-process payments module
     */
    public MonolithApp(int products, int stock, UnaryOperator<PaymentsApi> wrapPayments) {
        this.db = new Database("shop-db");
        this.psp = new FakePaymentProvider();
        this.catalog = Catalog.create(db.claimSchema(Catalog.MODULE, Catalog.MODULE));
        this.cart = Carts.create(db.claimSchema(Carts.MODULE, Carts.MODULE), catalog);
        this.inventory = Inventory.create(db.claimSchema(Inventory.MODULE, Inventory.MODULE));
        this.payments = wrapPayments.apply(Payments.create(db.claimSchema(Payments.MODULE, Payments.MODULE), psp));
        this.orders = Orders.transactional(db.claimSchema(Orders.MODULE, Orders.MODULE), catalog, cart, inventory,
                payments);
        Seed.apply(catalog, inventory, products, stock);
    }

    /**
     * Starts the background job that refunds payments whose checkout never finished (see
     * {@link TransactionalOrders#reconcile}). The server runs it, tests and examples call the job
     * themselves.
     *
     * @param everyMillis pause between two passes; longer than a checkout can take
     * @param log         receives one JSON line when a pass fails
     */
    public synchronized void startReconciliation(long everyMillis, Consumer<String> log) {
        reconciliation = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "reconciliation");
            t.setDaemon(true);
            return t;
        });
        reconciliation.scheduleWithFixedDelay(() -> {
            try {
                if (!down) {
                    orders.reconcile();
                }
            } catch (RuntimeException e) {
                log.accept("{\"level\":\"WARN\",\"msg\":\"reconciliation failed\",\"error\":\""
                        + e.getClass().getSimpleName() + "\"}");
            }
        }, everyMillis, everyMillis, TimeUnit.MILLISECONDS);
    }

    /** @return the shared database */
    public Database database() {
        return db;
    }

    /** @return the orders module */
    public TransactionalOrders orders() {
        return orders;
    }

    /** @return the payments API in use */
    public PaymentsApi payments() {
        return payments;
    }

    /** @return the inventory module */
    public InventoryApi inventory() {
        return inventory;
    }

    /** @return the cart module */
    public CartApi carts() {
        return cart;
    }

    @Override
    public String mode() {
        return "monolith";
    }

    private <T> T up(Supplier<T> work) {
        if (down) {
            throw new DependencyException("monolith", DependencyException.Kind.UNAVAILABLE,
                    "the monolith process is down: every route fails");
        }
        return work.get();
    }

    @Override
    public List<Product> products(int limit) {
        return up(() -> catalog.products(limit));
    }

    @Override
    public Optional<Product> product(String sku) {
        return up(() -> catalog.product(sku));
    }

    @Override
    public Cart addToCart(String userId, String sku, int qty) {
        return up(() -> cart.add(userId, sku, qty));
    }

    @Override
    public Cart cart(String userId) {
        return up(() -> cart.cart(userId));
    }

    @Override
    public CheckoutResult checkout(String userId, String checkoutId) {
        return up(() -> orders.checkout(userId, checkoutId));
    }

    @Override
    public Optional<Order> order(String orderId) {
        return up(() -> orders.order(orderId));
    }

    @Override
    public int available(String sku) {
        return up(() -> inventory.available(sku));
    }

    @Override
    public Map<String, Object> topology() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode());
        m.put("processes", List.of(Map.of("name", "monolith", "modules",
                List.of("catalog", "cart", "inventory", "payments", "orders"), "up", !down)));
        m.put("databases", List.of(Map.of("name", db.name(), "schemas", db.schemas().keySet().stream().toList())));
        m.put("networkHopsPerCheckout", 0);
        return m;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode());
        m.put("databases", Map.of(db.name(), db.stats()));
        Map<String, Integer> byStatus = new TreeMap<>();
        for (Order o : orders.orders()) {
            byStatus.merge(o.status().name(), 1, Integer::sum);
        }
        m.put("orders", byStatus);
        m.put("psp", psp.stats());
        return m;
    }

    @Override
    public void stop(String component) {
        if (!"process".equals(component) && !"monolith".equals(component)) {
            throw new IllegalArgumentException("the monolith has one component: process");
        }
        down = true;
    }

    @Override
    public void start(String component) {
        if (!"process".equals(component) && !"monolith".equals(component)) {
            throw new IllegalArgumentException("the monolith has one component: process");
        }
        down = false;
    }

    @Override
    public FakePaymentProvider psp() {
        return psp;
    }

    @Override
    public synchronized void close() {
        if (reconciliation != null) {
            reconciliation.shutdownNow();
        }
    }
}
