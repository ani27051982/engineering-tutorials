package com.tutorials.architectures.micro;

import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.cart.CartLine;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link CartApi} over HTTP.
 *
 * <p>{@link #add} is NOT idempotent (adding twice adds twice), so it is never retried: a lost
 * response leaves the user to look at the cart and decide. Reads and {@link #clear}
 * (the order id is its idempotency key) are.
 *
 * @author Animesh Kumar Dubey
 */
public final class RemoteCart implements CartApi {

    static final String SERVICE = "cart";
    private final RpcClient rpc;

    /** @param rpc the caller's RPC client */
    public RemoteCart(RpcClient rpc) {
        this.rpc = rpc;
    }

    @Override
    public Cart add(String userId, String sku, int qty) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sku", sku);
        body.put("qty", (long) qty);
        return Wire.cart(Remote.ok(SERVICE,
                rpc.call(SERVICE, "POST", "/carts/" + Remote.enc(userId) + "/items", body, false)).json());
    }

    @Override
    public Cart cart(String userId) {
        return Wire.cart(Remote.ok(SERVICE, rpc.call(SERVICE, "GET", "/carts/" + Remote.enc(userId), null, true))
                .json());
    }

    @Override
    public boolean clear(String orderId, String userId, List<CartLine> lines) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderId", orderId);
        body.put("lines", Wire.lines(lines));
        return Boolean.TRUE.equals(Remote.ok(SERVICE, rpc.call(SERVICE, "POST",
                "/carts/" + Remote.enc(userId) + "/clear", body, true)).json().get("cleared"));
    }
}
