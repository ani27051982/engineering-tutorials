package com.tutorials.architectures.micro;

import com.tutorials.architectures.http.JsonHttpServer;
import com.tutorials.architectures.http.JsonHttpServer.Response;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.modules.cart.CartApi;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.SagaOrders;
import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * The internal HTTP API of each microservice: a thin adapter from routes to the module's
 * public API. The module code behind it is the same class the monolith calls in-process.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceRoutes {

    private ServiceRoutes() {
    }

    private static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static void common(JsonHttpServer s, Metrics metrics) {
        s.route("GET", "/health", r -> Response.ok(obj("status", "ok", "service", s.service())));
        s.route("GET", "/metrics", r -> Response.ok(metrics.scrape()));
    }

    /**
     * Routes of the catalog service.
     *
     * @param s       the server
     * @param catalog the module
     * @param metrics the registry
     */
    public static void catalog(JsonHttpServer s, CatalogApi catalog, Metrics metrics) {
        common(s, metrics);
        s.route("GET", "/products", r -> {
            int limit = Integer.parseInt(r.query().getOrDefault("limit", "20"));
            List<Object> out = new ArrayList<>();
            for (Product p : catalog.products(limit)) {
                out.add(Wire.product(p));
            }
            return Response.ok(obj("products", out));
        });
        s.route("GET", "/products/{sku}", r -> Response.ok(Wire.product(catalog.product(r.param("sku"))
                .orElseThrow(() -> new NoSuchElementException("no product " + r.param("sku"))))));
        s.route("PUT", "/products/{sku}", r -> {
            Map<String, Object> b = r.json();
            b.put("sku", r.param("sku"));
            catalog.upsert(Wire.product(b));
            return Response.ok(obj("sku", r.param("sku")));
        });
        s.route("POST", "/prices", r -> {
            List<String> skus = new ArrayList<>();
            for (Object o : Wire.list(r.json(), "skus")) {
                skus.add(String.valueOf(o));
            }
            return Response.ok(obj("prices", new LinkedHashMap<String, Object>(catalog.prices(skus))));
        });
    }

    /**
     * Routes of the cart service.
     *
     * @param s       the server
     * @param cart    the module
     * @param metrics the registry
     */
    public static void cart(JsonHttpServer s, CartApi cart, Metrics metrics) {
        common(s, metrics);
        s.route("POST", "/carts/{user}/items", r -> {
            Map<String, Object> b = r.json();
            return Response.ok(Wire.cart(cart.add(r.param("user"), Wire.str(b, "sku"), (int) Wire.num(b, "qty"))));
        });
        s.route("GET", "/carts/{user}", r -> Response.ok(Wire.cart(cart.cart(r.param("user")))));
        s.route("POST", "/carts/{user}/clear", r -> {
            Map<String, Object> b = r.json();
            return Response.ok(obj("cleared", cart.clear(Wire.str(b, "orderId"), r.param("user"),
                    Wire.parseLines(Wire.list(b, "lines")))));
        });
    }

    /**
     * Routes of the inventory service.
     *
     * @param s         the server
     * @param inventory the module
     * @param metrics   the registry
     */
    public static void inventory(JsonHttpServer s, InventoryApi inventory, Metrics metrics) {
        common(s, metrics);
        s.route("PUT", "/stock/{sku}", r -> {
            inventory.setStock(r.param("sku"), (int) Wire.num(r.json(), "onHand"));
            return Response.ok(obj("sku", r.param("sku"), "available", (long) inventory.available(r.param("sku"))));
        });
        s.route("GET", "/stock/{sku}", r -> Response.ok(obj("sku", r.param("sku"),
                "available", (long) inventory.available(r.param("sku")))));
        s.route("POST", "/reservations", r -> {
            Map<String, Object> b = r.json();
            @SuppressWarnings("unchecked")
            Map<String, Object> lines = (Map<String, Object>) b.get("lines");
            if (lines == null) {
                throw new IllegalArgumentException("field lines must be an object");
            }
            return Response.ok(obj("id", Wire.str(b, "id"),
                    "result", inventory.reserve(Wire.str(b, "id"), Wire.parseQuantities(lines)).name()));
        });
        s.route("POST", "/reservations/{id}/release", r -> Response.ok(obj("released",
                inventory.release(r.param("id")))));
        s.route("POST", "/reservations/{id}/commit", r -> Response.ok(obj("committed",
                inventory.commit(r.param("id")))));
        s.route("GET", "/reservations/{id}", r -> Response.ok(obj("state", inventory.reservation(r.param("id"))
                .orElseThrow(() -> new NoSuchElementException("no reservation " + r.param("id"))).name())));
    }

    /**
     * Routes of the payments service.
     *
     * @param s        the server
     * @param payments the module
     * @param metrics  the registry
     */
    public static void payments(JsonHttpServer s, PaymentsApi payments, Metrics metrics) {
        common(s, metrics);
        s.route("POST", "/charges", r -> {
            Map<String, Object> b = r.json();
            PaymentResult p = payments.charge(Wire.str(b, "id"), Wire.str(b, "userId"), Wire.num(b, "amountCents"));
            return Response.ok(obj("paymentId", p.paymentId(), "status", p.status().name(),
                    "duplicate", p.duplicate()));
        });
        s.route("POST", "/charges/{id}/refund", r -> Response.ok(obj("status",
                payments.refundIfCharged(r.param("id")).name())));
        s.route("GET", "/charges", r -> {
            List<Object> out = new ArrayList<>();
            for (Payment p : payments.unsettled()) {
                out.add(Wire.payment(p));
            }
            return Response.ok(obj("unsettled", out));
        });
        s.route("GET", "/charges/{id}", r -> Response.ok(Wire.payment(payments.payment(r.param("id"))
                .orElseThrow(() -> new NoSuchElementException("no payment " + r.param("id"))))));
    }

    /**
     * Routes of the orders service.
     *
     * @param s       the server
     * @param orders  the module
     * @param metrics the registry
     */
    public static void orders(JsonHttpServer s, SagaOrders orders, Metrics metrics) {
        common(s, metrics);
        s.route("POST", "/checkout", r -> {
            Map<String, Object> b = r.json();
            Object id = b.get("checkoutId");
            CheckoutResult c = orders.checkout(Wire.str(b, "userId"), id == null ? null : id.toString());
            metrics.counter("saga_checkouts_total", "Checkouts run as sagas by outcome",
                    "outcome", c.outcome().name()).inc();
            if (!c.compensations().isEmpty()) {
                metrics.counter("saga_compensations_total", "Compensation steps run by sagas")
                        .add(c.compensations().size());
            }
            return Response.ok(Wire.checkout(c));
        });
        s.route("GET", "/orders/{id}", r -> Response.ok(Wire.order(orders.order(r.param("id"))
                .orElseThrow(() -> new NoSuchElementException("no order " + r.param("id"))))));
        s.route("GET", "/orders", r -> {
            List<Object> out = new ArrayList<>();
            for (Order o : orders.orders()) {
                out.add(Wire.order(o));
            }
            return Response.ok(obj("orders", out));
        });
        s.route("POST", "/admin/recover", r -> Response.ok(obj("recovered", (long) orders.recover())));
    }
}
