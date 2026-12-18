package com.tutorials.architectures.modules.cart;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.internal.CartModule;
import com.tutorials.architectures.modules.catalog.CatalogApi;

/**
 * Factory of the cart module. The cart depends on the catalog's public API (to check that a
 * product exists), and on nothing else.
 *
 * @author Animesh Kumar Dubey
 */
public final class Carts {

    /** Module name, also its schema name. */
    public static final String MODULE = "cart";

    private Carts() {
    }

    /**
     * Creates the module.
     *
     * @param schema  a schema handle claimed for {@link #MODULE}
     * @param catalog the catalog (in-process or remote)
     * @return the API
     */
    public static CartApi create(Schema schema, CatalogApi catalog) {
        return new CartModule(schema, catalog);
    }
}
