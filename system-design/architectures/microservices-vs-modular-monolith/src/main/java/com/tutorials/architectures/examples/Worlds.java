package com.tutorials.architectures.examples;

import com.tutorials.architectures.app.Seed;
import com.tutorials.architectures.db.Database;
import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.Carts;
import com.tutorials.architectures.modules.catalog.Catalog;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.inventory.Inventory;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.orders.Orders;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.orders.TransactionalOrders;
import com.tutorials.architectures.modules.payments.Payments;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.psp.FakePaymentProvider;
import com.tutorials.architectures.sim.Links;
import com.tutorials.architectures.support.VirtualClock;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The two deployments wired in one JVM for the worked examples and the unit tests, with no
 * HTTP: the monolith (one database, in-process calls) and the microservices (one database
 * per service; every call between services goes through {@link Links}, which counts it as a
 * network hop and can make it fail the way a failed RPC would). The integration tests run
 * the same modules over real HTTP.
 *
 * @author Animesh Kumar Dubey
 */
public final class Worlds {

    private Worlds() {
    }

    /** The modular monolith. */
    public static final class Monolith {
        /** The one database. */
        public final Database db;
        /** Counts in-process module calls (never fails them). */
        public final Links calls = new Links();
        /** The provider. */
        public final FakePaymentProvider psp = new FakePaymentProvider();
        /** Catalog. */
        public final CatalogApi catalog;
        /** Cart. */
        public final CartApi cart;
        /** Inventory. */
        public final InventoryApi inventory;
        /** Payments. */
        public final PaymentsApi payments;
        /** Orders (one local transaction). */
        public final TransactionalOrders orders;

        Monolith(boolean validateReads, int products, int stock) {
            db = new Database("shop-db", validateReads);
            CatalogApi cat = Catalog.create(db.claimSchema(Catalog.MODULE, Catalog.MODULE));
            catalog = calls.wrap("catalog", CatalogApi.class, cat);
            cart = calls.wrap("cart", CartApi.class, Carts.create(db.claimSchema(Carts.MODULE, Carts.MODULE), catalog));
            InventoryApi inv = Inventory.create(db.claimSchema(Inventory.MODULE, Inventory.MODULE));
            inventory = calls.wrap("inventory", InventoryApi.class, inv);
            payments = calls.wrap("payments", PaymentsApi.class,
                    Payments.create(db.claimSchema(Payments.MODULE, Payments.MODULE), psp));
            orders = Orders.transactional(db.claimSchema(Orders.MODULE, Orders.MODULE), catalog, cart, inventory,
                    payments);
            Seed.apply(cat, inv, products, stock);
        }

        /** @return module calls so far */
        public Map<String, Long> moduleCalls() {
            Map<String, Long> m = new LinkedHashMap<>();
            for (String s : new String[] {"catalog", "cart", "inventory", "payments"}) {
                m.put(s, calls.calls(s));
            }
            return m;
        }
    }

    /** The microservices, wired in-process. */
    public static final class Micro {
        /** A database per service. */
        public final Map<String, Database> dbs = new LinkedHashMap<>();
        /** The network between services. */
        public final Links links = new Links();
        /** The provider. */
        public final FakePaymentProvider psp = new FakePaymentProvider();
        /** Saga log time. */
        public final VirtualClock clock = new VirtualClock();
        /** The modules behind each service (direct access, as the service itself has). */
        public final CatalogApi catalogService;
        /** Cart service. */
        public final CartApi cartService;
        /** Inventory service. */
        public final InventoryApi inventoryService;
        /** Payments service. */
        public final PaymentsApi paymentsService;
        /** Remote clients, as the orders service sees them. */
        public final CatalogApi catalog;
        /** Cart client. */
        public final CartApi cart;
        /** Inventory client. */
        public final InventoryApi inventory;
        /** Payments client. */
        public final PaymentsApi payments;
        private final Schema ordersSchema;
        private SagaOrders orders;

        Micro(int products, int stock, SagaOptions options) {
            catalogService = Catalog.create(db("catalog").claimSchema(Catalog.MODULE, Catalog.MODULE));
            catalog = links.wrap("catalog", CatalogApi.class, catalogService);
            cartService = Carts.create(db("cart").claimSchema(Carts.MODULE, Carts.MODULE), catalog);
            cart = links.wrap("cart", CartApi.class, cartService);
            inventoryService = Inventory.create(db("inventory").claimSchema(Inventory.MODULE, Inventory.MODULE));
            inventory = links.wrap("inventory", InventoryApi.class, inventoryService);
            paymentsService = Payments.create(db("payments").claimSchema(Payments.MODULE, Payments.MODULE), psp);
            payments = links.wrap("payments", PaymentsApi.class, paymentsService);
            ordersSchema = db("orders").claimSchema(Orders.MODULE, Orders.MODULE);
            orders = Orders.saga(ordersSchema, catalog, cart, inventory, payments, options, clock);
            Seed.apply(catalogService, inventoryService, products, stock);
        }

        private Database db(String service) {
            return dbs.computeIfAbsent(service, s -> new Database(s + "-db"));
        }

        /** @return the orders service's saga */
        public SagaOrders orders() {
            return orders;
        }

        /**
         * Restarts the orders service: a new process over the same database.
         *
         * @param options the new process's options
         * @return the new saga module
         */
        public SagaOrders restartOrders(SagaOptions options) {
            orders = Orders.saga(ordersSchema, catalog, cart, inventory, payments, options, clock);
            return orders;
        }

        /** @return network calls per service so far */
        public Map<String, Long> calls() {
            Map<String, Long> m = new LinkedHashMap<>();
            for (String s : new String[] {"catalog", "cart", "inventory", "payments"}) {
                m.put(s, links.calls(s));
            }
            return m;
        }

        /** @return write transactions committed per database */
        public Map<String, Long> commits() {
            Map<String, Long> m = new LinkedHashMap<>();
            dbs.forEach((k, v) -> m.put(v.name(), v.commits()));
            return m;
        }
    }

    /**
     * @param products products
     * @param stock    units each
     * @return a seeded monolith
     */
    public static Monolith monolith(int products, int stock) {
        return new Monolith(true, products, stock);
    }

    /**
     * @param validateReads false: the database does not check read versions at commit (the bug)
     * @param products      products
     * @param stock         units each
     * @return a seeded monolith
     */
    public static Monolith monolith(boolean validateReads, int products, int stock) {
        return new Monolith(validateReads, products, stock);
    }

    /**
     * @param products products
     * @param stock    units each
     * @param options  saga options
     * @return seeded microservices
     */
    public static Micro micro(int products, int stock, SagaOptions options) {
        return new Micro(products, stock, options);
    }

    /**
     * @param products products
     * @param stock    units each
     * @return seeded microservices with the production saga options
     */
    public static Micro micro(int products, int stock) {
        return new Micro(products, stock, SagaOptions.defaults());
    }
}
