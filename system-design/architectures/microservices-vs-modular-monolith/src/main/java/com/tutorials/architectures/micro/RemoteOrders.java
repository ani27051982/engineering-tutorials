package com.tutorials.architectures.micro;

import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.OrdersApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link OrdersApi} over HTTP, as the gateway uses it. A checkout is retried only when it
 * carries a checkout id (then the orders service answers a repeat with the first result).
 *
 * @author Animesh Kumar Dubey
 */
public final class RemoteOrders implements OrdersApi {

    static final String SERVICE = "orders";
    private final RpcClient rpc;

    /** @param rpc the caller's RPC client */
    public RemoteOrders(RpcClient rpc) {
        this.rpc = rpc;
    }

    @Override
    public CheckoutResult checkout(String userId, String checkoutId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", userId);
        if (checkoutId != null) {
            body.put("checkoutId", checkoutId);
        }
        return Wire.checkout(Remote.ok(SERVICE, rpc.call(SERVICE, "POST", "/checkout", body, checkoutId != null))
                .json());
    }

    @Override
    public Optional<Order> order(String orderId) {
        RpcClient.Reply r = rpc.call(SERVICE, "GET", "/orders/" + Remote.enc(orderId), null, true);
        if (r.status() == 404) {
            return Optional.empty();
        }
        return Optional.of(Wire.order(Remote.ok(SERVICE, r).json()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Order> orders() {
        List<Order> out = new ArrayList<>();
        for (Object o : Wire.list(Remote.ok(SERVICE, rpc.call(SERVICE, "GET", "/orders", null, true)).json(),
                "orders")) {
            out.add(Wire.order((Map<String, Object>) o));
        }
        return out;
    }

    @Override
    public String style() {
        return "saga";
    }
}
