package com.tutorials.architectures.micro;

import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.cart.CartLine;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.orders.CheckoutOutcome;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The JSON shapes on the wire between services (and on the public API). In the monolith
 * none of this exists: modules pass Java records. Every field here is a contract between two
 * teams that can only change compatibly (add optional fields, never rename).
 *
 * @author Animesh Kumar Dubey
 */
public final class Wire {

    private Wire() {
    }

    /**
     * @param p a product
     * @return its JSON object
     */
    public static Map<String, Object> product(Product p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sku", p.sku());
        m.put("name", p.name());
        m.put("priceCents", p.priceCents());
        return m;
    }

    /**
     * @param m a JSON object
     * @return the product
     */
    public static Product product(Map<String, Object> m) {
        return new Product(str(m, "sku"), str(m, "name"), num(m, "priceCents"));
    }

    /**
     * @param c a cart
     * @return its JSON object
     */
    public static Map<String, Object> cart(Cart c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", c.userId());
        m.put("lines", lines(c.lines()));
        return m;
    }

    /**
     * @param m a JSON object
     * @return the cart
     */
    public static Cart cart(Map<String, Object> m) {
        return new Cart(str(m, "userId"), parseLines(list(m, "lines")));
    }

    /**
     * @param lines cart lines
     * @return a JSON array
     */
    public static List<Object> lines(List<CartLine> lines) {
        List<Object> out = new ArrayList<>();
        for (CartLine l : lines) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sku", l.sku());
            m.put("qty", l.qty());
            out.add(m);
        }
        return out;
    }

    /**
     * @param raw a JSON array
     * @return cart lines
     */
    @SuppressWarnings("unchecked")
    public static List<CartLine> parseLines(List<Object> raw) {
        List<CartLine> out = new ArrayList<>();
        for (Object o : raw) {
            Map<String, Object> m = (Map<String, Object>) o;
            out.add(new CartLine(str(m, "sku"), (int) num(m, "qty")));
        }
        return out;
    }

    /**
     * @param quantities SKU to units
     * @return a JSON object
     */
    public static Map<String, Object> quantities(Map<String, Integer> quantities) {
        return new LinkedHashMap<>(new TreeMap<>(quantities));
    }

    /**
     * @param m a JSON object of SKU to units
     * @return the map
     */
    public static Map<String, Integer> parseQuantities(Map<String, Object> m) {
        Map<String, Integer> out = new TreeMap<>();
        m.forEach((k, v) -> {
            if (!(v instanceof Long n) || n < 1 || n > 1_000) {
                throw new IllegalArgumentException("bad quantity for " + k);
            }
            out.put(k, n.intValue());
        });
        return out;
    }

    /**
     * @param r a checkout result
     * @return its JSON object
     */
    public static Map<String, Object> checkout(CheckoutResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderId", r.orderId());
        m.put("outcome", r.outcome().name());
        m.put("amountCents", r.amountCents());
        m.put("steps", new ArrayList<Object>(r.steps()));
        m.put("compensations", new ArrayList<Object>(r.compensations()));
        if (r.error() != null) {
            m.put("error", r.error());
        }
        return m;
    }

    /**
     * @param m a JSON object
     * @return the checkout result
     */
    @SuppressWarnings("unchecked")
    public static CheckoutResult checkout(Map<String, Object> m) {
        return new CheckoutResult(str(m, "orderId"), CheckoutOutcome.valueOf(str(m, "outcome")),
                num(m, "amountCents"), (List<String>) (List<?>) list(m, "steps"),
                (List<String>) (List<?>) list(m, "compensations"), (String) m.get("error"));
    }

    /**
     * @param o an order
     * @return its JSON object
     */
    public static Map<String, Object> order(Order o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.id());
        m.put("userId", o.userId());
        m.put("lines", lines(o.lines()));
        m.put("amountCents", o.amountCents());
        m.put("status", o.status().name());
        if (o.reason() != null) {
            m.put("reason", o.reason());
        }
        return m;
    }

    /**
     * @param m a JSON object
     * @return the order
     */
    public static Order order(Map<String, Object> m) {
        return new Order(str(m, "id"), str(m, "userId"), parseLines(list(m, "lines")), num(m, "amountCents"),
                OrderStatus.valueOf(str(m, "status")), (String) m.get("reason"));
    }

    /**
     * @param p a payment
     * @return its JSON object
     */
    public static Map<String, Object> payment(Payment p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("userId", p.userId());
        m.put("amountCents", p.amountCents());
        m.put("status", p.status().name());
        m.put("providerCalls", p.providerCalls());
        if (p.reference() != null) {
            m.put("reference", p.reference());
        }
        return m;
    }

    /**
     * @param m a JSON object
     * @return the payment
     */
    public static Payment payment(Map<String, Object> m) {
        return new Payment(str(m, "id"), str(m, "userId"), num(m, "amountCents"),
                PaymentStatus.valueOf(str(m, "status")), (int) num(m, "providerCalls"), (String) m.get("reference"));
    }

    /**
     * A required string field.
     *
     * @param m    object
     * @param name field
     * @return the value
     */
    public static String str(Map<String, Object> m, String name) {
        if (!(m.get(name) instanceof String s) || s.isEmpty()) {
            throw new IllegalArgumentException("field " + name + " must be a non-empty string");
        }
        return s;
    }

    /**
     * A required whole-number field.
     *
     * @param m    object
     * @param name field
     * @return the value
     */
    public static long num(Map<String, Object> m, String name) {
        if (!(m.get(name) instanceof Long n)) {
            throw new IllegalArgumentException("field " + name + " must be a whole number");
        }
        return n;
    }

    /**
     * A required array field.
     *
     * @param m    object
     * @param name field
     * @return the value
     */
    @SuppressWarnings("unchecked")
    public static List<Object> list(Map<String, Object> m, String name) {
        if (!(m.get(name) instanceof List<?> l)) {
            throw new IllegalArgumentException("field " + name + " must be an array");
        }
        return (List<Object>) l;
    }
}
