package com.tutorials.architectures.modules.cart.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Cart implementation: table {@code cart.carts} keyed by user, and {@code cart.cleared} keyed by
 * order (the idempotency record of {@link #clear}).
 *
 * @author Animesh Kumar Dubey
 */
public final class CartModule implements CartApi {

    /** An order whose lines were already cleared. */
    record Cleared(String orderId, String userId) {
    }

    private static final String CARTS = "carts";
    private static final String CLEARED = "cleared";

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
    public boolean clear(String orderId, String userId, List<CartLine> lines) {
        checkUser(userId);
        if (orderId == null || !orderId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("bad order id " + orderId);
        }
        return schema.inTransaction(3, () -> {
            if (schema.get(CLEARED, orderId, Cleared.class) != null) {
                return true; // a retry whose first answer was lost
            }
            Map<String, Integer> left = new LinkedHashMap<>();
            Cart old = schema.get(CARTS, userId, Cart.class);
            if (old != null) {
                old.lines().forEach(l -> left.put(l.sku(), l.qty()));
            }
            for (CartLine bought : lines) {
                int rest = left.getOrDefault(bought.sku(), 0) - bought.qty();
                if (rest < 0) {
                    return false;
                }
                left.put(bought.sku(), rest);
            }
            List<CartLine> rest = new ArrayList<>();
            left.forEach((sku, qty) -> {
                if (qty > 0) {
                    rest.add(new CartLine(sku, qty));
                }
            });
            schema.put(CLEARED, orderId, new Cleared(orderId, userId));
            if (rest.isEmpty()) {
                schema.delete(CARTS, userId);
            } else {
                schema.put(CARTS, userId, new Cart(userId, rest));
            }
            return true;
        });
    }

    private static void checkUser(String userId) {
        if (userId == null || !userId.matches("[A-Za-z0-9_-]{1,40}")) {
            throw new IllegalArgumentException("bad user id " + userId);
        }
    }
}
