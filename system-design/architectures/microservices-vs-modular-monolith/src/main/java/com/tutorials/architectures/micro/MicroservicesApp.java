package com.tutorials.architectures.micro;

import com.tutorials.architectures.app.Seed;
import com.tutorials.architectures.app.Shop;
import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.http.JsonHttpServer;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.Carts;
import com.tutorials.architectures.modules.catalog.Catalog;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.inventory.Inventory;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.Orders;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.payments.Payments;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.psp.FakePaymentProvider;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.support.TimeSource;
import com.tutorials.architectures.tracing.Tracer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The microservices: each module runs as its own HTTP service (in-process servers on free
 * ports), each with its OWN database, found through a {@link ServiceRegistry}, calling each
 * other through {@link RpcClient}s with deadlines, retries and tracing headers. The gateway
 * (this object, behind {@code ShopHttpServer}) calls catalog, cart, orders and
 * inventory (for {@code GET /stock}); orders runs checkout as a saga over cart, catalog, inventory
 * and payments.
 *
 * <pre>
 *   gateway -> catalog      (catalog-db)
 *           -> cart         (cart-db)      -> catalog
 *           -> orders       (orders-db)    -> cart, catalog, inventory, payments
 *           -> inventory    (inventory-db)
 *                                             payments  (payments-db) -> external provider
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class MicroservicesApp implements Shop {

    /** The services in start order (callees first). */
    public static final List<String> SERVICES = List.of("catalog", "inventory", "payments", "cart", "orders");

    /**
     * Deployment settings.
     *
     * @param instances  instances per service
     * @param threads    HTTP worker threads per instance
     * @param rpc        RPC client settings
     * @param ttlMicros  registry heartbeat TTL
     * @param saga       saga settings
     * @param products   products to seed
     * @param stock      units per product
     * @param heartbeats true to send heartbeats every second from a background thread (false in
     *                   tests that move a virtual clock themselves)
     */
    public record Config(int instances, int threads, RpcClient.Options rpc, long ttlMicros, SagaOptions saga,
                         int products, int stock, boolean heartbeats) {

        /** @return 1 instance each, 16 threads, default RPC options, 3 s TTL, 50 products of 1,000 units */
        public static Config defaults() {
            return new Config(1, 16, RpcClient.Options.defaults(), 3_000_000, SagaOptions.defaults(), 50, 1_000, true);
        }
    }

    /** One running instance. */
    private record Host(String service, String id, JsonHttpServer server) {
    }

    private final Config config;
    private final TimeSource clock;
    private final Metrics metrics;
    private final Tracer tracer;
    private final Consumer<String> log;
    private final ServiceRegistry registry;
    private final FakePaymentProvider psp = new FakePaymentProvider();
    private final Map<String, Database> databases = new LinkedHashMap<>();
    private final Map<String, List<Host>> hosts = new LinkedHashMap<>();
    private final Map<String, RpcClient> clients = new LinkedHashMap<>();
    private final CatalogApi catalogModule;
    private final CartApi cartModule;
    private final InventoryApi inventoryModule;
    private final PaymentsApi paymentsModule;
    private final SagaOrders ordersModule;
    private final CatalogApi gwCatalog;
    private final CartApi gwCart;
    private final RemoteOrders gwOrders;
    private final RemoteInventory gwInventory;
    private ScheduledExecutorService heartbeats;
    private ScheduledExecutorService recovery;

    /**
     * Builds and starts every service.
     *
     * @param config  settings
     * @param clock   time source (registry, spans)
     * @param metrics registry shared by every in-process service (labels say which)
     * @param tracer  the trace collector
     * @param log     log lines of every service
     */
    public MicroservicesApp(Config config, TimeSource clock, Metrics metrics, Tracer tracer, Consumer<String> log) {
        this.config = config;
        this.clock = clock;
        this.metrics = metrics;
        this.tracer = tracer;
        this.log = log;
        this.registry = new ServiceRegistry(clock, config.ttlMicros());
        for (String s : SERVICES) {
            databases.put(s, new Database(s + "-db"));
        }
        // Each module gets its own database; its callers get HTTP clients.
        catalogModule = Catalog.create(databases.get("catalog").claimSchema(Catalog.MODULE, Catalog.MODULE));
        inventoryModule = Inventory.create(databases.get("inventory").claimSchema(Inventory.MODULE, Inventory.MODULE));
        paymentsModule = Payments.create(databases.get("payments").claimSchema(Payments.MODULE, Payments.MODULE), psp);
        cartModule = Carts.create(databases.get("cart").claimSchema(Carts.MODULE, Carts.MODULE),
                new RemoteCatalog(client("cart")));
        RpcClient fromOrders = client("orders");
        ordersModule = Orders.saga(databases.get("orders").claimSchema(Orders.MODULE, Orders.MODULE),
                new RemoteCatalog(fromOrders), new RemoteCart(fromOrders), new RemoteInventory(fromOrders),
                new RemotePayments(fromOrders), config.saga(), clock);
        RpcClient fromGateway = client("gateway");
        gwCatalog = new RemoteCatalog(fromGateway);
        gwCart = new RemoteCart(fromGateway);
        gwOrders = new RemoteOrders(fromGateway);
        gwInventory = new RemoteInventory(fromGateway);
        for (String s : SERVICES) {
            hosts.put(s, new ArrayList<>());
            for (int i = 1; i <= config.instances(); i++) {
                launch(s, s + "-" + i);
            }
        }
        Seed.apply(catalogModule, inventoryModule, config.products(), config.stock());
        if (config.heartbeats()) {
            heartbeats = background("heartbeats");
            heartbeats.scheduleAtFixedRate(this::heartbeatAll, 1, 1, TimeUnit.SECONDS);
            // The orders service's recovery loop: sagas stuck for 5 s (a compensation that
            // failed, a completion that could not reach inventory) are finished in the background.
            // It has its own thread: it waits for slow services, and if the heartbeats waited with
            // it, every instance would fall out of the registry.
            recovery = background("saga-recovery");
            recovery.scheduleWithFixedDelay(() -> {
                try {
                    ordersModule.recoverOlderThan(5_000_000);
                } catch (RuntimeException e) {
                    log.accept("{\"level\":\"WARN\",\"msg\":\"saga recovery failed\",\"error\":\""
                            + e.getClass().getSimpleName() + "\"}");
                }
            }, 2, 2, TimeUnit.SECONDS);
        }
    }

    private static ScheduledExecutorService background(String name) {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    private RpcClient client(String from) {
        return clients.computeIfAbsent(from, f -> new RpcClient(f, registry, tracer, metrics, config.rpc()));
    }

    private void launch(String service, String id) {
        try {
            JsonHttpServer s = new JsonHttpServer(service, 0, config.threads(), metrics, tracer, log);
            switch (service) {
                case "catalog" -> ServiceRoutes.catalog(s, catalogModule, metrics);
                case "cart" -> ServiceRoutes.cart(s, cartModule, metrics);
                case "inventory" -> ServiceRoutes.inventory(s, inventoryModule, metrics);
                case "payments" -> ServiceRoutes.payments(s, paymentsModule, metrics);
                case "orders" -> ServiceRoutes.orders(s, ordersModule, metrics);
                default -> throw new IllegalArgumentException("unknown service " + service);
            }
            s.start();
            hosts.get(service).add(new Host(service, id, s));
            registry.register(service, id, s.baseUrl());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Sends one heartbeat for every running instance (the background thread calls this). */
    public synchronized void heartbeatAll() {
        for (List<Host> list : hosts.values()) {
            for (Host h : list) {
                registry.heartbeat(h.id());
            }
        }
    }

    /** @return the registry */
    public ServiceRegistry registry() {
        return registry;
    }

    /** @return the tracer */
    public Tracer tracer() {
        return tracer;
    }

    /** @return each service's database */
    public Map<String, Database> databases() {
        return databases;
    }

    /** @return the orders module inside the orders service (for recovery and inspection) */
    public SagaOrders ordersModule() {
        return ordersModule;
    }

    /** @return the inventory module inside the inventory service */
    public InventoryApi inventoryModule() {
        return inventoryModule;
    }

    /** @return the payments module inside the payments service */
    public PaymentsApi paymentsModule() {
        return paymentsModule;
    }

    /** @return the cart module inside the cart service */
    public CartApi cartModule() {
        return cartModule;
    }

    /**
     * The faults of every instance of a service.
     *
     * @param service the service
     * @return one per instance
     */
    public synchronized List<JsonHttpServer.Faults> faults(String service) {
        List<JsonHttpServer.Faults> out = new ArrayList<>();
        for (Host h : hosts.getOrDefault(service, List.of())) {
            out.add(h.server().faults());
        }
        return out;
    }

    /**
     * Base URLs of a service's running instances.
     *
     * @param service the service
     * @return the URLs
     */
    public synchronized List<String> urls(String service) {
        List<String> out = new ArrayList<>();
        for (Host h : hosts.getOrDefault(service, List.of())) {
            out.add(h.server().baseUrl());
        }
        return out;
    }

    /** @return RPC attempts made by every caller (gateway included) */
    public long rpcAttempts() {
        long n = 0;
        for (RpcClient c : clients.values()) {
            n += c.attempts();
        }
        return n;
    }

    @Override
    public String mode() {
        return "microservices";
    }

    @Override
    public List<Product> products(int limit) {
        return gwCatalog.products(limit);
    }

    @Override
    public Optional<Product> product(String sku) {
        return gwCatalog.product(sku);
    }

    @Override
    public Cart addToCart(String userId, String sku, int qty) {
        return gwCart.add(userId, sku, qty);
    }

    @Override
    public Cart cart(String userId) {
        return gwCart.cart(userId);
    }

    @Override
    public CheckoutResult checkout(String userId, String checkoutId) {
        try {
            return gwOrders.checkout(userId, checkoutId);
        } catch (DependencyException e) {
            if (checkoutId == null || e.kind() != DependencyException.Kind.TIMEOUT) {
                throw e;
            }
            // The orders service did not answer in time, but its saga goes on and may well confirm
            // the order. "Failed" would be a lie, and the id tells the customer where to look.
            return new CheckoutResult("ord-" + checkoutId, CheckoutOutcome.PENDING, 0,
                    List.of("gateway: " + e.getMessage() + "; the checkout goes on, ask GET /orders/ord-" + checkoutId),
                    List.of(), null);
        }
    }

    @Override
    public Optional<Order> order(String orderId) {
        return gwOrders.order(orderId);
    }

    @Override
    public int available(String sku) {
        return gwInventory.available(sku);
    }

    @Override
    public synchronized Map<String, Object> topology() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode());
        List<Object> procs = new ArrayList<>();
        procs.add(Map.of("name", "gateway", "calls", List.of("catalog", "cart", "orders", "inventory")));
        for (Map.Entry<String, List<Host>> e : hosts.entrySet()) {
            for (Host h : e.getValue()) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("name", h.id());
                p.put("url", h.server().baseUrl());
                p.put("database", e.getKey() + "-db");
                p.put("up", !h.server().faults().down());
                procs.add(p);
            }
        }
        m.put("processes", procs);
        List<Object> dbs = new ArrayList<>();
        for (Database d : databases.values()) {
            dbs.add(Map.of("name", d.name(), "schemas", d.schemas().keySet().stream().toList()));
        }
        m.put("databases", dbs);
        List<Object> reg = new ArrayList<>();
        for (ServiceRegistry.Instance i : registry.all()) {
            reg.add(Map.of("service", i.service(), "id", i.id(), "url", i.baseUrl()));
        }
        m.put("registry", reg);
        return m;
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode());
        Map<String, Object> dbs = new LinkedHashMap<>();
        for (Database d : databases.values()) {
            dbs.put(d.name(), d.stats());
        }
        m.put("databases", dbs);
        Map<String, Integer> byStatus = new TreeMap<>();
        for (Order o : ordersModule.orders()) {
            byStatus.merge(o.status().name(), 1, Integer::sum);
        }
        m.put("orders", byStatus);
        SagaOrders.Backlog open = ordersModule.backlog();
        m.put("sagas", Map.of("unfinished", (long) open.sagas(), "oldestSeconds", open.oldestAgeMicros() / 1e6));
        m.put("rpcAttempts", rpcAttempts());
        m.put("psp", psp.stats());
        return m;
    }

    /**
     * Crashes every instance of a service: its servers stop (connections are refused) but it
     * stays in the registry until its heartbeats are missed for the TTL, as a real crash would.
     *
     * @param service the service
     */
    @Override
    public synchronized void stop(String service) {
        List<Host> list = hosts.get(service);
        if (list == null) {
            throw new IllegalArgumentException("unknown service " + service + "; one of " + SERVICES);
        }
        for (Host h : list) {
            h.server().stop();
        }
        list.clear();
    }

    /**
     * Starts a stopped service again (new instances on new ports, registered again).
     *
     * @param service the service
     */
    @Override
    public synchronized void start(String service) {
        List<Host> list = hosts.get(service);
        if (list == null) {
            throw new IllegalArgumentException("unknown service " + service + "; one of " + SERVICES);
        }
        if (!list.isEmpty()) {
            return;
        }
        for (int i = 1; i <= config.instances(); i++) {
            launch(service, service + "-" + i);
        }
    }

    /**
     * Adds one more instance of a service (scaling only the hot service).
     *
     * @param service the service
     * @return the new instance id
     */
    public synchronized String addInstance(String service) {
        String id = service + "-" + (hosts.get(service).size() + 1);
        launch(service, id);
        return id;
    }

    @Override
    public FakePaymentProvider psp() {
        return psp;
    }

    /** @return the clock */
    public TimeSource clock() {
        return clock;
    }

    @Override
    public synchronized void close() {
        if (heartbeats != null) {
            heartbeats.shutdownNow();
            recovery.shutdownNow();
        }
        for (List<Host> list : hosts.values()) {
            for (Host h : list) {
                h.server().stop();
            }
            list.clear();
        }
    }
}
