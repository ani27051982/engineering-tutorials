package com.tutorials.architectures.modules.cart.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Cart implementation: table {@code cart.carts} keyed by user.
 *
 * @author Animesh Kumar Dubey
 */
public final class CartModule implements CartApi {

    private static final String CARTS = "carts";

    private final Schema schema;
    private final CatalogApi catalog;

    /**
     * Creates the module.
     *
     * @param schema  its schema
     * @param catalog the catalog API
     */
    public CartModule(Schema schema, CatalogApi catalog) {
        this.schema = schema;
        this.catalog = catalog;
    }

    @Override
    public Cart add(String userId, String sku, int qty) {
        checkUser(userId);
        if (catalog.product(sku).isEmpty()) {
            throw new NoSuchElementException("no product " + sku);
        }
        new CartLine(sku, qty);
        return schema.inTransaction(3, () -> {
            Cart old = schema.get(CARTS, userId, Cart.class);
            List<CartLine> lines = new ArrayList<>(old == null ? List.of() : old.lines());
            boolean merged = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).sku().equals(sku)) {
                    lines.set(i, new CartLine(sku, Math.min(100, lines.get(i).qty() + qty)));
                    merged = true;
                }
            }
            if (!merged) {
                lines.add(new CartLine(sku, qty));
            }
            Cart cart = new Cart(userId, lines);
            schema.put(CARTS, userId, cart);
            return cart;
        });
    }

    @Override
    public Cart cart(String userId) {
        checkUser(userId);
        Cart c = schema.get(CARTS, userId, Cart.class);
        return c == null ? new Cart(userId, List.of()) : c;
    }

    @Override
    public void clear(String userId) {
        checkUser(userId);
        schema.delete(CARTS, userId);
    }

    private static void checkUser(String userId) {
        if (userId == null || !userId.matches("[A-Za-z0-9_-]{1,40}")) {
            throw new IllegalArgumentException("bad user id " + userId);
        }
    }
}
