package com.tutorials.langchain4j.lesson04_tools;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;

/**
 * Lesson 04: plain Java methods exposed to the model. The tool name defaults to the method name,
 * the {@code @Tool} text becomes the description and {@code @P} describes each parameter. The model
 * decides from these descriptions alone, so they are prompt engineering, not comments.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public class ShopTools {

    /** An order as the shop's backend knows it. */
    public record Order(String id, String status, double total, String currency) {
    }

    public static final Map<String, Order> ORDERS = Map.of(
            "A-1001", new Order("A-1001", "SHIPPED", 114.90, "USD"),
            "A-1002", new Order("A-1002", "PACKING", 42.00, "USD"));

    /** Fixed demo rates against USD. */
    private static final Map<String, Double> USD_RATE = Map.of("USD", 1.0, "EUR", 0.92, "GBP", 0.79);

    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());

    @Tool("Looks up the status and total of a customer order")
    public String orderStatus(@P("order id, for example A-1001") String orderId) {
        calls.add("orderStatus(" + orderId + ")");
        Order order = ORDERS.get(orderId);
        if (order == null) {
            // The message of this exception is what the model sees by default (see ToolsBasics).
            throw new IllegalArgumentException("No order with id " + orderId + " in table shop.orders");
        }
        return String.format(Locale.ROOT, "order %s: %s, total %.2f %s",
                order.id(), order.status(), order.total(), order.currency());
    }

    @Tool("Converts an amount of money from one currency to another")
    public double convert(
            @P("amount to convert") double amount,
            @P("ISO 4217 code of the source currency, for example USD") String from,
            @P("ISO 4217 code of the target currency, for example EUR") String to) {
        calls.add("convert(" + amount + "," + from + "," + to + ")");
        Double fromRate = USD_RATE.get(from);
        Double toRate = USD_RATE.get(to);
        if (fromRate == null || toRate == null) {
            throw new IllegalArgumentException("Unsupported currency " + (fromRate == null ? from : to));
        }
        return Math.round(amount / fromRate * toRate * 100.0) / 100.0;
    }

    /**
     * IMMEDIATE: the result goes straight back to the caller, skipping the second model call.
     * Cheaper and exact, but only allowed on services returning {@code Result<...>}.
     */
    @Tool(value = "Books a repair slot for a bike and returns the booking number",
            returnBehavior = ReturnBehavior.IMMEDIATE)
    public String bookRepair(@P("short description of the problem") String problem) {
        calls.add("bookRepair(" + problem + ")");
        return "REPAIR-" + Math.abs(problem.hashCode() % 1000);
    }

    /** Every call, in order, for assertions and the demo. */
    public List<String> calls() {
        return List.copyOf(calls);
    }
}
