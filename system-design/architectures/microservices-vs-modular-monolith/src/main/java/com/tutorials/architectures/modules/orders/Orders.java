package com.tutorials.architectures.modules.orders;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.orders.internal.SagaCheckout;
import com.tutorials.architectures.modules.orders.internal.TransactionalCheckout;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import com.tutorials.architectures.support.TimeSource;

/**
 * Factory of the orders module, which depends on the public APIs of the four others.
 *
 * @author Animesh Kumar Dubey
 */
public final class Orders {

    /** Module name, also its schema name. */
    public static final String MODULE = "orders";

    private Orders() {
    }

    /**
     * The modular monolith's orders module. Its checkout transaction covers the other modules'
     * writes only when their schemas live in the same database as {@code schema} and their
     * APIs are in-process objects; over remote APIs it is NOT atomic (a regression test shows
     * the stock that leaks).
     *
     * @param schema    a schema handle claimed for {@link #MODULE}
     * @param catalog   catalog API
     * @param cart      cart API
     * @param inventory inventory API
     * @param payments  payments API
     * @return the module
     */
    public static TransactionalOrders transactional(Schema schema, CatalogApi catalog, CartApi cart,
                                                    InventoryApi inventory, PaymentsApi payments) {
        return new TransactionalCheckout(schema, catalog, cart, inventory, payments);
    }

    /**
     * The microservices' orders module: checkout as a saga.
     *
     * @param schema    a schema handle claimed for {@link #MODULE} (in the orders service's own database)
     * @param catalog   catalog API (usually remote)
     * @param cart      cart API (usually remote)
     * @param inventory inventory API (usually remote)
     * @param payments  payments API (usually remote)
     * @param options   saga options
     * @param clock     time source of the saga log
     * @return the module
     */
    public static SagaOrders saga(Schema schema, CatalogApi catalog, CartApi cart, InventoryApi inventory,
                                  PaymentsApi payments, SagaOptions options, TimeSource clock) {
        return new SagaCheckout(schema, catalog, cart, inventory, payments, options, clock);
    }
}
